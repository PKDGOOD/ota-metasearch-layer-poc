package io.github.pkdgood.metasearchlayer.lab.audit

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 판정에 필요한 설정. 실험 설정과 공급사 프로필에서 만든다. */
data class JudgeConfig(
    val name: String,
    val seed: Long,
    val startedAtMs: Long,
    /** 부하를 건 시간(초) */
    val durationSec: Double,
    val asserts: List<String>,
    val limits: Map<String, SupplierLimit>,
    val shares: Map<String, Double>,
    val legacyModel: LegacyModel,
    val storeMemoryCapMb: Long,
    val propertiesPerRegion: Double,
    /** 조합 후보의 평균 박수. 이론 한계의 Δ를 구할 때 대상 하나가 걸치는 단위 수로 쓴다. */
    val avgNights: Double,
    /** 중단 구간의 수 */
    val outages: Int,
    val checkoutTimeoutMs: Long = 5_000,
    /** 이보다 적은 커버리지 스냅샷으로는 Q1을 판정하지 않는다(08 문서 7절) */
    val minCoverageSnapshots: Int = 30,
    /** 2단계. 가격 확인 결과를 고정하지 않아 I4를 정답과 직접 비교하는 공급사(방언 B). 비면 1단계 방식 */
    val directI4Suppliers: Set<String> = emptySet(),
    /** 2단계. 공급사 -> `faults`가 `limitPermits`를 직전 값보다 낮추는 횟수(I2의 `k`) */
    val limitDrops: Map<String, Int> = emptyMap(),
    /** 2단계. 한도를 넘으면 차단하는 공급사(프로필에 `limit.blockFor`) */
    val blockingSuppliers: Set<String> = emptySet(),
    /** 2단계. U1과 U4를 판정하는 최소 표본(08 문서 6.4) */
    val minExperienceSamples: Int = 30,
    /** 2단계 이론 한계의 입력. null이면 1단계 방식의 `theoreticalFreshness`만 낸다 */
    val theory: TheorySource? = null,
    /** 3단계. 설정의 앱 레플리카 수. I2의 근거를 확인하는 데 쓴다(08 문서 6.6) */
    val replicas: Int = 1,
    /** 3단계. `assert`에 I3이 있을 때의 장애 공급사와 구간 */
    val i3: I3Plan? = null,
)

/** 이론 한계(08 문서 6.1)의 입력. 읽지 못했으면 [Unavailable]이고 값은 null, 이유는 `note`다. */
sealed interface TheorySource {
    data class Inputs(
        val targets: Map<String, SupplierTargets>,
        val policies: PolicyLookup,
        val runningPolicy: String,
        val maxRate: Double,
    ) : TheorySource

    data class Unavailable(val note: String) : TheorySource
}

data class Measured(
    val realtimeMatchRate: Double?,
    val listInclusionRate: Double?,
    val listInclusionTop80: Double?,
    val emptyListWithBookable: Int,
    val selectionFailureRate: Double?,
    val quoteCounts: QuoteCounts,
    val supplierCallsPerSec: Map<String, Double>,
    val pricesPerCall: Double?,
    val listP95Ms: Double?,
    val quoteP95Ms: Double?,
    val legacyCallsPerSec: Double,
    val demandToBudgetActual: Double,
    val theoreticalFreshness: Double?,
    val storeMemoryMaxBytes: Double?,
    val samples: Map<String, Int>,
    val supplierCallsPerSecBeforeBurst: Double? = null,
    val supplierCallsPerSecDuringBurst: Double? = null,
    // 2단계(08 문서 7절). 값을 구할 수 없으면 null
    val firstSelectionFailureRate: Double? = null,
    val idealFailureRate: Double? = null,
    val idealFailureRateAtLastView: Double? = null,
    val ideal: IdealSummary? = null,
    val secondFailures: SecondFailures? = null,
    val priceMatchRate: Double? = null,
    val priceMismatch: Map<String, Int>? = null,
    val unbookableInDetailRate: Double? = null,
    val soldOutMeanwhileRate: Double? = null,
    val unbookableButBookable: Int? = null,
    val detailRefetchRate: Double? = null,
    val detailRefetchOutcomes: Map<String, Map<String, Map<String, Long>>>? = null,
    val partnerPricedRate: Double? = null,
    val listWaitOutcomes: Map<String, Long>? = null,
    val budgetGranted: Map<String, Map<String, Long>>? = null,
    val limitSignals: Map<String, Map<String, Long>>? = null,
    val detailP95Ms: Double? = null,
    val listNowaitP95Ms: Double? = null,
    val partnerP95Ms: Double? = null,
    val nfr1: Nfr1? = null,
    val theoreticalLimit: TheoreticalLimitSummary? = null,
    val i4: Map<String, I4Summary>? = null,
    val windows: WindowsSummary? = null,
    // 3단계(08 문서 6.6, 7절). 값을 구할 수 없으면 null
    val replicas: Int? = null,
    val replicasObserved: Int? = null,
    val budgetUtilization: Map<String, Double>? = null,
    val grantedByInstance: Map<String, Map<String, Long>>? = null,
    val scorerHolders: Map<String, ScorerHoldersSummary>? = null,
    val i3: I3Summary? = null,
)

