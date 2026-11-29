package io.github.pkdgood.metasearchlayer.lab.audit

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
)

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
)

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
        val legacy = Theory.legacyCallsPerSec(
            metrics.listRequests.toLong(), metrics.quoteRequests.toLong(), config.durationSec, config.legacyModel,
        )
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
            theoreticalFreshness = theoreticalFreshness(config, log, metrics, truth),
            storeMemoryMaxBytes = metrics.storeMemoryMaxBytes,
            samples = mapOf("listSample" to log.listSamples.size, "coverageSnapshot" to log.coverageSnapshots.size, "quote" to log.quotes.size),
        )

        val all = linkedMapOf<String, () -> Verdict>(
            "I1" to { i1(metrics, config.outages) },
            "I2" to { i2(metrics, config.limits) },
            "I4" to { QuoteAudit.verdict(QuoteAudit.verify(log.quotes, truth, config.checkoutTimeoutMs)) },
            "Q1" to { q1(measured, config.minCoverageSnapshots, log.listSamplesWithoutFirstPage) },
            "Q2" to { q2(counts) },
            "Q3" to { q3(metrics, config.storeMemoryCapMb) },
            "G1" to { g1(metrics.burstCalls) },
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
        val pass = if (failed) false else if (unknown) null else true
        return Verdict(pass, details.joinToString("; "))
    }

    fun i2(metrics: CollectedMetrics, limits: Map<String, SupplierLimit>): Verdict {
        val problems = mutableListOf<String>()
        val unknown = mutableListOf<String>()
        limits.forEach { (sid, limit) ->
            val limited = metrics.rateLimited[sid] ?: 0.0
            if (limited > 0) problems += "$sid rate_limited ${limited.toLong()}건"
            val max = metrics.windowRequestsMax[sid]
            if (max == null) unknown += sid else if (max > limit.permits) problems += "$sid 구간 최대 ${max.toLong()} > permits ${limit.permits}"
        }
        return when {
            problems.isNotEmpty() -> Verdict(false, problems.joinToString("; "))
            unknown.isNotEmpty() -> Verdict(null, "구간 최대 요청 수 지표가 없음: $unknown")
            else -> Verdict(true, limits.keys.joinToString { sid -> "$sid 구간 최대 ${metrics.windowRequestsMax[sid]?.toLong()} <= ${limits.getValue(sid).permits}" })
        }
    }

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

    fun q3(metrics: CollectedMetrics, capMb: Long): Verdict {
        val max = metrics.storeMemoryMaxBytes ?: return Verdict(null, "저장소 메모리 지표가 없음")
        val cap = capMb * 1024 * 1024
        return Verdict(max <= cap, "저장소 메모리 최댓값 ${max.toLong()}B, 상한 ${cap}B")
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
