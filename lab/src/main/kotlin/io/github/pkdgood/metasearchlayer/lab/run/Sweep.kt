package io.github.pkdgood.metasearchlayer.lab.run

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import tools.jackson.dataformat.yaml.YAMLMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** `lab run` 한 번의 결과. `resultDir`는 결과 디렉터리를 만들기 전에 끝났으면 null. */
data class RunOutcome(val exitCode: Int, val resultDir: Path?)

fun interface ScenarioRunner {
    fun run(scenarioFile: Path): RunOutcome
}

/** 기존 [LabRun]으로 실험을 돈다. 스윕은 매번 Compose를 내린다(`--keep` 없음). */
class LabRunScenarioRunner(private val lab: LabRun) : ScenarioRunner {
    override fun run(scenarioFile: Path): RunOutcome {
        val code = lab.run(scenarioFile, keep = false)
        return RunOutcome(code, lab.lastResultDir)
    }
}

/** 08 문서 8절. 설정의 키 하나를 값마다 바꿔 `lab run`을 차례로 돌리고 `sweep.csv`에 측정값을 모은다. */
class Sweep(
    private val repoRoot: Path,
    private val runner: ScenarioRunner,
    private val pause: Pause,
    private val resultsRoot: Path = repoRoot.resolve("results"),
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val yaml: YAMLMapper = YAMLMapper.builder().build()
    private val json: JsonMapper = JsonMapper.builder().build()

    /** 모든 값을 돌면 0. 설정이나 인자가 틀리면 아무것도 돌리기 전에 2. */
    fun run(scenarioFile: Path, param: String, values: List<String>, err: (String) -> Unit = { System.err.println(it) }): Int {
        val prepared = try {
            prepare(scenarioFile, param, values)
        } catch (e: ScenarioException) {
            err("설정 오류: ${e.message}")
            return ExitCodes.ERROR
        } catch (e: Exception) {
            err("설정을 읽지 못함: $e")
            return ExitCodes.ERROR
        }
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(zone).format(Instant.ofEpochMilli(pause.nowMs()))
        val dir = resultsRoot.resolve("${prepared.name}-sweep-$stamp")
        Files.createDirectories(dir)
        val rows = values.mapIndexed { i, value ->
            val file = dir.resolve("scenario-${i + 1}.yaml")
            Files.writeString(file, prepared.yamls[i])
            val outcome = try {
                runner.run(file)
            } catch (e: Exception) {
                err("값 $value 실행 실패: $e")
                RunOutcome(ExitCodes.ERROR, null)
            }
            row(value.trim(), outcome)
        }
        val header = (listOf(param) + COLUMNS.drop(1)).joinToString(",")
        Files.writeString(dir.resolve("sweep.csv"), (listOf(header) + rows.map { it.joinToString(",") }).joinToString("\n", postfix = "\n"))
        return ExitCodes.PASS
    }

    private class Prepared(val name: String, val yamls: List<String>)

    /** 값마다 설정 사본을 만들고 [Scenario.parse]의 검증을 모두 거친다. */
    private fun prepare(scenarioFile: Path, param: String, values: List<String>): Prepared {
        if (values.isEmpty() || values.any { it.isBlank() }) throw ScenarioException("--values가 비었다")
        val keys = param.split('.')
        if (keys.any { it.isBlank() }) throw ScenarioException("--param이 틀렸다: '$param'")
        val base = Files.readString(scenarioFile)
        val yamls = values.map { value ->
            val root = yaml.readTree(base) as? ObjectNode ?: throw ScenarioException("설정의 최상위가 맵이 아니다")
            set(root, keys, scalar(value), param)
            yaml.writeValueAsString(root)
        }
        return Prepared(yamls.map { Scenario.parse(it).name }.toSet().single(), yamls)
    }

    private fun set(root: ObjectNode, keys: List<String>, value: JsonNode, param: String) {
        var node = root
        for (key in keys.dropLast(1)) {
            val child = node.get(key)
            node = when {
                child == null || child.isNull -> node.putObject(key)
                child is ObjectNode -> child
                else -> throw ScenarioException("--param '$param'의 '$key'가 맵이 아니다")
            }
        }
        node.set(keys.last(), value)
    }

    private fun scalar(text: String): JsonNode {
        val t = text.trim()
        val f = json.nodeFactory
        return when {
            t == "true" || t == "false" -> f.booleanNode(t.toBoolean())
            t.toLongOrNull() != null -> f.numberNode(t.toLong())
            t.toDoubleOrNull() != null -> f.numberNode(t.toDouble())
            else -> f.stringNode(t)
        }
    }

    private fun row(value: String, outcome: RunOutcome): List<String> {
        val resultDir = outcome.resultDir
        val summary = resultDir?.resolve("summary.json")?.takeIf { Files.exists(it) }?.let {
            try {
                json.readTree(Files.readString(it))
            } catch (e: Exception) {
                null
            }
        }
        val dirText = resultDir?.let { runCatching { repoRoot.relativize(it).toString() }.getOrDefault(it.toString()) }.orEmpty()
        if (summary == null || outcome.exitCode == ExitCodes.ERROR) {
            return listOf(value, dirText, "error") + List(COLUMNS.size - 3) { "" }
        }
        val m = summary.get("measures")
        fun num(name: String): String = m?.get(name)?.takeIf { it.isNumber }?.asDouble()?.let { fmt(it) }.orEmpty()
        val supplierCalls = m?.get("supplierCallsPerSec")?.takeIf { it.isObject }?.values()?.sumOf { it.asDouble() }
        val legacy = m?.get("legacyCallsPerSec")?.takeIf { it.isNumber }?.asDouble()
        val ratio = m?.get("demandToBudgetActual")?.takeIf { it.isNumber }?.asDouble()
        // 공급사 한도 합(초당)은 summary에 따로 없다. 실제 수요 대 예산 비율이 한도 합으로 나눈 값이라 거꾸로 푼다.
        val limitSum = if (legacy != null && ratio != null && ratio > 0) legacy / ratio else null
        val passNode = summary.get("pass")
        val pass = if (passNode == null || passNode.isNull) "indeterminate" else passNode.asBoolean().toString()
        return listOf(
            value, dirText, pass,
            num("listInclusionRate"), num("listInclusionTop80"), num("realtimeMatchRate"),
            supplierCalls?.let { fmt(it) }.orEmpty(), num("legacyCallsPerSec"), num("demandToBudgetActual"),
            num("theoreticalFreshness"), num("pricesPerCall"), num("listP95Ms"), num("storeMemoryMaxBytes"),
            num("emptyListWithBookable"), limitSum?.let { fmt(it) }.orEmpty(),
        ) + STAGE2_MEASURES.map { num(it) } +
            listOf("binaryOptimal", "running").map { limit(m, it) } +
            VERDICTS.map { verdict(summary, it) }
    }

    /** `measures.theoreticalLimit.<key>`. 없거나 null이면 빈칸 */
    private fun limit(m: JsonNode?, key: String): String =
        m?.get("theoreticalLimit")?.get(key)?.takeIf { it.isNumber }?.asDouble()?.let { fmt(it) }.orEmpty()

    /** 판정 하나의 통과 여부: `true`, `false`, 판정하지 않았거나 판정 불가면 빈칸 */
    private fun verdict(summary: JsonNode, id: String): String =
        summary.get("verdicts")?.get(id)?.get("pass")?.takeIf { it.isBoolean }?.asBoolean()?.toString().orEmpty()

    private fun fmt(d: Double): String = if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()

    companion object {
        /** 2단계에서 더한 `measures`의 숫자 열(08 문서 8절). 1단계 `summary.json`에는 없어서 빈칸이 된다 */
        private val STAGE2_MEASURES = listOf(
            "firstSelectionFailureRate", "idealFailureRate", "priceMatchRate", "unbookableInDetailRate",
            "soldOutMeanwhileRate", "detailRefetchRate", "partnerPricedRate",
        )

        private val VERDICTS = listOf("I1", "I2", "I4", "Q1", "Q2", "Q3", "G1", "U1", "U2", "U4", "N1")

        /** 첫 열(스윕한 값)의 머리글은 `--param`의 키로 바꿔 쓴다. */
        val COLUMNS = listOf(
            "value", "resultDir", "pass",
            "listInclusionRate", "listInclusionTop80", "realtimeMatchRate",
            "supplierCallsPerSec", "legacyCallsPerSec", "demandToBudgetActual",
            "theoreticalFreshness", "pricesPerCall", "listP95Ms", "storeMemoryMaxBytes",
            "emptyListWithBookable", "supplierLimitPerSec",
        ) + STAGE2_MEASURES + listOf("theoreticalLimit.binaryOptimal", "theoreticalLimit.running") + VERDICTS
    }
}