data class ScorerHoldersSummary(val max: Int, val atEnd: Int?)

data class IdealSummary(val targets: Int, val failures: Int, val notSelectable: Int, val unmatched: Int)

data class I4Summary(val checked: Int, val violations: Int, val matchedAtWindowEnd: Int, val unverifiable: Int)

/** N1의 네 값(비율). 그 실행에 요청이 없으면 null */
data class Nfr1(
    val listWithin300ms: Double?,
    val listNowaitWithin300ms: Double?,
    val detailRefetchedWithinCap: Double?,
    val detailNotRefetchedWithin300ms: Double?,
    val partnerWithinDeadline: Double?,
)

data class TheoreticalLimitSummary(
    val binaryOptimal: Double?,
    val harmonicOptimal: Double?,
    val running: Double?,
    val targets: Map<String, TargetCounts>,
    val observationsPerSec: Map<String, Double>,
    val note: String?,
)

data class WindowsSummary(val baseline: WindowMetrics, val hold: WindowMetrics)

data class Summary(
    val name: String,
    val startedAtMs: Long,
    val durationSec: Double,
    val seed: Long,
    val measures: Measured,
    val verdicts: Map<String, Verdict>,
    /** 판정한 항목이 모두 통과면 true, 하나라도 실패면 false, 실패는 없으나 판단하지 못한 것이 있으면 null */
    val pass: Boolean?,
) {
    /** 판정이 모두 통과면 0, 실패나 판단 불가가 있으면 1(08 문서 5절 10단계) */
    val exitCode: Int get() = if (pass == true) 0 else 1
}

