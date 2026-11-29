package io.github.pkdgood.metasearchlayer.lab.run

import tools.jackson.databind.DeserializationFeature
import tools.jackson.dataformat.yaml.YAMLMapper
import tools.jackson.module.kotlin.kotlinModule

/** 설정이 틀렸다. `lab run`은 종료 코드 2로 끝난다. */
class ScenarioException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

data class DataSpec(
    val properties: Int,
    val regions: Int,
    val days: Int,
    val losRuleRatio: Double,
)

data class TrafficSpec(
    val demandToBudget: Double? = null,
    val listRps: Double? = null,
    val shape: String = "constant",
    val regionZipf: Double = 1.0,
    val comboZipf: Double = 1.2,
    val stayUniverse: Int = 200,
    val scrollMean: Double = 3.0,
    val checkoutRatio: Double = 0.01,
)

data class LegacyModelSpec(val callsPerListPage: Double, val cacheHit: Double)

data class SyncSpec(val policy: String = "uniform", val packing: Boolean = true)

data class FaultSpec(
    val at: String,
    val supplier: String,
    /** 관리용 API `PUT /admin/suppliers/{sid}/chaos`의 본문 */
    val set: Map<String, Any>,
) {
    val atMs: Long get() = Durations.parseMs(at)
}

data class Scenario(
    val name: String,
    val seed: Long,
    val data: DataSpec,
    val suppliers: List<String>,
    val supplierOverrides: Map<String, Map<String, Any>> = emptyMap(),
    val traffic: TrafficSpec,
    val legacyModel: LegacyModelSpec,
    val sync: SyncSpec = SyncSpec(),
    val warmStays: Int = 0,
    val warmup: String = "0s",
    val duration: String,
    val faults: List<FaultSpec> = emptyList(),
    val storeMemoryCapMb: Long,
    val assert: List<String>,
) {
    val warmupMs: Long get() = Durations.parseMs(warmup)
    val durationMs: Long get() = Durations.parseMs(duration)

    companion object {
        private val knownAsserts = setOf("I1", "I2", "I4", "Q1", "Q2", "Q3", "G1")
        private val chaosKeys = setOf("latencyMultiplier", "errorRate", "limitPermits", "changeRateMultiplier", "outage")

        private val mapper: YAMLMapper = YAMLMapper.builder()
            .addModule(kotlinModule())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()

        /** 1단계의 필드만 받는다. 모르는 필드나 틀린 값은 [ScenarioException]. */
        fun parse(yaml: String): Scenario {
            val scenario = try {
                mapper.readValue(yaml, Scenario::class.java)
            } catch (e: Exception) {
                throw ScenarioException("설정을 읽지 못함: ${e.message}", e)
            }
            return scenario.also { it.validate() }
        }
    }

    private fun validate() {
        fun fail(msg: String): Nothing = throw ScenarioException(msg)
        if (name.isBlank() || !name.matches(Regex("[A-Za-z0-9._-]+"))) fail("name은 영문, 숫자, ., _, -만 쓴다: '$name'")
        if (suppliers.isEmpty()) fail("suppliers가 비었다")
        if (traffic.demandToBudget != null && traffic.listRps != null) fail("traffic.demandToBudget와 traffic.listRps는 함께 줄 수 없다")
        if (traffic.demandToBudget == null && traffic.listRps == null) fail("traffic.demandToBudget나 traffic.listRps 중 하나가 필요하다")
        if ((traffic.demandToBudget ?: 1.0) <= 0 || (traffic.listRps ?: 1.0) <= 0) fail("traffic의 도착 수는 0보다 커야 한다")
        if (traffic.stayUniverse < 1 || traffic.scrollMean < 1) fail("traffic.stayUniverse, scrollMean이 범위를 벗어남")
        if (traffic.checkoutRatio !in 0.0..1.0) fail("traffic.checkoutRatio는 0 ~ 1")
        if (data.properties < 1 || data.regions < 1 || data.days < 1) fail("data의 값은 1 이상이어야 한다")
        if (legacyModel.cacheHit !in 0.0..1.0 || legacyModel.callsPerListPage < 0) fail("legacyModel이 범위를 벗어남")
        if (sync.policy != "uniform") fail("1단계의 sync.policy는 uniform뿐이다: ${sync.policy}")
        if (warmStays < 0) fail("warmStays는 0 이상")
        if (storeMemoryCapMb <= 0) fail("storeMemoryCapMb는 0보다 커야 한다")
        if (assert.isEmpty()) fail("assert가 비었다")
        assert.filter { it !in knownAsserts }.takeIf { it.isNotEmpty() }?.let { fail("모르는 판정 항목: $it") }
        supplierOverrides.forEach { (sid, set) ->
            if (sid !in suppliers) fail("supplierOverrides에 suppliers에 없는 공급사: $sid")
            set.keys.filter { it !in chaosKeys }.takeIf { it.isNotEmpty() }?.let { fail("모르는 공급사 덮어쓰기 필드: $it") }
        }
        faults.forEach { f ->
            if (f.supplier !in suppliers) fail("faults에 suppliers에 없는 공급사: ${f.supplier}")
            f.set.keys.filter { it !in chaosKeys }.takeIf { it.isNotEmpty() }?.let { fail("모르는 장애 필드: $it") }
            if (f.atMs > durationMs) fail("faults의 시각이 duration을 넘는다: ${f.at}")
        }
        // 시간 문자열은 여기서 한 번 읽어 형식을 확인한다
        warmupMs
        durationMs
    }
}

object Durations {
    /** "30s", "2m", "1h" */
    fun parseMs(text: String): Long {
        val m = Regex("(\\d+)(ms|s|m|h)").matchEntire(text.trim()) ?: throw ScenarioException("시간 형식이 아님: '$text'")
        val n = m.groupValues[1].toLong()
        return when (m.groupValues[2]) {
            "ms" -> n
            "s" -> n * 1000
            "m" -> n * 60_000
            else -> n * 3_600_000
        }
    }
}
