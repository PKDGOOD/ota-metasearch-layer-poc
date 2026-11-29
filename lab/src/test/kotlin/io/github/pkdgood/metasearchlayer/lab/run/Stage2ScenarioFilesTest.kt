package io.github.pkdgood.metasearchlayer.lab.run

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** `scenarios/`의 2단계 실험 설정(08 문서 4.2)이 설정 검증을 통과하고 표의 값을 가지는지 읽기만 해서 확인한다. */
class Stage2ScenarioFilesTest {
    @TempDir
    lateinit var tmp: Path

    private val dir = Path.of("../scenarios")

    private val stage2Files = listOf(
        "stage2-base", "b1-full", "a1-policies",
        "a3-combo-zipf-uniform", "a3-combo-zipf-harmonic", "a4-skew-uniform", "a4-skew-harmonic",
        "t3-partner-base", "t3-partner", "t4-cold-peak", "t6-deep-scroll",
        "d1-long-dwell", "d2-detail-burst", "d3-hot-detail", "l5-block-storm",
    )

    private fun load(name: String): Scenario = Scenario.parse(Files.readString(dir.resolve("$name.yaml")))

    @Test
    fun `2단계 실험 설정 파일은 모두 검증을 통과하고 이름이 파일 이름과 같다`() {
        stage2Files.forEach { file ->
            val s = load(file)

            assertThat(s.name).describedAs(file).isEqualTo(file)
            assertThat(s.suppliers).describedAs(file).containsExactly("S1", "S2")
            assertThat(s.data).describedAs(file).isEqualTo(DataSpec(5000, 10, 180, 0.2))
            assertThat(s.traffic.stayUniverse).describedAs(file).isEqualTo(50)
            assertThat(s.storeMemoryCapMb).describedAs(file).isEqualTo(512)
            assertThat(s.seed).describedAs(file).isEqualTo(20261129)
        }
    }

    @Test
    fun `바탕은 08 문서 4점2의 값이다`() {
        val s = load("stage2-base")

        assertThat(s.traffic.demandToBudget).isEqualTo(1.0)
        assertThat(s.traffic.detailRatio).isEqualTo(0.1)
        assertThat(s.traffic.partnerRatio).isEqualTo(0.1)
        assertThat(s.sync).isEqualTo(SyncSpec("harmonic-optimal", true))
        assertThat(s.warmStays).isEqualTo(20)
        assertThat(s.warmupMs).isEqualTo(60_000)
        assertThat(s.durationMs).isEqualTo(300_000)
        assertThat(s.assert).containsExactly("I1", "I2", "I4", "Q1", "Q2", "Q3", "U1", "U2", "U4")
    }

    @Test
    fun `실험마다 표에서 바뀌는 값만 바탕과 다르다`() {
        val base = load("stage2-base")
        val a1 = load("a1-policies")
        assertThat(a1.supplierOverrides.mapValues { it.value["changeRateMultiplier"] }).isEqualTo(mapOf("S1" to 5, "S2" to 5))
        assertThat(a1.copy(supplierOverrides = emptyMap())).isEqualTo(base.copy(name = "a1-policies", traffic = base.traffic.copy(demandToBudget = 2.0)))
        // A3, A4는 A1과 같은 비율 2, 변경률 5배에서 정책과 스윕 대상만 다르다
        listOf("a3-combo-zipf-uniform" to "uniform", "a3-combo-zipf-harmonic" to "harmonic-optimal", "a4-skew-uniform" to "uniform", "a4-skew-harmonic" to "harmonic-optimal").forEach { (f, pol) ->
            assertThat(load(f)).describedAs(f).isEqualTo(a1.copy(name = f, sync = SyncSpec(pol, true)))
        }
        assertThat(load("t4-cold-peak")).isEqualTo(base.copy(name = "t4-cold-peak", traffic = base.traffic.copy(demandToBudget = 3.0), warmStays = 0, warmup = "0s"))
        assertThat(load("b1-full")).isEqualTo(base.copy(name = "b1-full"))
    }

    @Test
    fun `T3는 listRps를 고정하고 바탕과 80퍼센트 실행은 서버 간 조회 비율만 다르다`() {
        val base = load("t3-partner-base")
        val partner = load("t3-partner")

        assertThat(base.traffic.demandToBudget).isNull()
        assertThat(base.traffic.listRps).isNotNull().isEqualTo(partner.traffic.listRps)
        assertThat(base.traffic.partnerRatio).isEqualTo(0.1)
        assertThat(partner.traffic.partnerRatio).isEqualTo(0.8)
        assertThat(partner.copy(name = base.name, traffic = partner.traffic.copy(partnerRatio = 0.1))).isEqualTo(base)
    }

