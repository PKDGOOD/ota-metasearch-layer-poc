package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.FakeGroundTruth
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneOffset

class SweepTest {
    @TempDir
    lateinit var tmp: Path

    private val relaxed = Files.readString(Path.of("../scenarios/relaxed.yaml"))
    private val scenarioFile: Path get() = tmp.resolve("scenario.yaml").also { Files.writeString(it, relaxed) }

    private fun summaryJson(pass: String, demand: Double) = """
        {"name":"relaxed","measures":{"realtimeMatchRate":0.9,"listInclusionRate":0.8,"listInclusionTop80":0.97,
        "emptyListWithBookable":0,"supplierCallsPerSec":{"S1":30.0,"S2":20.0},"pricesPerCall":12.5,
        "listP95Ms":40.0,"legacyCallsPerSec":${demand * 100},"demandToBudgetActual":$demand,
        "theoreticalFreshness":0.6,"storeMemoryMaxBytes":1.0E8},"pass":$pass}
    """.trimIndent()

    /** 실행마다 돌려받은 설정 파일을 모으고, 결과 디렉터리에 `summary.json`을 쓰는 가짜 */
    private class FakeRunner(private val root: Path, private val results: (Int, Path) -> Pair<Int, String?>) : ScenarioRunner {
        val scenarios = mutableListOf<String>()

        override fun run(scenarioFile: Path): RunOutcome {
            val n = scenarios.size
            scenarios += Files.readString(scenarioFile)
            val dir = Files.createDirectories(root.resolve("results/run-$n"))
            val (code, summary) = results(n, dir)
            summary?.let { Files.writeString(dir.resolve("summary.json"), it) }
            return RunOutcome(code, dir)
        }
    }

    private fun sweep(runner: ScenarioRunner) = Sweep(tmp, runner, VirtualPause(), zone = ZoneOffset.UTC)

    private fun csvOf(): List<List<String>> {
        val dir = Files.list(tmp.resolve("results")).use { s -> s.filter { it.fileName.toString().contains("-sweep-") }.toList() }.single()
        return Files.readAllLines(dir.resolve("sweep.csv")).map { it.split(",") }
    }

    @Test
    fun `값마다 설정의 그 키를 바꿔 차례로 실행하고 CSV에 한 행씩 쌓는다`() {
        val runner = FakeRunner(tmp) { n, _ -> 0 to summaryJson("true", (n + 1) * 0.5) }

        val code = sweep(runner).run(scenarioFile, "traffic.demandToBudget", listOf("0.5", "1", "2"))

        assertThat(code).isEqualTo(0)
        assertThat(runner.scenarios.map { Regex("demandToBudget: (\\S+)").find(it)!!.groupValues[1] }).containsExactly("0.5", "1", "2")
        val csv = csvOf()
        assertThat(csv[0]).containsExactly(
            "traffic.demandToBudget", "resultDir", "pass", "listInclusionRate", "listInclusionTop80", "realtimeMatchRate",
            "supplierCallsPerSec", "legacyCallsPerSec", "demandToBudgetActual", "theoreticalFreshness", "pricesPerCall",
            "listP95Ms", "storeMemoryMaxBytes", "emptyListWithBookable", "supplierLimitPerSec",
            // 2단계 열(08 문서 8절)은 뒤에 붙는다
            "firstSelectionFailureRate", "idealFailureRate", "priceMatchRate", "unbookableInDetailRate", "soldOutMeanwhileRate",
            "detailRefetchRate", "partnerPricedRate", "theoreticalLimit.binaryOptimal", "theoreticalLimit.running",
            "I1", "I2", "I4", "Q1", "Q2", "Q3", "G1", "U1", "U2", "U4", "N1",
        )
        assertThat(csv).hasSize(4)
        // 공급사 합 50, 한도 합 = legacy 50 ÷ ratio 0.5 = 100
        assertThat(csv[1].take(15)).containsExactly("0.5", "results/run-0", "true", "0.8", "0.97", "0.9", "50", "50", "0.5", "0.6", "12.5", "40", "100000000", "0", "100")
        // 1단계 summary에는 2단계 값이 없으므로 새 열은 빈칸이다
        assertThat(csv[1].drop(15)).hasSize(20).allMatch { it.isEmpty() }
        assertThat(csv.drop(1).map { it[0] }).containsExactly("0.5", "1", "2")
        assertThat(Files.list(tmp.resolve("results")).use { s -> s.map { it.fileName.toString() }.toList() })
            .anyMatch { it.matches(Regex("relaxed-sweep-\\d{8}-\\d{6}")) }
    }

