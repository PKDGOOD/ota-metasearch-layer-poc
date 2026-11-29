package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.FakeGroundTruth
import io.github.pkdgood.metasearchlayer.lab.audit.I3
import io.github.pkdgood.metasearchlayer.lab.audit.I3Plan
import io.github.pkdgood.metasearchlayer.lab.audit.I3Window
import io.github.pkdgood.metasearchlayer.lab.audit.SecRange
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** I3의 지표 수집과 설정 파일(08 문서 6.6, 10 문서 5.3) */
class I3CollectTest {
    @TempDir
    lateinit var tmp: Path

    private val scenarios = Path.of("../scenarios")
    private val plan = I3Plan(listOf("S1"), listOf("S2"), SecRange(30, 240), SecRange(270, 480))

    private fun load(name: String) = Scenario.parse(Files.readString(scenarios.resolve("$name.yaml")))

    private fun profileErrorRates() = listOf("S1", "S2").associateWith { SupplierProfile.load(Path.of("../deploy/suppliers"), it).errorRate }

    /** 인스턴스 둘의 시리즈를 흉내 낸다. 집계(`sum`)하지 않은 조회에는 절반씩 나뉜 시리즈를 돌려준다. */
    private class TwoInstances(val total: Map<String, Double>) : PrometheusApi {
        val asked = mutableListOf<String>()

        override fun query(promql: String, atMs: Long): List<Sample> {
            asked += promql
            val key = total.keys.firstOrNull { promql.contains(it) } ?: return emptyList()
            val aggregated = promql.startsWith("sum(") || promql.startsWith("histogram_quantile(") && promql.contains("sum by (le)")
            return if (aggregated) listOf(Sample(emptyMap(), total.getValue(key)))
            else listOf(Sample(mapOf("instance" to "a"), total.getValue(key) / 2), Sample(mapOf("instance" to "b"), total.getValue(key) / 2))
        }
    }

    @Test
    fun `I3-1 F1과 F2의 설정 파일에서 장애 공급사와 구간이 나온다`() {
        val f1 = load("f1-largest-outage").i3Plan(profileErrorRates())
        val f2 = load("f2-slow-death").i3Plan(profileErrorRates())

        assertThat(f1).isEqualTo(I3Plan(listOf("S1"), listOf("S2"), SecRange(30, 240), SecRange(270, 480)))
        assertThat(f2).isEqualTo(I3Plan(listOf("S1"), listOf("S2"), SecRange(30, 240), SecRange(270, 540)))
    }

    @Test
    fun `F1과 F2는 10 문서 5점3의 공통 바탕을 쓰고 앱은 한 대이며 Q2를 넣지 않는다`() {
        listOf("f1-largest-outage" to "10m", "f2-slow-death" to "11m").forEach { (file, duration) ->
            val s = load(file)

            assertThat(s.name).describedAs(file).isEqualTo(file)
            assertThat(s.replicaCount).describedAs(file).isEqualTo(1)
            assertThat(s.duration).describedAs(file).isEqualTo(duration)
            assertThat(s.assert).describedAs(file).containsExactly("I1", "I2", "I3", "I4")
            assertThat(s.traffic.checkoutRatio).describedAs(file).isEqualTo(0.5)
            assertThat(s.traffic.detailRatio).describedAs(file).isEqualTo(0.5)
            assertThat(s.traffic.dwellMeanMs).describedAs(file).isEqualTo(5_000)
            assertThat(s.traffic.repollMs).describedAs(file).isEqualTo(30_000)
            assertThat(s.traffic.demandToBudget).describedAs(file).isEqualTo(1.0)
            assertThat(s.data).describedAs(file).isEqualTo(DataSpec(5000, 10, 180, 0.2))
            assertThat(s.warmupMs).describedAs(file).isEqualTo(60_000)
        }
        assertThat(load("f2-slow-death").faults.map { it.set["latencyMultiplier"] }).containsExactly(2.5, 5, 7.5, 10, 1)
    }

    @Test
    fun `L1은 replicas 스윕으로 도는 설정이고 I2를 판정한다`() {
        val l1 = load("l1-replicas")

        assertThat(l1.replicaCount).isEqualTo(1)
        assertThat(l1.assert).containsExactly("I1", "I2", "I4")
        assertThat(l1.traffic.checkoutRatio).isEqualTo(0.03)
        assertThat(l1.durationMs).isEqualTo(300_000)
    }

    @Test
    fun `I3-3 장애 공급사가 없는 설정은 I3을 assert하면 설정 오류이고 assert하지 않으면 계획이 없다`() {
        val l5 = Files.readString(scenarios.resolve("l5-block-storm.yaml"))

        assertThat(Scenario.parse(l5).i3Plan(emptyMap())).isNull()
        assertThatThrownBy { Scenario.parse(l5.replace("assert: [I1, I2, I4]", "assert: [I1, I2, I3]")).i3Plan(emptyMap()) }
            .isInstanceOf(ScenarioException::class.java).hasMessageContaining("장애 공급사")
    }