/** 8절 6절의 측정과 판정을 모아 `summary`를 만든다. 정답은 [GroundTruth]에서만 얻는다. */
object Judge {
    fun judge(config: JudgeConfig, log: AuditLog, metrics: CollectedMetrics, truth: GroundTruth): Summary {
        val match = Measures.realtimeMatch(log.listSamples, truth)
        val cells = Measures.coverageCells(log.coverageSnapshots, truth)
        val inclusion = Measures.listInclusion(cells)
        val top80 = Measures.listInclusionTop80(log.listSamples, cells)
        val empty = Measures.emptyListWithBookable(log.listSamples, truth)
        val counts = Measures.quoteCounts(log.quotes)

        val callsPerSec = metrics.supplierRequestsInRun.mapValues { it.value / config.durationSec }
        val totalCalls = metrics.supplierRequestsInRun.values.sum()
        val s2 = metrics.stage2
        val legacy = Theory.legacyCallsPerSec(
            metrics.listRequests.toLong(), metrics.quoteRequests.toLong(), config.durationSec, config.legacyModel,
            s2.detailRequests.toLong(), s2.partnerRequests.toLong(),
        )
        val screens = log.detailSamples.isNotEmpty() || log.quotes.any { it.screenId != null }
        val ideal = if (screens) IdealLine.compute(log.quotes, log.detailSamples, truth) else null
        val second = if (screens) SecondFailures.compute(log.quotes, truth) else null
        val honesty = if (log.detailSamples.any { it.listed != null }) PriceHonesty.compute(log.detailSamples, truth) else null
        val directQuotes = log.quotes.filter { it.supplierId in config.directI4Suppliers }
        val direct = config.directI4Suppliers.associateWith { sid -> QuoteAudit.verifyDirect(directQuotes.filter { it.supplierId == sid }, truth) }
            .filter { (sid, _) -> directQuotes.any { it.supplierId == sid } }
        val theoryLimit = theoryLimit(config.theory)
        val measured = Measured(
            realtimeMatchRate = match.rate,
            listInclusionRate = inclusion.rate,
            listInclusionTop80 = top80.rate,
            emptyListWithBookable = empty,
            selectionFailureRate = Measures.selectionFailureRate(counts),
            quoteCounts = counts,
            supplierCallsPerSec = callsPerSec,
            supplierCallsPerSecBeforeBurst = metrics.burstCalls?.let { b -> b.baseline?.let { it / b.baselineSec } },
            supplierCallsPerSecDuringBurst = metrics.burstCalls?.let { b -> b.hold?.let { it / b.holdSec } },
            pricesPerCall = if (totalCalls > 0) metrics.projectorAppliedInRun / totalCalls else null,
            listP95Ms = metrics.listP95Ms["all"],
            quoteP95Ms = metrics.quoteP95Ms,
            legacyCallsPerSec = legacy,
            demandToBudgetActual = Theory.demandToBudget(legacy, config.limits.values),
            theoreticalFreshness = theoryLimit?.freshness ?: if (config.theory == null) theoreticalFreshness(config, log, metrics, truth) else null,
            storeMemoryMaxBytes = metrics.storeMemoryMaxBytes,
            samples = mapOf("listSample" to log.listSamples.size, "coverageSnapshot" to log.coverageSnapshots.size, "quote" to log.quotes.size) +
                if (log.detailSamples.isEmpty()) emptyMap() else mapOf(
                    "detailSample" to log.detailSamples.size,
                    "honestyPairs" to (honesty?.pairs ?: 0),
                    "honestyPairsUsed" to (honesty?.pairsUsed ?: 0),
                ),
            firstSelectionFailureRate = ideal?.firstSelectionFailureRate,
            idealFailureRate = ideal?.idealFailureRate,
            idealFailureRateAtLastView = ideal?.idealFailureRateAtLastView,
            ideal = ideal?.let { IdealSummary(it.targets, it.failures, it.notSelectable, it.unmatched) },
            secondFailures = second,
            priceMatchRate = honesty?.priceMatchRate,
            priceMismatch = honesty?.mismatch,
            unbookableInDetailRate = honesty?.unbookableInDetailRate,
            soldOutMeanwhileRate = honesty?.soldOutMeanwhileRate,
            unbookableButBookable = honesty?.unbookableButBookable,
            detailRefetchRate = if (s2.detailRequests > 0) s2.detailRequestsCalled / s2.detailRequests else null,
            detailRefetchOutcomes = refetchOutcomes(s2.detailRefetch),
            partnerPricedRate = if (s2.partnerItemsTotal > 0) s2.partnerItemsPriced / s2.partnerItemsTotal else null,
            listWaitOutcomes = s2.listWait.mapValues { it.value.roundToLong() },
            budgetGranted = s2.budgetGranted.mapValues { (_, byClass) -> byClass.mapValues { it.value.roundToLong() } },
            limitSignals = s2.limitSignals.mapValues { (_, bySignal) -> bySignal.mapValues { it.value.roundToLong() } },
            detailP95Ms = s2.detailP95Ms,
            listNowaitP95Ms = s2.listNowaitP95Ms,
            partnerP95Ms = s2.partnerP95Ms,
            nfr1 = nfr1(s2),
            theoreticalLimit = theoryLimit?.let {
                TheoreticalLimitSummary(it.binaryOptimal, it.harmonicOptimal, it.running, it.targets, it.observationsPerSec, it.note)
            },
            i4 = direct.takeIf { it.isNotEmpty() }?.mapValues { (_, r) -> I4Summary(r.checked, r.violations, r.matchedAtWindowEnd, r.unverifiable) },
            windows = if (s2.baselineWindow != null && s2.holdWindow != null) WindowsSummary(s2.baselineWindow, s2.holdWindow) else null,
            replicas = config.replicas,
            replicasObserved = metrics.stage3.replicasObserved?.roundToInt(),
            budgetUtilization = budgetUtilization(config, s2.budgetGranted),
            grantedByInstance = metrics.stage3.grantedByInstance.takeIf { it.isNotEmpty() }
                ?.mapValues { (_, byInstance) -> byInstance.mapValues { it.value.roundToLong() } },
            scorerHolders = metrics.stage3.scorerHolders.takeIf { it.isNotEmpty() }
                ?.mapValues { (_, h) -> ScorerHoldersSummary(h.max.roundToInt(), h.atEnd?.roundToInt()) },
            i3 = config.i3?.let { plan -> metrics.stage3.i3?.let { I3.summary(plan, it) } },
        )

        val all = linkedMapOf<String, () -> Verdict>(
            "I1" to { i1(metrics, config.outages) },
            "I2" to { i2Instances(i2(metrics, config.limits, config.limitDrops, config.blockingSuppliers), config.replicas, measured, config.limits.keys) },
            "I4" to { i4(log.quotes, truth, config, direct) },
            "Q1" to { q1(measured, config.minCoverageSnapshots, log.listSamplesWithoutFirstPage) },
            "Q2" to { q2(counts) },
            "Q3" to { q3(metrics, config.storeMemoryCapMb) },
            "G1" to { g1(metrics.burstCalls) },
            "U1" to { u1(ideal, config.minExperienceSamples) },
            "U2" to { u2(second) },
            "U4" to { u4(honesty, config.minExperienceSamples) },
            "N1" to { n1(s2, metrics.listRequests) },
            "I3" to { I3.verdict(config.i3, metrics.stage3.i3) },
        )
        val verdicts = config.asserts.associateWith { gate(it, all.getValue(it)(), metrics.auditPublishFailed) }
        val pass = when {
            verdicts.values.any { it.pass == false } -> false
            verdicts.values.any { it.pass == null } -> null
            else -> true
        }
        return Summary(config.name, config.startedAtMs, config.durationSec, config.seed, measured, verdicts, pass)
    }

