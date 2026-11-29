package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.FaultEntry
import io.github.pkdgood.metasearchlayer.lab.audit.I3Plan
import io.github.pkdgood.metasearchlayer.lab.audit.LegacyModel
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
    // 2단계(08 문서 4.1). 모두 선택이고 기본값이면 1단계와 같게 돈다
    val detailRatio: Double = 0.0,
    val dwellMean: String = "2m",
    val repoll: String = "30s",
    val partnerRatio: Double = 0.0,
    val filterChangeRatio: Double = 0.0,
    val scrollDist: String = "geometric",
    val detailOnly: DetailOnlySpec? = null,
    /** 필터의 `subRegion`을 고를 번호의 상한(k6 `SUB_REGION_MAX`, 08 문서 3.1). 없으면 k6의 기본값 1 */
    val subRegionMax: Int? = null,
) {
    val dwellMeanMs: Long get() = Durations.parseMs(dwellMean)
    val repollMs: Long get() = Durations.parseMs(repoll)
}

/** 리스트 없이 상세만 여는 흐름. `rps`와 `users` 중 하나만 0보다 크다. `shape`는 `rps`일 때만 줄 수 있다. */
data class DetailOnlySpec(
    val rps: Double = 0.0,
    val users: Int = 0,
    val shape: String? = null,
    val target: String = "spread",
) {
    val effectiveShape: String get() = shape ?: "constant"
}

/**
 * @property callsPerDetail `"auto"`(공급사 `share`의 합)이거나 0 이상의 수
 */
data class LegacyModelSpec(
    val callsPerListPage: Double,
    val cacheHit: Double,
    val callsPerDetail: Any = "auto",
    val callsPerPartnerRequest: Double = 1.0,
)

data class PricesSpec(val skew: Double = 1.0)

/** 앱 기본값을 덮어쓰는 설정. 없으면 앱 기본값 */
data class DetailSpec(val recheckThreshold: Double? = null, val waitCap: String? = null) {
    val waitCapMs: Long? get() = waitCap?.let { Durations.parseMs(it) }
}

data class BudgetSpec(val detailShare: Double? = null, val listWaitShare: Double? = null)