    @Test
    fun `2단계 summary의 새 측정값과 이론 한계와 판정별 통과 여부를 CSV에 쌓는다`() {
        val stage2 = """
            {"name":"x","measures":{"realtimeMatchRate":0.9,"listInclusionRate":0.8,"legacyCallsPerSec":10.0,"demandToBudgetActual":1.0,
            "firstSelectionFailureRate":0.04,"idealFailureRate":0.03,"priceMatchRate":0.99,"unbookableInDetailRate":0.01,
            "soldOutMeanwhileRate":0.02,"detailRefetchRate":0.3,"partnerPricedRate":0.95,
            "theoreticalLimit":{"binaryOptimal":0.7,"harmonicOptimal":0.69,"running":0.6,"note":null}},
            "verdicts":{"I1":{"pass":true,"detail":""},"I2":{"pass":false,"detail":""},"U1":{"pass":null,"detail":"표본 부족"},"U2":{"pass":true,"detail":""}},
            "pass":false}
        """.trimIndent()
        val runner = FakeRunner(tmp) { _, _ -> 1 to stage2 }

        sweep(runner).run(scenarioFile, "traffic.demandToBudget", listOf("1"))

        val csv = csvOf()
        val row = csv[0].zip(csv[1]).toMap()
        assertThat(row).containsEntry("firstSelectionFailureRate", "0.04").containsEntry("idealFailureRate", "0.03")
            .containsEntry("priceMatchRate", "0.99").containsEntry("unbookableInDetailRate", "0.01").containsEntry("soldOutMeanwhileRate", "0.02")
            .containsEntry("detailRefetchRate", "0.3").containsEntry("partnerPricedRate", "0.95")
            .containsEntry("theoreticalLimit.binaryOptimal", "0.7").containsEntry("theoreticalLimit.running", "0.6")
            .containsEntry("I1", "true").containsEntry("I2", "false").containsEntry("U2", "true")
            // 판정 불가(null)와 판정하지 않은 항목은 빈칸
            .containsEntry("U1", "").containsEntry("U4", "").containsEntry("Q1", "")
    }

    @Test
    fun `실패한 실행은 실패 행으로 남기고 다음 값으로 계속하며 sweep은 0으로 끝난다`() {
        val runner = FakeRunner(tmp) { n, _ ->
            when (n) {
                0 -> 1 to summaryJson("false", 0.5)
                1 -> 2 to null
                else -> 0 to summaryJson("true", 2.0)
            }
        }

        val code = sweep(runner).run(scenarioFile, "traffic.demandToBudget", listOf("0.5", "1", "2"))

        assertThat(code).isEqualTo(0)
        val csv = csvOf()
        assertThat(csv.map { it[2] }).containsExactly("pass", "false", "error", "true")
        assertThat(csv[2].drop(3)).allMatch { it.isEmpty() }
        assertThat(csv[2][1]).isEqualTo("results/run-1")
    }

    @Test
    fun `실행기가 예외를 던져도 그 행을 실패로 남기고 계속한다`() {
        var calls = 0
        val runner = ScenarioRunner { if (calls++ == 0) throw IllegalStateException("boom") else RunOutcome(2, null) }

        val code = sweep(runner).run(scenarioFile, "traffic.demandToBudget", listOf("1", "2"), err = {})

        assertThat(code).isEqualTo(0)
        assertThat(calls).isEqualTo(2)
        assertThat(csvOf().drop(1).map { it[2] }).containsExactly("error", "error")
    }

    @Test
    fun `판단 불가인 실행은 indeterminate로 남긴다`() {
        val runner = FakeRunner(tmp) { _, _ -> 1 to summaryJson("null", 0.5) }

        sweep(runner).run(scenarioFile, "traffic.demandToBudget", listOf("1"))

        assertThat(csvOf()[1][2]).isEqualTo("indeterminate")
    }