    /** 그 판정이 기대는 기록 종류 */
    private val recordTypes = mapOf(
        "I4" to listOf("QUOTE"), "Q2" to listOf("QUOTE"), "Q1" to listOf("LIST_SAMPLE", "COVERAGE_SNAPSHOT"),
        "U1" to listOf("QUOTE", "DETAIL_SAMPLE"), "U2" to listOf("QUOTE", "DETAIL_SAMPLE"), "U4" to listOf("DETAIL_SAMPLE"),
    )

    /**
     * 기록 발행이 실패한 종류에 기대는 판정은 통과로 두지 않는다(기록이 빠졌을 수 있다). 통과였다면 판정 불가(null)로 바꾸고
     * 이유를 적는다. 이미 찾은 위반은 빠진 기록으로 사라지지 않으므로 실패는 그대로 둔다.
     */
    fun gate(id: String, verdict: Verdict, publishFailed: Map<String, Double>): Verdict {
        val lost = recordTypes[id].orEmpty().filter { (publishFailed[it] ?: 0.0) > 0 }
        if (lost.isEmpty() || verdict.pass != true) return verdict
        val why = lost.joinToString { "$it ${publishFailed.getValue(it).toLong()}건" }
        return Verdict(null, "대조용 기록 발행 실패($why)로 판정 불가. 읽은 기록의 판정: ${verdict.detail}")
    }

    fun i1(metrics: CollectedMetrics, outages: Int): Verdict {
        val browse = metrics.gatewayCallsOnBrowse
        if (browse > 0) return Verdict(false, "탐색 스레드에서 게이트웨이 호출 ${browse.toLong()}건")
        val details = mutableListOf("탐색 스레드의 게이트웨이 호출 0건")
        var unknown = false
        var failed = false
        for (i in 0 until outages) {
            val before = metrics.listP95Ms["beforeOutage$i"]
            val during = metrics.listP95Ms["duringOutage$i"]
            if (i in metrics.outageBaselineIncomplete) {
                unknown = true
                details += "중단 #$i: 직전 같은 길이의 기준 구간이 부하 구간 안에 없어 비교 불가"
            } else if (before == null || during == null) {
                unknown = true
                details += "중단 #$i: p95를 구하지 못함(before=$before, during=$during)"
            } else {
                val ok = during <= before * 1.1
                if (!ok) failed = true
                details += "중단 #$i: 리스트 p95 전 ${before}ms, 중 ${during}ms(허용 ${before * 1.1}ms)"
            }
        }
        val detail = metrics.stage2
        if (detail.detailRequests > 0) {
            val cap = detail.detailAllWithinCap
            if (cap == null) {
                unknown = true
                details += "상세 응답 시간 지표를 읽지 못해 상한 확인 불가"
            } else if (cap.within < cap.total) {
                failed = true
                details += "상세 응답 ${cap.total.toLong()}건 중 상한(wait-cap-ms + 100ms) 안 ${cap.within.toLong()}건"
            } else {
                details += "상세 응답 ${cap.total.toLong()}건 모두 상한 안"
            }
        }
        val pass = if (failed) false else if (unknown) null else true
        return Verdict(pass, details.joinToString("; "))
    }