/** 대조용 기록의 표본 비율(08 문서 4.1, 4.3). 없으면 앱 기본 */
data class AuditSpec(val listSampleRate: Double? = null, val coverageSampleRate: Double? = null)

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
    val prices: PricesSpec = PricesSpec(),
    val detail: DetailSpec? = null,
    val budget: BudgetSpec? = null,
    val audit: AuditSpec? = null,
    /** 앱 레플리카 수(08 문서 4.4). 정수가 아닌 값(1.5)을 잡으려고 수로 받아 검증한다 */
    val replicas: Number = 1,
) {
    val replicaCount: Int get() = replicas.toInt()

    /** 계산선의 호출 모델. `callsPerDetail: auto`는 공급사 `share`의 합(숙소 하나를 파는 공급사 수의 평균)이다. */
    fun legacy(shares: Collection<Double>): LegacyModel = LegacyModel(
        legacyModel.callsPerListPage, legacyModel.cacheHit,
        callsPerDetail = (legacyModel.callsPerDetail as? Number)?.toDouble() ?: shares.sum(),
        callsPerPartnerRequest = legacyModel.callsPerPartnerRequest,
    )

    /** 6.5의 구간을 정하는 버스트 모양. `traffic.shape`나 `detailOnly.shape` 중 burst인 것(둘 다 burst면 설정 오류). */
    val burstShape: String
        get() = traffic.shape.takeIf { it.startsWith("burst") }
            ?: traffic.detailOnly?.takeIf { it.rps > 0 }?.effectiveShape?.takeIf { it.startsWith("burst") }
            ?: traffic.shape

    /**
     * I3의 장애 공급사와 구간(08 문서 6.6). `assert`에 I3이 없으면 null. 장애 공급사나 다른 공급사가 없으면 설정 오류다.
     * @param profileErrorRates 공급사 -> 프로필(과 `supplierOverrides`)의 `errorRate`. `errorRate` 장애를 가리는 기준이다
     */
    fun i3Plan(profileErrorRates: Map<String, Double>): I3Plan? {
        if ("I3" !in assert) return null
        return try {
            I3Plan.build(faults.map { FaultEntry(it.atMs, it.supplier, it.set) }, suppliers, durationMs / 1000, profileErrorRates)
        } catch (e: IllegalArgumentException) {
            throw ScenarioException("I3: ${e.message}", e)
        }
    }

    val warmupMs: Long get() = Durations.parseMs(warmup)
    val durationMs: Long get() = Durations.parseMs(duration)

    companion object {
        private val knownAsserts = setOf("I1", "I2", "I4", "Q1", "Q2", "Q3", "G1", "U1", "U2", "U4", "N1", "I3")
        val policies = listOf("uniform", "change-proportional", "demand-only", "binary-optimal", "harmonic-optimal")
        private val chaosKeys = setOf("latencyMultiplier", "errorRate", "limitPermits", "changeRateMultiplier", "outage")

        private val mapper: YAMLMapper = YAMLMapper.builder()
            .addModule(kotlinModule())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()

        /** 1단계와 2단계의 필드를 받는다. 모르는 필드나 틀린 값은 [ScenarioException]. */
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
        if (sync.policy !in policies) fail("sync.policy는 $policies 중 하나: ${sync.policy}")
        validateStage2(::fail)
        if (replicas.toDouble() % 1.0 != 0.0 || replicas.toDouble() < 1) fail("replicas는 1 이상의 정수: $replicas")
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

/** 2단계 필드의 검증(08 문서 4.1의 표). 어기면 종료 코드 2 */
private fun Scenario.validateStage2(fail: (String) -> Nothing) {
    val t = traffic
    if (t.detailRatio !in 0.0..1.0) fail("traffic.detailRatio는 0 ~ 1")
    if (t.detailRatio > 0 && t.checkoutRatio > t.detailRatio) fail("traffic.detailRatio가 0보다 크면 checkoutRatio(${t.checkoutRatio}) <= detailRatio(${t.detailRatio})여야 한다")
    if (t.dwellMeanMs < 1_000) fail("traffic.dwellMean은 1초 이상: ${t.dwellMean}")
    if (t.repollMs < 1_000) fail("traffic.repoll은 1초 이상: ${t.repoll}")
    if (t.partnerRatio !in 0.0..0.95) fail("traffic.partnerRatio는 0 이상 0.95 이하: ${t.partnerRatio}")
    if (t.filterChangeRatio !in 0.0..1.0) fail("traffic.filterChangeRatio는 0 ~ 1")
    if (t.subRegionMax != null && t.subRegionMax < 1) fail("traffic.subRegionMax는 1 이상: ${t.subRegionMax}")
    if (t.scrollDist !in setOf("geometric", "fixed")) fail("traffic.scrollDist는 geometric이나 fixed: ${t.scrollDist}")
    t.detailOnly?.let { d ->
        if ((d.rps > 0) == (d.users > 0)) fail("traffic.detailOnly는 rps와 users 중 정확히 하나가 0보다 커야 한다")
        if (d.rps < 0 || d.users < 0) fail("traffic.detailOnly의 rps와 users는 0 이상")
        if (d.users > 0 && d.shape != null) fail("traffic.detailOnly.users에는 shape를 줄 수 없다")
        if (d.target !in setOf("spread", "hot")) fail("traffic.detailOnly.target은 spread나 hot: ${d.target}")
        if (!d.effectiveShape.matches(Regex("constant|burst:[0-9.]+:\\d+:\\d+"))) fail("traffic.detailOnly.shape가 틀렸다: ${d.effectiveShape}")
        if (d.users == 0 && t.shape.startsWith("burst") && d.effectiveShape.startsWith("burst")) {
            fail("traffic.shape와 traffic.detailOnly.shape가 둘 다 burst다(버스트 구간이 하나여야 한다)")
        }
    }
    val perDetail = legacyModel.callsPerDetail
    if (perDetail != "auto" && !(perDetail is Number && perDetail.toDouble() >= 0)) fail("legacyModel.callsPerDetail은 auto이거나 0 이상의 수: $perDetail")
    if (legacyModel.callsPerPartnerRequest < 0) fail("legacyModel.callsPerPartnerRequest는 0 이상")
    if (prices.skew < 0) fail("prices.skew는 0 이상")
    detail?.let { d ->
        d.recheckThreshold?.let { if (it <= 0 || it >= 1) fail("detail.recheckThreshold는 0 초과 1 미만: $it") }
        d.waitCapMs?.let { if (it < 100) fail("detail.waitCap은 100ms 이상: ${d.waitCap}") }
    }
    audit?.let { a ->
        a.listSampleRate?.let { if (it <= 0 || it > 1) fail("audit.listSampleRate는 0 초과 1 이하: $it") }
        a.coverageSampleRate?.let { if (it <= 0 || it > 1) fail("audit.coverageSampleRate는 0 초과 1 이하: $it") }
    }
    budget?.let { b ->
        val detailShare = b.detailShare ?: 0.1
        val listWaitShare = b.listWaitShare ?: 0.05
        if (detailShare < 0 || listWaitShare < 0 || detailShare + listWaitShare >= 1) fail("budget.detailShare, listWaitShare는 0 이상이고 합이 1 미만이어야 한다")
    }
    if (assert.any { it in setOf("U1", "U2", "U4") } && t.detailRatio <= 0) fail("U1, U2, U4를 판정하려면 traffic.detailRatio가 0보다 커야 한다(판정할 화면이 생기지 않는다)")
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