    @Test
    fun `T6 D1 D2 D3 L5는 표의 값을 가진다`() {
        val t6 = load("t6-deep-scroll")
        assertThat(t6.traffic).satisfies({
            assertThat(it.scrollDist).isEqualTo("fixed")
            assertThat(it.scrollMean).isEqualTo(50.0)
            assertThat(it.filterChangeRatio).isEqualTo(0.2)
            assertThat(it.detailRatio).isEqualTo(0.05)
            assertThat(it.checkoutRatio).isEqualTo(0.03)
        })
        assertThat(t6.assert).containsExactly("I1", "I2", "I4", "Q1", "Q2", "Q3")

        val d1 = load("d1-long-dwell")
        assertThat(d1.traffic.dwellMean).isEqualTo("5m")
        assertThat(d1.traffic.detailRatio).isEqualTo(0.2)
        assertThat(d1.traffic.checkoutRatio).isEqualTo(0.03)
        assertThat(d1.durationMs).isEqualTo(15 * 60_000L)
        assertThat(d1.supplierOverrides.mapValues { it.value["changeRateMultiplier"] }).isEqualTo(mapOf("S1" to 10, "S2" to 10))

        val d2 = load("d2-detail-burst")
        assertThat(d2.traffic.detailOnly).isEqualTo(DetailOnlySpec(rps = 1.0, shape = "burst:100:10:300", target = "spread"))
        assertThat(d2.durationMs).isEqualTo(10 * 60_000L)
        assertThat(d2.assert).containsExactly("I1", "I2", "I4", "Q2")

        val d3 = load("d3-hot-detail")
        assertThat(d3.traffic.detailRatio).isZero()
        assertThat(d3.traffic.checkoutRatio).isZero()
        assertThat(d3.traffic.partnerRatio).isZero()
        assertThat(d3.traffic.detailOnly).isEqualTo(DetailOnlySpec(users = 1000, target = "hot"))
        assertThat(d3.assert).containsExactly("I1", "I2")

        val l5 = load("l5-block-storm")
        assertThat(l5.traffic.detailRatio).isEqualTo(0.3)
        assertThat(l5.traffic.checkoutRatio).isEqualTo(0.03)
        assertThat(l5.faults.map { Triple(it.atMs, it.supplier, it.set) }).containsExactly(
            Triple(120_000L, "S2", mapOf("limitPermits" to 5)),
            Triple(240_000L, "S2", mapOf("limitPermits" to 10)),
        )
        // 장애 전후 각 2분 이상(08 문서 4.3)
        assertThat(l5.faults.first().atMs).isGreaterThanOrEqualTo(120_000L)
        assertThat(l5.durationMs - l5.faults.last().atMs).isGreaterThanOrEqualTo(120_000L)
        assertThat(l5.assert).containsExactly("I1", "I2", "I4")
    }

    @Test
    fun `2단계 실험 설정은 작은 실험의 표본 비율과 결제 확인 비율을 가진다`() {
        stage2Files.forEach { file ->
            val s = load(file)

            assertThat(s.audit).describedAs(file).isEqualTo(AuditSpec(0.06, 0.03))
            if (file != "d3-hot-detail") assertThat(s.traffic.checkoutRatio).describedAs(file).isEqualTo(0.03)
            assertThat(s.traffic.detailRatio).describedAs(file).isGreaterThanOrEqualTo(s.traffic.checkoutRatio)
        }
    }

    @Test
    fun `수집 워커 수는 설정에 없어서 앱의 자동 계산을 쓴다`() {
        stage2Files.forEach { assertThat(Files.readAllLines(dir.resolve("$it.yaml")).filterNot { l -> l.trimStart().startsWith("#") }.joinToString("\n")).describedAs(it).doesNotContain("workers") }
    }

    @Test
    fun `스윕 명령의 값은 모두 설정 검증을 통과한다`() {
        val sweeps = listOf(
            Triple("b1-full", "traffic.demandToBudget", "0.5,2,10"),
            Triple("a1-policies", "sync.policy", "uniform,change-proportional,demand-only,binary-optimal,harmonic-optimal"),
            Triple("a3-combo-zipf-uniform", "traffic.comboZipf", "0.5,1.0,1.5"),
            Triple("a3-combo-zipf-harmonic", "traffic.comboZipf", "0.5,1.0,1.5"),
            Triple("a4-skew-uniform", "prices.skew", "0,1,2"),
            Triple("a4-skew-harmonic", "prices.skew", "0,1,2"),
        )
        sweeps.forEach { (file, param, values) ->
            val ran = mutableListOf<Path>()
            val sweep = Sweep(tmp, { ran.add(it); RunOutcome(0, null) }, VirtualPause(), resultsRoot = tmp.resolve(file))

            val code = sweep.run(dir.resolve("$file.yaml"), param, values.split(','), err = { throw AssertionError("$file: $it") })

            assertThat(code).describedAs(file).isEqualTo(0)
            assertThat(ran).describedAs(file).hasSize(values.split(',').size)
        }
    }
}