    /**
     * 공급사마다 `rate_limited`, `blocked`, 구간 최대 요청 수를 본다. `drops`는 `faults`가 `limitPermits`를 낮추는 횟수 `k`.
     * `k = 0`이면 `rate_limited`가 0이어야 한다. `k > 0`이고 차단하는 공급사면 `rate_limited <= k`. `blocked`는 늘 0이어야 한다(NFR-4).
     * `k > 0`이고 차단하지 않는 공급사(방언 A)는 NFR-3의 상한이 3단계에서 정해지므로 위반이 없어도 판정 불가다.
     */
    fun i2(
        metrics: CollectedMetrics, limits: Map<String, SupplierLimit>,
        drops: Map<String, Int> = emptyMap(), blocking: Set<String> = emptySet(),
    ): Verdict {
        val problems = mutableListOf<String>()
        val unknown = mutableListOf<String>()
        limits.forEach { (sid, limit) ->
            val k = drops[sid] ?: 0
            // 카운터 증가량은 정수인데 Prometheus의 increase()는 외삽해 1.0보다 조금 크게 나올 수 있으므로 반올림해 센다
            val limited = (metrics.rateLimited[sid] ?: 0.0).roundToLong()
            // 한도를 낮췄는데 차단하지 않는 공급사는 429 수의 상한을 3단계(NFR-3)에서 정하므로 이 비교를 건너뛴다
            if (k == 0 || sid in blocking) {
                val allowed = if (k > 0) k else 0
                if (limited > allowed) problems += "$sid rate_limited ${limited}건(허용 $allowed)"
            }
            val blocked = (metrics.stage2.blocked[sid] ?: 0.0).roundToLong()
            if (blocked > 0) problems += "$sid 차단 중 호출(blocked) ${blocked}건"
            if (k > 0 && sid !in blocking) unknown += "$sid(한도 하락 ${k}회, 차단하지 않는 공급사의 상한은 3단계에서 정함)"
            val max = metrics.windowRequestsMax[sid]
            if (max == null) unknown += "$sid 구간 최대 요청 수 지표 없음" else if (max > limit.permits) problems += "$sid 구간 최대 ${max.toLong()} > permits ${limit.permits}"
        }
        return when {
            problems.isNotEmpty() -> Verdict(false, problems.joinToString("; "))
            unknown.isNotEmpty() -> Verdict(null, "판정 불가: $unknown")
            else -> Verdict(true, limits.keys.joinToString { sid -> "$sid 구간 최대 ${metrics.windowRequestsMax[sid]?.toLong()} <= ${limits.getValue(sid).permits}" })
        }
    }

    /**
     * I2의 근거(08 문서 6.6). 앱 대수를 재지 못했거나, 관측한 대수가 설정과 다르거나, 담당이 겹친 실행은 I2의 근거가 되지 못한다.
     * 통과였다면 판정 불가로 바꾸고 이유를 적는다. 실패는 그대로 둔다. 한 대(`replicas` 1)에서는 값이 없는 것을 막지 않는다.
     */
    fun i2Instances(base: Verdict, replicas: Int, measured: Measured, sids: Collection<String>): Verdict {
        if (base.pass != true) return base
        val observed = measured.replicasObserved
        val holders = measured.scorerHolders.orEmpty()
        val problems = mutableListOf<String>()
        if (observed != null && observed != replicas) problems += "replicasObserved $observed != replicas $replicas"
        if (observed == null && replicas > 1) problems += "앱 대수를 재지 못함(replicas $replicas)"
        holders.filterValues { it.max > 1 }.forEach { (sid, h) -> problems += "$sid 담당이 겹침(scorerHolders.max ${h.max})" }
        if (replicas > 1) sids.filter { it !in holders }.forEach { sid -> problems += "$sid 담당 게이지를 읽지 못함" }
        if (problems.isNotEmpty()) return Verdict(null, "판정 불가: ${problems.joinToString("; ")}. ${base.detail}")
        if (observed == null && holders.isEmpty()) return base
        return Verdict(true, "${base.detail}; 앱 ${observed ?: "?"}대(설정 $replicas), 담당 최대 ${holders.values.maxOfOrNull { it.max }}")
    }