    @Test
    fun `모르는 키는 아무것도 돌리기 전에 설정 오류로 끝난다`() {
        val runner = FakeRunner(tmp) { _, _ -> 0 to null }
        val errors = mutableListOf<String>()

        val code = sweep(runner).run(scenarioFile, "traffic.nope", listOf("1"), errors::add)

        assertThat(code).isEqualTo(2)
        assertThat(runner.scenarios).isEmpty()
        assertThat(errors.single()).contains("설정 오류")
        assertThat(Files.exists(tmp.resolve("results"))).isFalse()
    }

    @Test
    fun `listRps를 덮어쓰면 demandToBudget와 함께라서 오류다`() {
        val runner = FakeRunner(tmp) { _, _ -> 0 to null }

        val code = sweep(runner).run(scenarioFile, "traffic.listRps", listOf("10"), err = {})

        assertThat(code).isEqualTo(2)
        assertThat(runner.scenarios).isEmpty()
    }

    @Test
    fun `값 하나라도 검증에 실패하면 전체를 돌리지 않는다`() {
        val runner = FakeRunner(tmp) { _, _ -> 0 to null }

        val code = sweep(runner).run(scenarioFile, "traffic.demandToBudget", listOf("1", "0", "2"), err = {})

        assertThat(code).isEqualTo(2)
        assertThat(runner.scenarios).isEmpty()
    }

    @Test
    fun `점으로 이은 키는 중첩된 값을 바꾸고 다른 값은 그대로 둔다`() {
        val runner = FakeRunner(tmp) { _, _ -> 0 to null }

        sweep(runner).run(scenarioFile, "supplierOverrides.S1.latencyMultiplier", listOf("3"))

        val changed = Scenario.parse(runner.scenarios.single())
        val base = Scenario.parse(relaxed)
        assertThat(changed.supplierOverrides["S1"]!!["latencyMultiplier"]).isEqualTo(3)
        assertThat(changed.copy(supplierOverrides = base.supplierOverrides)).isEqualTo(base)
    }

    @Test
    fun `값이 비었으면 설정 오류다`() {
        val code = sweep { RunOutcome(0, null) }.run(scenarioFile, "traffic.demandToBudget", emptyList(), err = {})

        assertThat(code).isEqualTo(2)
    }

    @Test
    fun `실제 LabRun을 가짜 의존성으로 값마다 돌려 결과 디렉터리의 summary를 모은다`() {
        val pause = VirtualPause()
        Files.createDirectories(tmp.resolve("deploy/suppliers"))
        Files.copy(Path.of("../deploy/suppliers/S1.yaml"), tmp.resolve("deploy/suppliers/S1.yaml"))
        var ups = 0
        val commands = FakeCommands(pause, processMs = 5_000, answer = {
            if (it.contains("up") && ++ups == 2) CommandResult(1, "no docker") else CommandResult(0, "")
        })
        val metrics = object : PrometheusApi {
            override fun query(promql: String, atMs: Long) = when {
                promql.contains("window_requests_max") -> listOf(Sample(mapOf("sid" to "S1"), 500.0))
                promql.contains("store_memory_bytes") -> listOf(Sample(emptyMap(), 1.0e8))
                promql.contains("gateway_calls_on_browse") -> listOf(Sample(emptyMap(), 0.0))
                else -> emptyList()
            }
        }
        val audit = object : AuditSource {
            override fun readAll() = emptyList<String>()
        }
        val steps = LabSteps(tmp, commands, pause, FakeAdmin(), metrics, audit, emptyMap())
        val lab = LabRun(tmp, steps, FakeGroundTruth(), pause, commands, zone = ZoneOffset.UTC)

        val code = Sweep(tmp, LabRunScenarioRunner(lab), pause, zone = ZoneOffset.UTC).run(scenarioFile, "traffic.demandToBudget", listOf("0.5", "1", "2"), err = {})

        assertThat(code).isEqualTo(0)
        val csv = csvOf()
        assertThat(csv.map { it[2] }).containsExactly("pass", "indeterminate", "error", "indeterminate")
        assertThat(csv[1][1]).startsWith("results/relaxed-")
        assertThat(csv[1][8]).isNotEmpty()
        assertThat(csv[2][1]).startsWith("results/relaxed-")
        assertThat(Files.exists(tmp.resolve(csv[2][1]).resolve("error.txt"))).isTrue()
    }
}
