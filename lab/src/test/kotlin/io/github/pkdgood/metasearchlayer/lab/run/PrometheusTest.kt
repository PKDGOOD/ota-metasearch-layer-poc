package io.github.pkdgood.metasearchlayer.lab.run

import com.sun.net.httpserver.HttpServer
import io.github.pkdgood.metasearchlayer.lab.audit.BurstCalls
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

class PrometheusTest {
    private class FakePrometheus(private val answers: List<Pair<String, List<Sample>>>) : PrometheusApi {
        val asked = mutableListOf<Pair<String, Long>>()
        override fun query(promql: String, atMs: Long): List<Sample> {
            asked += promql to atMs
            return answers.firstOrNull { promql.contains(it.first) }?.second.orEmpty()
        }
    }

    private fun s(value: Double, vararg labels: Pair<String, String>) = Sample(labels.toMap(), value)

    @Test
    fun `조회 API의 응답에서 라벨과 값을 읽는다`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/query") {
            val body = """{"status":"success","data":{"resultType":"vector","result":[{"metric":{"sid":"S1"},"value":[1.0,"12.5"]}]}}"""
            val bytes = body.toByteArray()
            it.sendResponseHeaders(200, bytes.size.toLong())
            it.responseBody.use { out -> out.write(bytes) }
        }
        server.start()
        try {
            val result = HttpPrometheus("http://127.0.0.1:${server.address.port}").query("up", 1_000)

            assertThat(result).containsExactly(s(12.5, "sid" to "S1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `수집은 공급사별 값과 합, 구간별 p95를 모은다`() {
        val api = FakePrometheus(
            listOf(
                "sum(metasearchlayer_gateway_calls_on_browse_total)" to listOf(s(0.0)),
                "{outcome=\"rate_limited\"}" to listOf(s(2.0, "sid" to "S1")),
                "audit_publish_failed_total" to listOf(s(2.0, "type" to "QUOTE")),
                "mocksupplier_window_requests_max" to listOf(s(598.0, "sid" to "S1")),
                "increase(mocksupplier_requests_total" to listOf(s(3000.0, "sid" to "S1")),
                "projector_applied_total" to listOf(s(9000.0)),
                "metasearchlayer_list_seconds_count" to listOf(s(1200.0)),
                "metasearchlayer_quote_total" to listOf(s(60.0)),
                "metasearchlayer_list_seconds_bucket" to listOf(s(0.2)),
                "metasearchlayer_quote_seconds_bucket" to listOf(s(0.8)),
                "max_over_time(metasearchlayer_store_memory_bytes" to listOf(s(1.0e8)),
            ),
        )

        val m = MetricsCollector(api).collect(startMs = 0, endMs = 600_000, outages = listOf(240_000L..360_000L))

        assertThat(m.rateLimited).isEqualTo(mapOf("S1" to 2.0))
        assertThat(m.auditPublishFailed).isEqualTo(mapOf("QUOTE" to 2.0))
        assertThat(m.windowRequestsMax).isEqualTo(mapOf("S1" to 598.0))
        assertThat(m.supplierRequestsInRun["S1"]).isEqualTo(3000.0)
        assertThat(m.listP95Ms.keys).containsExactlyInAnyOrder("all", "beforeOutage0", "duringOutage0")
        assertThat(m.listP95Ms["all"]).isEqualTo(200.0)
        assertThat(m.projectorAppliedInRun).isEqualTo(9000.0)
        assertThat(m.quoteP95Ms).isEqualTo(800.0)
        assertThat(m.storeMemoryMaxBytes).isEqualTo(1.0e8)
        assertThat(api.asked.map { it.first }).anyMatch { it.contains("increase(metasearchlayer_list_seconds_bucket[120s] offset 360s)") }
    }

    @Test
    fun `데이터가 없으면 값은 null이거나 0이다`() {
        val m = MetricsCollector(FakePrometheus(emptyList())).collect(0, 60_000, emptyList())

        assertThat(m.gatewayCallsOnBrowse).isEqualTo(0.0)
        assertThat(m.listP95Ms).isEqualTo(mapOf<String, Double?>("all" to null))
        assertThat(m.storeMemoryMaxBytes).isNull()
    }

    @Test
    fun `앱 카운터도 이번 실행 구간의 증가량으로 읽고 기다린 시간은 offset으로 흡수한다`() {
        val api = FakePrometheus(emptyList())

        MetricsCollector(api).collect(startMs = 0, endMs = 600_000, outages = listOf(240_000L..300_000L), evalAtMs = 630_000)

        val asked = api.asked.map { it.first }
        assertThat(asked).anyMatch { it == "sum(increase(metasearchlayer_gateway_calls_on_browse_total[600s] offset 30s))" }
        assertThat(asked).anyMatch { it.contains("increase(metasearchlayer_list_seconds_count[600s] offset 30s)") }
        assertThat(asked).anyMatch { it.contains("increase(metasearchlayer_quote_total[600s] offset 30s)") }
        assertThat(asked).anyMatch { it.contains("increase(mocksupplier_requests_total[600s] offset 30s)") }
        assertThat(asked).anyMatch { it.contains("increase(mocksupplier_requests_total{outcome=\"rate_limited\"}[600s] offset 30s)") }
        assertThat(asked).anyMatch { it.contains("max_over_time(mocksupplier_window_requests_max[600s] offset 30s)") }
        assertThat(asked).anyMatch { it.contains("increase(metasearchlayer_audit_publish_failed_total[630s])") }
        assertThat(api.asked.map { it.second }.toSet()).containsOnly(630_000L)
    }

    @Test
    fun `중단마다 직전 같은 길이의 구간과 중단 구간의 p95를 따로 구한다`() {
        val api = FakePrometheus(emptyList())

        val m = MetricsCollector(api).collect(0, 600_000, listOf(100_000L..160_000L, 300_000L..420_000L))

        assertThat(m.listP95Ms.keys).containsExactly("all", "beforeOutage0", "duringOutage0", "beforeOutage1", "duringOutage1")
        val asked = api.asked.map { it.first }
        assertThat(asked).anyMatch { it.contains("list_seconds_bucket[60s]") }
        assertThat(asked.count { it.contains("list_seconds_bucket[120s]") }).isEqualTo(2)
    }

    @Test
    fun `직전 기준 구간이 부하 구간 안에 온전히 없는 중단은 기준 p95를 구하지 않고 표시한다`() {
        val api = FakePrometheus(emptyList())

        val m = MetricsCollector(api).collect(0, 600_000, listOf(0L..60_000L, 30_000L..90_000L, 120_000L..180_000L))

        assertThat(m.outageBaselineIncomplete).containsExactlyInAnyOrder(0, 1)
        assertThat(m.listP95Ms.keys).contains("duringOutage0", "duringOutage1", "beforeOutage2")
        assertThat(m.listP95Ms.keys).doesNotContain("beforeOutage0", "beforeOutage1")
    }

    @Test
    fun `버스트의 평상시 구간과 유지 구간의 공급사 호출 수를 따로 구한다`() {
        val api = FakePrometheus(
            listOf(
                "sum(increase(mocksupplier_requests_total[30s]" to listOf(s(300.0)),
                "sum(increase(mocksupplier_requests_total[300s]" to listOf(s(3000.0)),
            ),
        )

        val m = MetricsCollector(api).collect(0, 600_000, emptyList(), burst = BurstWindows(0L..30_000L, 40_000L..340_000L))

        assertThat(m.burstCalls).isEqualTo(BurstCalls(30.0, 300.0, 300.0, 3000.0))
    }

    @Test
    fun `평상시 구간이 20초 미만이면 평상시 호출 수는 없다`() {
        val m = MetricsCollector(FakePrometheus(emptyList())).collect(0, 600_000, emptyList(), burst = BurstWindows(0L..15_000L, 20_000L..40_000L))

        assertThat(m.burstCalls?.baseline).isNull()
        assertThat(m.burstCalls?.hold).isNull()
    }

    @Test
    fun `스크레이프 자료가 없어 결과가 비면 0이 아니라 측정 없음이다`() {
        val m = MetricsCollector(FakePrometheus(emptyList())).collect(0, 600_000, emptyList(), burst = BurstWindows(0L..30_000L, 40_000L..340_000L))

        assertThat(m.burstCalls?.baseline).isNull()
        assertThat(m.burstCalls?.hold).isNull()
    }

    @Test
    fun `값이 NaN이면 측정 없음이고 유지 구간이 10초 미만이어도 없다`() {
        val api = FakePrometheus(listOf("mocksupplier_requests_total" to listOf(s(Double.NaN))))

        val m = MetricsCollector(api).collect(0, 600_000, emptyList(), burst = BurstWindows(0L..30_000L, 40_000L..49_000L))

        assertThat(m.burstCalls?.baseline).isNull()
        assertThat(m.burstCalls?.hold).isNull()
    }

    @Test
    fun `shape이 burst가 아니면 버스트 호출 수를 구하지 않는다`() {
        val m = MetricsCollector(FakePrometheus(emptyList())).collect(0, 600_000, emptyList())

        assertThat(m.burstCalls).isNull()
    }
}