    /** 공급사마다 받은 토큰 합(모든 등급) ÷ (초당 한도 × 부하 초). 보고만 한다. 받은 토큰 지표가 없으면 null */
    private fun budgetUtilization(config: JudgeConfig, granted: Map<String, Map<String, Double>>): Map<String, Double>? =
        config.limits.mapNotNull { (sid, limit) ->
            granted[sid]?.let { byClass -> sid to byClass.values.sum() / (limit.perSecond * config.durationSec) }
        }.toMap().takeIf { it.isNotEmpty() }

    fun q1(measured: Measured, minSnapshots: Int, listSamplesWithoutFirstPage: Int = 0): Verdict {
        val snapshots = measured.samples.getValue("coverageSnapshot")
        if (snapshots < minSnapshots) return Verdict(null, "커버리지 스냅샷 ${snapshots}건(최소 ${minSnapshots}건 필요)")
        val top80 = measured.listInclusionTop80 ?: return Verdict(null, "상위 80% 조건에 팔 수 있는 숙소가 있는 스냅샷이 없음")
        val ok = top80 >= 0.95 && measured.emptyListWithBookable == 0
        return Verdict(ok, "listInclusionTop80=$top80(0.95 이상), emptyListWithBookable=${measured.emptyListWithBookable}(0)" +
            if (listSamplesWithoutFirstPage > 0) ", firstPage가 없어 emptyListWithBookable에서 뺀 ListSample ${listSamplesWithoutFirstPage}건" else "")
    }

    fun q2(counts: QuoteCounts): Verdict {
        val n = counts.unverified["NO_BUDGET"] ?: 0
        return Verdict(n == 0, "NO_BUDGET으로 확인하지 못한 결제 ${n}건")
    }

    /** 버스트 전 평상시 구간과 유지 구간의 공급사 호출률 변화가 5% 이내인지 본다(08 문서 6절). */
    fun g1(burst: BurstCalls?): Verdict {
        if (burst == null) return Verdict(null, "traffic.shape이 burst가 아니라 판정 불가")
        val baselineCalls = burst.baseline ?: return Verdict(null, "평상시 구간(${burst.baselineSec}초)의 호출 수를 구하지 못해(20초 미만이거나 측정 없음) 판정 불가")
        val holdCalls = burst.hold ?: return Verdict(null, "유지 구간(${burst.holdSec}초)의 호출 수를 구하지 못해(10초 미만이거나 측정 없음) 판정 불가")
        val base = baselineCalls / burst.baselineSec
        val during = holdCalls / burst.holdSec
        // abs(유지 − 평상시) ÷ 평상시 <= 0.05를 초당 호출률 대신 호출 수의 교차 곱셈으로 비교해, 정확히 5%가 부동소수점 오차로 실패하지 않게 한다.
        val diff = Math.abs(holdCalls * burst.baselineSec - baselineCalls * burst.holdSec)
        val pass = 20 * diff <= baselineCalls * burst.holdSec
        return Verdict(pass, "공급사 호출률 평상시 ${base}/s, 유지 ${during}/s(변화 5% 이내여야 함)")
    }

