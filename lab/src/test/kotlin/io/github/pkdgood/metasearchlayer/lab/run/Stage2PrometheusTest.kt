package io.github.pkdgood.metasearchlayer.lab.run

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** 2단계 지표 수집(08 문서 2.2, 6.4, 6.5) */
class Stage2PrometheusTest {
    private class Fake(private val answers: List<Pair<String, List<Sample>>>) : PrometheusApi {
        val asked = mutableListOf<String>()

        override fun query(promql: String, atMs: Long): List<Sample> {
            asked += promql
            return answers.firstOrNull { promql.contains(it.first) }?.second.orEmpty()
        }
    }

    private fun s(value: Double, vararg labels: Pair<String, String>) = Sample(labels.toMap(), value)

    @Test
    fun `상세와 서버 간 조회의 버킷 경계는 설정의 상한에서 계산하고 라벨별 수를 센다`() {
        val api = Fake(
            listOf(
                "metasearchlayer_detail_seconds_bucket{le=\"1.6\",refetched=\"true\"}" to listOf(s(9.0)),
                "metasearchlayer_detail_seconds_count{refetched=\"true\"}" to listOf(s(10.0)),
                "metasearchlayer_detail_seconds_bucket{le=\"1.6\",refetched=\"false\"}" to listOf(s(90.0)),
                "metasearchlayer_detail_seconds_count{refetched=\"false\"}" to listOf(s(90.0)),
                "metasearchlayer_detail_seconds_bucket{le=\"1.6\"}" to listOf(s(99.0)),
                "metasearchlayer_detail_seconds_count{}" to listOf(s(100.0)),
                "metasearchlayer_partner_seconds_bucket{le=\"0.5\"}" to listOf(s(99.0)),
                "metasearchlayer_partner_seconds_count{}" to listOf(s(100.0)),
            ),
        )

        val m = MetricsCollector(api).collect(0, 600_000, emptyList(), bounds = BucketBounds(detailWaitCapMs = 1_500)).stage2

        assertThat(m.detailRefetchedWithinCap?.within).isEqualTo(9.0)
        assertThat(m.detailRefetchedWithinCap?.total).isEqualTo(10.0)
        assertThat(m.detailAllWithinCap?.within).isEqualTo(99.0)
        assertThat(m.detailAllWithinCap?.total).isEqualTo(100.0)
        assertThat(m.partnerWithinDeadline?.total).isEqualTo(100.0)
    }

    @Test
    fun `refetched 라벨 값 하나만 있어도 전체 상세 버킷은 라벨 없이 읽고 없는 라벨은 측정된 0이다`() {
        val api = Fake(
            listOf(
                "metasearchlayer_detail_seconds_bucket{le=\"1.1\",refetched=\"false\"}" to listOf(s(50.0)),
                "metasearchlayer_detail_seconds_count{refetched=\"false\"}" to listOf(s(50.0)),
                "metasearchlayer_detail_seconds_bucket{le=\"1.1\"}" to listOf(s(50.0)),
                "metasearchlayer_detail_seconds_count{}" to listOf(s(50.0)),
            ),
        )

        val m = MetricsCollector(api).collect(0, 600_000, emptyList()).stage2

        assertThat(m.detailAllWithinCap).isEqualTo(io.github.pkdgood.metasearchlayer.lab.audit.BucketCount(50.0, 50.0))
        assertThat(m.detailRefetchedWithinCap).isEqualTo(io.github.pkdgood.metasearchlayer.lab.audit.BucketCount(0.0, 0.0))
        assertThat(m.detailNotRefetched300ms).isNull()
    }

    @Test
    fun `라벨별 증가량과 이론 한계의 입력 지표를 모은다`() {
        val api = Fake(
            listOf(
                "outcome=\"blocked\"" to listOf(s(2.0, "sid" to "S2")),
                "sum by (sid, class, outcome, joined)" to listOf(s(5.0, "sid" to "S1", "class" to "DETAIL", "outcome" to "REFRESHED", "joined" to "true")),
                "sum by (outcome) (increase(metasearchlayer_list_wait_total" to listOf(s(7.0, "outcome" to "FILLED")),
                "sum by (sid, class) (increase(metasearchlayer_budget_granted_total" to listOf(s(30.0, "sid" to "S1", "class" to "DETAIL")),
                "sum by (sid, signal)" to listOf(s(1.0, "sid" to "S2", "signal" to "blocked")),
                "avg_over_time(metasearchlayer_sync_observation_rate" to listOf(s(8.5, "sid" to "S1")),
                "max by (sid) (metasearchlayer_sync_targets)" to listOf(s(1200.0, "sid" to "S1")),
                "metasearchlayer_detail_requests_total{called" to listOf(s(40.0)),
                "sum(increase(metasearchlayer_detail_requests_total" to listOf(s(100.0)),
            ),
        )

        val m = MetricsCollector(api).collect(0, 600_000, emptyList()).stage2

        assertThat(m.blocked).isEqualTo(mapOf("S2" to 2.0))
        assertThat(m.detailRefetch).hasSize(1)
        assertThat(m.detailRefetch.single().joined).isTrue()
        assertThat(m.listWait).isEqualTo(mapOf("FILLED" to 7.0))
        assertThat(m.budgetGranted).isEqualTo(mapOf("S1" to mapOf("DETAIL" to 30.0)))
        assertThat(m.limitSignals).isEqualTo(mapOf("S2" to mapOf("blocked" to 1.0)))
        assertThat(m.syncObservationRate).isEqualTo(mapOf("S1" to 8.5))
        assertThat(m.syncTargets).isEqualTo(mapOf("S1" to 1200.0))
        assertThat(m.detailRequestsCalled).isEqualTo(40.0)
    }

    @Test
    fun `버스트 구간이 있으면 평상시와 유지 구간의 값을 따로 구하고 없으면 null이다`() {
        val api = Fake(listOf("mocksupplier_requests_total" to listOf(s(600.0)), "histogram_quantile" to listOf(s(0.2))))
        val windows = BurstWindows(0L..30_000L, 40_000L..340_000L)

        val withBurst = MetricsCollector(api).collect(0, 600_000, emptyList(), burst = BurstWindows(windows.baseline, windows.hold)).stage2
        val without = MetricsCollector(Fake(emptyList())).collect(0, 600_000, emptyList()).stage2

        assertThat(withBurst.baselineWindow?.seconds).isEqualTo(30.0)
        assertThat(withBurst.holdWindow?.seconds).isEqualTo(300.0)
        assertThat(withBurst.baselineWindow?.supplierCallsPerSec).isEqualTo(600.0 / 30)
        assertThat(withBurst.holdWindow?.quoteP95Ms).isEqualTo(200.0)
        assertThat(without.baselineWindow).isNull()
        assertThat(without.holdWindow).isNull()
    }
}