    @Test
    fun `I3-3 모든 공급사가 장애인 설정은 compose를 띄우기 전에 종료 코드 2로 끝난다`() {
        Files.createDirectories(tmp.resolve("deploy/suppliers"))
        listOf("S1", "S2").forEach { Files.copy(Path.of("../deploy/suppliers/$it.yaml"), tmp.resolve("deploy/suppliers/$it.yaml")) }
        val yaml = Files.readString(scenarios.resolve("f1-largest-outage.yaml"))
            .replace("faults:", "faults:\n  - { at: 4m, supplier: S2, set: { outage: true } }")
        val file = tmp.resolve("all-down.yaml").also { Files.writeString(it, yaml) }
        val pause = VirtualPause()
        val commands = FakeCommands(pause)
        val steps = LabSteps(tmp, commands, pause, FakeAdmin(), TwoInstances(emptyMap()), object : AuditSource {
            override fun readAll() = emptyList<String>()
        }, emptyMap(), log = {})
        val errors = mutableListOf<String>()

        val code = LabRun(tmp, steps, FakeGroundTruth(), pause, commands).run(file, keep = false) { errors += it }

        assertThat(code).isEqualTo(2)
        assertThat(commands.ran).isEmpty()
        assertThat(errors.joinToString()).contains("다른 공급사")
    }

    @Test
    fun `I3-8 인스턴스별 시리즈를 집계해서 두 구간의 값을 읽는다`() {
        val api = TwoInstances(
            mapOf(
                "metasearchlayer_sync_calls_total{sid=\"S2\"" to 1000.0,
                "metasearchlayer_quote_seconds_bucket{sid=\"S2\"" to 0.4,
                "metasearchlayer_quote_seconds_count{sid=\"S2\"" to 100.0,
                "metasearchlayer_sync_calls_total{sid=\"S1\"" to 2100.0,
                "mocksupplier_response_seconds_bucket{sid=\"S1\"" to 3.0,
            ),
        )

        val m = MetricsCollector(api).collect(0, 600_000, emptyList(), evalAtMs = 630_000, i3 = plan).stage3.i3!!

        assertThat(m.baseline.getValue("S2")).isEqualTo(I3Window(1000.0, 400.0, 100.0, null))
        assertThat(m.fault.getValue("S2").syncOkCalls).isEqualTo(1000.0)
        // 구간 [30, 240]의 끝은 수집 시각(630초)보다 390초 앞이다
        assertThat(api.asked).anyMatch { it.contains("outcome=\"ok\"}[210s] offset 390s") }
        assertThat(api.asked).anyMatch { it.contains("[210s] offset 150s") }
        assertThat(m.baseline.getValue("S1").mockP99Ms).isEqualTo(3000.0)
        assertThat(api.asked.filter { it.contains("sid=\"S") }).allMatch { it.startsWith("sum(") || it.startsWith("histogram_quantile(") }
    }

    @Test
    fun `I3-7 Prometheus가 값을 주지 못하면 값은 null이고 판정 불가다`() {
        val m = MetricsCollector(TwoInstances(emptyMap())).collect(0, 600_000, emptyList(), i3 = plan).stage3.i3!!

        assertThat(m.baseline.getValue("S2").syncOkCalls).isNull()
        assertThat(I3.verdict(plan, m).pass).isNull()
    }

    @Test
    fun `I3-11 S2의 결제 확인 시리즈만 없고 전체 결제 확인 수가 있으면 S2는 0건이고 판정 불가 이유는 건수다`() {
        val api = TwoInstances(
            mapOf(
                "metasearchlayer_sync_calls_total{sid=\"S2\"" to 1000.0,
                "metasearchlayer_quote_seconds_count[" to 500.0,
            ),
        )

        val m = MetricsCollector(api).collect(0, 600_000, emptyList(), evalAtMs = 630_000, i3 = plan).stage3.i3!!
        val verdict = I3.verdict(plan, m)

        assertThat(m.baseline.getValue("S2").quotes).isEqualTo(0.0)
        assertThat(m.fault.getValue("S2").quotes).isEqualTo(0.0)
        assertThat(verdict.pass).isNull()
        assertThat(verdict.detail).contains("S2 결제 확인 0건, 0건").doesNotContain("읽지 못함")
    }

    @Test
    fun `I3을 assert하지 않으면 I3 지표를 묻지 않는다`() {
        val api = TwoInstances(emptyMap())

        MetricsCollector(api).collect(0, 600_000, emptyList())

        assertThat(api.asked).noneMatch { it.contains("metasearchlayer_sync_calls_total") }
    }
}