    /**
     * I4. 가격 확인 결과를 고정하는 공급사는 공급사가 내준 기록과(1단계), 고정하지 않는 공급사(`direct`)는 정답과 직접 비교한다(08 문서 6.4).
     * 위반이 하나라도 있으면 실패, 없고 `unverifiable`이 있으면 판정 불가.
     */
    fun i4(
        quotes: List<io.github.pkdgood.metasearchlayer.core.event.QuoteRecord>, truth: GroundTruth, config: JudgeConfig,
        direct: Map<String, QuoteAudit.DirectResult>,
    ): Verdict {
        val pinned = quotes.filter { it.supplierId !in config.directI4Suppliers }
        val pinnedVerdict = QuoteAudit.verdict(QuoteAudit.verify(pinned, truth, config.checkoutTimeoutMs))
        if (direct.isEmpty()) return pinnedVerdict
        val directVerdict = QuoteAudit.directVerdict(direct)
        val pass = when {
            pinnedVerdict.pass == false || directVerdict.pass == false -> false
            directVerdict.pass == null -> null
            else -> true
        }
        return Verdict(pass, "${pinnedVerdict.detail}; ${directVerdict.detail}")
    }

    /** U1: 대상이 30개 이상이고 `firstSelectionFailureRate <= idealFailureRate + 0.02`. 수로 비교한다(08 문서 6.4). */
    fun u1(ideal: IdealLine?, minTargets: Int): Verdict {
        if (ideal == null || ideal.targets < minTargets) return Verdict(null, "이상선의 대상 ${ideal?.targets ?: 0}개(최소 ${minTargets}개 필요, 같은 화면의 DetailSample이 없는 ${ideal?.unmatched ?: 0}건 제외)")
        val ok = 50L * ideal.selectionFailures <= 50L * ideal.failures + ideal.targets
        return Verdict(ok, "첫 결제 확인 ${ideal.targets}건 중 실패 ${ideal.selectionFailures}건, 이상선 실패 ${ideal.failures}건(허용: 이상선 + 2%p)")
    }

    /** U2: `avoidable`인 두 번째 실패가 0. 첫 실패 뒤 유효 시간 안에 다시 고른 화면이 없으면 판정 불가. */
    fun u2(second: SecondFailures?): Verdict {
        if (second == null || second.reselectedScreens == 0) return Verdict(null, "첫 실패 뒤 유효 시간 안에 다시 고른 화면이 없음")
        return Verdict(second.avoidable == 0, "다시 고른 화면 ${second.reselectedScreens}개, avoidable ${second.avoidable}건(0이어야 함), afterRefresh ${second.afterRefresh}건(보고만)")
    }

    /** U4: 쌍이 30개 이상이고 `unbookableInDetailRate <= soldOutMeanwhileRate + 0.02`. 수로 비교한다. */
    fun u4(h: PriceHonesty?, minPairs: Int): Verdict {
        if (h == null || h.pairsUsed < minPairs) return Verdict(null, "리스트와 상세의 가격 쌍 ${h?.pairsUsed ?: 0}개(최소 ${minPairs}개 필요)")
        val ok = 50L * h.unbookableInDetail <= 50L * h.soldOutMeanwhile + h.pairsUsed
        return Verdict(ok, "쌍 ${h.pairsUsed}개 중 상세에서 예약 불가 ${h.unbookableInDetail}건, 그사이 품절 ${h.soldOutMeanwhile}건(허용: 그사이 품절 + 2%p), 예약 불가인데 정답은 팔 수 있음 ${h.unbookableButBookable}건")
    }

    /** N1(NFR-1): 리스트, 상세(다시 묻지 않음), 상세(다시 물음), 서버 간 조회 중 그 실행에 요청이 있는 것을 모두 만족. 보간 없이 버킷 수로 센다. */
    fun n1(s2: Stage2Metrics, listRequests: Double = 0.0): Verdict {
        val parts = mutableListOf<String>()
        var failed = false
        var checked = 0
        var unknown = false
        // 버킷이 null이면 측정 없음이다. 그 범주에 요청이 있었는데 평가하지 못하면 판정 불가이고, 요청이 없었으면 건너뛴다.
        fun item(name: String, bucket: BucketCount?, requested: Boolean, ok: (BucketCount) -> Boolean, rule: String) {
            if (bucket == null) {
                if (requested) {
                    unknown = true
                    parts += "$name: 요청이 있으나 지표를 읽지 못해 판정 불가"
                } else {
                    parts += "$name: 요청이 없어 건너뜀"
                }
                return
            }
            if (bucket.total <= 0) {
                parts += "$name: 요청이 없어 건너뜀"
                return
            }
            checked++
            val pass = ok(bucket)
            if (!pass) failed = true
            parts += "$name: ${bucket.within.toLong()}/${bucket.total.toLong()} ($rule) ${if (pass) "통과" else "실패"}"
        }
        item("리스트", s2.list300ms, listRequests > 0, { 20 * it.within >= 19 * it.total }, "300ms 안 0.95 이상")
        item("상세(다시 묻지 않음)", s2.detailNotRefetched300ms, s2.detailRequests > 0, { 20 * it.within >= 19 * it.total }, "300ms 안 0.95 이상")
        item("상세(다시 물음)", s2.detailRefetchedWithinCap, s2.detailRequests > 0, { it.within >= it.total }, "wait-cap-ms + 100ms 안 모두")
        item("서버 간 조회", s2.partnerWithinDeadline, s2.partnerRequests > 0, { 100 * it.within >= 99 * it.total }, "deadline-ms 안 0.99 이상")
        val listNowait = s2.listNowait300ms?.takeIf { it.total > 0 }?.let { " 참고: 기다리지 않은 리스트 ${it.within.toLong()}/${it.total.toLong()}" }.orEmpty()
        val pass = if (failed) false else if (unknown || checked == 0) null else true
        return Verdict(pass, parts.joinToString("; ") + listNowait)
    }

