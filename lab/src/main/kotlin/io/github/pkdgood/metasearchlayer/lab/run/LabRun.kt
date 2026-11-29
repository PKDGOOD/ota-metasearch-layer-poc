package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.AuditLog
import io.github.pkdgood.metasearchlayer.lab.audit.GroundTruth
import io.github.pkdgood.metasearchlayer.lab.audit.Judge
import io.github.pkdgood.metasearchlayer.lab.audit.JudgeConfig
import io.github.pkdgood.metasearchlayer.lab.audit.LegacyModel
import io.github.pkdgood.metasearchlayer.lab.audit.Summary
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.SerializationFeature
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.ZoneOffset

/** 종료 코드. 모두 통과 0, 판정 실패나 판단 불가 1, 실행 자체의 실패 2 (08 문서 5절 10단계) */
object ExitCodes {
    const val PASS = 0
    const val VERDICT_FAILED = 1
    const val ERROR = 2
}

class LabRun(
    private val repoRoot: Path,
    private val steps: LabSteps,
    private val truth: GroundTruth,
    private val pause: Pause,
    private val commands: CommandRunner,
    private val resultsRoot: Path = repoRoot.resolve("results"),
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val mapper: JsonMapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build()

    /** 마지막으로 돌린 실행의 결과 디렉터리. 만들기 전에 끝났으면 null. `lab sweep`이 읽는다. */
    var lastResultDir: Path? = null
        private set

    /** 1단계부터 9단계까지 차례로 하고 종료 코드를 돌려준다. `keep`이면 9단계에서 Compose를 내리지 않는다. */
    fun run(scenarioFile: Path, keep: Boolean, err: (String) -> Unit = { System.err.println(it) }): Int {
        var started = false
        var code: Int
        var stage = "1단계: 설정 읽기"
        var dir: Path? = null
        lastResultDir = null
        try {
            val yaml = Files.readString(scenarioFile)
            val scenario = Scenario.parse(yaml)
            val profiles = scenario.suppliers.associateWith {
                SupplierProfile.load(repoRoot.resolve("deploy/suppliers"), it, scenario.supplierOverrides[it].orEmpty())
            }
            val resultDir = resultsDir(scenario)
            Files.createDirectories(resultDir)
            dir = resultDir
            lastResultDir = resultDir

            started = true
            stage = "2단계: Compose 기동"
            steps.startStack(scenario)
            stage = "3단계: 건강해질 때까지 대기"
            steps.awaitHealthy()
            stage = "4단계: 초기화와 혼란 주입"
            steps.resetAndOverride(scenario)
            stage = "5단계: 예열"
            steps.warm(scenario)
            val limits = profiles.values.map { it.limit }
            stage = "6단계: 부하"
            val window = steps.runLoad(scenario, limits, resultDir)
            stage = "7단계: 수집"
            val collected = steps.collect(scenario, window)
            stage = "8단계: 사후 대조와 기록"
            val summary = judge(scenario, profiles, window, collected, steps.parseAudit(collected.auditLines))
            write(resultDir, yaml, summary, collected)
            code = summary.exitCode
        } catch (e: ScenarioException) {
            err("설정 오류: ${e.message}")
            code = ExitCodes.ERROR
        } catch (e: Exception) {
            val detail = "실패한 단계: $stage\n${e.stackTraceToString()}"
            err("실행 실패: $e\n$detail")
            dir?.let { writeErrorFile(it, detail, err) }
            code = ExitCodes.ERROR
        }
        if (started && !keep) {
            try {
                steps.teardown()
            } catch (e: Exception) {
                // 판정 결과는 이미 summary에 남아 있다. 정리 실패는 실행 실패로 센다.
                err("경고: compose를 내리지 못함: $e")
                code = ExitCodes.ERROR
            }
        }
        return code
    }

    private fun writeErrorFile(dir: Path, detail: String, err: (String) -> Unit) {
        try {
            Files.writeString(dir.resolve("error.txt"), detail)
        } catch (e: Exception) {
            err("경고: error.txt를 쓰지 못함: $e")
        }
    }

    fun resultsDir(s: Scenario): Path {
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(zone).format(Instant.ofEpochMilli(pause.nowMs()))
        return resultsRoot.resolve("${s.name}-$stamp")
    }

    /** 8단계의 판정 부분: 사후 대조와 판정으로 `summary`를 만든다. */
    fun judge(s: Scenario, profiles: Map<String, SupplierProfile>, window: LoadWindow, collected: Collected, log: AuditLog): Summary {
        val universe = StayUniverse.build(s.seed, s.traffic.stayUniverse, Instant.ofEpochMilli(window.startMs).atZone(ZoneOffset.UTC).toLocalDate())
        val config = JudgeConfig(
            name = s.name, seed = s.seed, startedAtMs = window.startMs,
            durationSec = (window.endMs - window.startMs) / 1000.0,
            asserts = s.assert,
            limits = profiles.mapValues { it.value.limit },
            shares = profiles.mapValues { it.value.share },
            legacyModel = LegacyModel(s.legacyModel.callsPerListPage, s.legacyModel.cacheHit),
            storeMemoryCapMb = s.storeMemoryCapMb,
            propertiesPerRegion = s.data.properties.toDouble() / s.data.regions,
            avgNights = universe.map { it.nights }.average(),
            outages = steps.outageRanges(s, window).size,
        )
        return Judge.judge(config, log, collected.metrics, truth)
    }

    /** 8단계의 기록 부분: 결과 디렉터리에 파일을 쓴다. `k6-summary.json`은 6단계가 이미 썼다. */
    fun write(dir: Path, scenarioYaml: String, summary: Summary, collected: Collected) {
        Files.writeString(dir.resolve("scenario.yaml"), scenarioYaml)
        Files.writeString(dir.resolve("summary.json"), mapper.writeValueAsString(summary))
        Files.write(dir.resolve("audit-events.jsonl"), collected.auditLines)
        Files.writeString(dir.resolve("metrics.json"), mapper.writeValueAsString(collected.metrics))
        Files.writeString(dir.resolve("environment.json"), mapper.writeValueAsString(environment()))
    }

    private fun environment(): Map<String, Any?> {
        val images = try {
            commands.run(listOf("docker", "compose", "-f", "deploy/compose.yaml", "config", "--images")).output.lines().filter { it.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }
        val rt = Runtime.getRuntime()
        return linkedMapOf(
            "images" to images,
            "labJava" to System.getProperty("java.version"),
            "os" to "${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}",
            "cpus" to rt.availableProcessors(),
            "maxMemoryMb" to rt.maxMemory() / 1024 / 1024,
            "note" to "app과 mock-supplier의 JVM 옵션은 compose.yaml에 있다",
        )
    }
}