    fun q3(metrics: CollectedMetrics, capMb: Long): Verdict {
        val max = metrics.storeMemoryMaxBytes ?: return Verdict(null, "저장소 메모리 지표가 없음")
        val cap = capMb * 1024 * 1024
        return Verdict(max <= cap, "저장소 메모리 최댓값 ${max.toLong()}B, 상한 ${cap}B")
    }

    private fun theoryLimit(source: TheorySource?): TheoreticalLimit? = when (source) {
        null -> null
        is TheorySource.Unavailable -> TheoreticalLimit.unavailable(source.note)
        is TheorySource.Inputs -> TheoreticalLimit.compute(source.targets, source.policies, source.runningPolicy, source.maxRate)
    }

    /** 공급사를 합쳐 `class` -> `outcome` -> {`joined`, `new`} */
    private fun refetchOutcomes(counts: List<DetailRefetchCount>): Map<String, Map<String, Map<String, Long>>> =
        counts.groupBy { it.clazz }.mapValues { (_, byClass) ->
            byClass.groupBy { it.outcome }.mapValues { (_, byOutcome) ->
                mapOf(
                    "joined" to byOutcome.filter { it.joined }.sumOf { it.count }.roundToLong(),
                    "new" to byOutcome.filter { !it.joined }.sumOf { it.count }.roundToLong(),
                )
            }
        }

    private fun nfr1(s2: Stage2Metrics): Nfr1 {
        fun rate(b: BucketCount?) = b?.takeIf { it.total > 0 }?.let { it.within / it.total }
        return Nfr1(
            rate(s2.list300ms), rate(s2.listNowait300ms), rate(s2.detailRefetchedWithinCap),
            rate(s2.detailNotRefetched300ms), rate(s2.partnerWithinDeadline),
        )
    }

    /**
     * `uniform` 정책의 이론 한계(08 문서 6절). 스펙이 정하지 않은 입력은 이렇게 잡는다.
     * 대상 수 N = 표본에 나온 (지역, 조합) 수 × 지역당 평균 숙소 수 × 공급사 `share`의 합,
     * 초당 관측 수 R = 실행 구간에 반영한 이벤트 ÷ 시간, Δ = 변경 빈도 × 평균 박수.
     */
    private fun theoreticalFreshness(config: JudgeConfig, log: AuditLog, metrics: CollectedMetrics, truth: GroundTruth): Double? {
        val stays = (log.listSamples.map { it.regionId to it.stayKey } + log.coverageSnapshots.map { it.regionId to it.stayKey }).toSet().size
        val n = stays * config.propertiesPerRegion * config.shares.values.sum()
        val r = metrics.projectorAppliedInRun / config.durationSec
        if (n <= 0 || r <= 0) return null
        val toMs = config.startedAtMs + (config.durationSec * 1000).toLong()
        val changes = config.limits.keys.map { truth.changes(it, config.startedAtMs, toMs) }
        val units = changes.sumOf { it.units }
        if (units <= 0) return null
        val delta = Theory.changeFrequency(changes.sumOf { it.changes }, units, config.durationSec, config.avgNights)
        return Theory.theoreticalFreshness(n, r, delta)
    }
}
