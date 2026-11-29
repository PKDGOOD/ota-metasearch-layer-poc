package io.github.pkdgood.metasearchlayer.lab.audit

import kotlin.math.roundToLong

/** `faults`의 항목 하나. `at`은 부하 시작부터의 밀리초 */
data class FaultEntry(val atMs: Long, val supplier: String, val set: Map<String, Any>)

/** 부하 시작을 0으로 한 구간(초). 시작 이상, 끝 미만 */
data class SecRange(val fromSec: Long, val toSec: Long) {
    fun lengthSec(): Long = toSec - fromSec
}

/**
 * I3의 장애 공급사, 다른 공급사, 두 구간(08 문서 6.6).
 * @property baseline 평상시 `B`
 * @property fault 장애 `D`
 */
data class I3Plan(val faulted: List<String>, val others: List<String>, val baseline: SecRange, val fault: SecRange) {
    companion object {
        /** 평상시 구간은 부하가 막 시작해 출렁이는 때를, 장애 구간은 막 시작된 전환기를 뺀다 */
        const val SETTLE_SEC = 30L

        /** 두 구간 모두 이 길이 이상이어야 판정한다 */
        const val MIN_WINDOW_SEC = 60L

        private fun number(f: FaultEntry, key: String) = (f.set[key] as? Number)?.toDouble()

        private fun isFault(f: FaultEntry, profileErrorRates: Map<String, Double>): Boolean =
            f.set["outage"] == true ||
                (number(f, "latencyMultiplier")?.let { it > 1 } ?: false) ||
                (number(f, "errorRate")?.let { it > (profileErrorRates[f.supplier] ?: 0.0) } ?: false)

        private fun isRevert(f: FaultEntry, profileErrorRates: Map<String, Double>): Boolean =
            !isFault(f, profileErrorRates) && (
                f.set["outage"] == false ||
                    (number(f, "latencyMultiplier")?.let { it <= 1 } ?: false) ||
                    (number(f, "errorRate")?.let { it <= (profileErrorRates[f.supplier] ?: 0.0) } ?: false)
                )

        /** `outage`, `latencyMultiplier`, `errorRate`로 장애를 거는 공급사. `limitPermits`, `changeRateMultiplier`만 바꾸는 항목은 장애가 아니다 */
        fun faultedSuppliers(faults: List<FaultEntry>, profileErrorRates: Map<String, Double>): List<String> =
            faults.filter { isFault(it, profileErrorRates) }.map { it.supplier }.distinct()

        /** 장애 공급사가 없거나 다른 공급사가 없으면 [IllegalArgumentException] */
        fun build(faults: List<FaultEntry>, suppliers: List<String>, durationSec: Long, profileErrorRates: Map<String, Double>): I3Plan {
            val faulted = faultedSuppliers(faults, profileErrorRates)
            require(faulted.isNotEmpty()) { "assert에 I3이 있는데 faults에 장애 공급사(outage, latencyMultiplier > 1, errorRate 증가)가 없다" }
            val others = suppliers - faulted.toSet()
            require(others.isNotEmpty()) { "assert에 I3이 있는데 장애를 받지 않는 다른 공급사가 없다" }
            val t0 = faults.filter { isFault(it, profileErrorRates) }.minOf { it.atMs } / 1000
            val end = faulted.maxOf { sid ->
                val lastFault = faults.filter { it.supplier == sid && isFault(it, profileErrorRates) }.maxOf { it.atMs }
                faults.filter { it.supplier == sid && isRevert(it, profileErrorRates) && it.atMs > lastFault }.maxOfOrNull { it.atMs }?.div(1000) ?: durationSec
            }
            return I3Plan(faulted, others, SecRange(SETTLE_SEC, t0), SecRange(t0 + SETTLE_SEC, end))
        }
    }
}

/** 구간 하나에서 공급사 하나를 잰 값. Prometheus가 값을 주지 못했으면 null */
data class I3Window(
    /** `metasearchlayer_sync_calls_total{outcome="ok"}`의 증가량 */
    val syncOkCalls: Double? = null,
    val quoteP95Ms: Double? = null,
    /** `metasearchlayer_quote_seconds_count`의 증가량 */
    val quotes: Double? = null,
    /** `mocksupplier_response_seconds`의 p99(ms). 장애 공급사만 잰다 */
    val mockP99Ms: Double? = null,
)

/** 공급사 -> 구간별 값 */
data class I3Metrics(val baseline: Map<String, I3Window> = emptyMap(), val fault: Map<String, I3Window> = emptyMap())

data class PerWindow<T>(val baseline: T?, val fault: T?)

data class I3Other(val syncOkPerSec: PerWindow<Double>, val quoteP95Ms: PerWindow<Double>, val quotes: PerWindow<Long>)

data class I3Evidence(val syncOkPerSec: PerWindow<Double>, val mockResponseP99Ms: PerWindow<Double>)

/** `summary.json`의 `measures.i3` (08 문서 7절) */
data class I3Summary(
    val faulted: List<String>,
    val baseline: SecRange,
    val fault: SecRange,
    val others: Map<String, I3Other>,
    val faultEvidence: Map<String, I3Evidence>,
)

/** I3 판정(08 문서 6.6). 나빠지는 쪽만 본다. */
object I3 {
    /** 결제 확인 지연 p95를 믿으려면 구간마다 이만큼의 결제 확인이 있어야 한다 */
    const val MIN_QUOTES = 30

    fun summary(plan: I3Plan, m: I3Metrics): I3Summary {
        fun rate(w: I3Window?, range: SecRange) = w?.syncOkCalls?.let { it / range.lengthSec().coerceAtLeast(1) }
        fun at(sid: String, base: Boolean) = (if (base) m.baseline else m.fault)[sid]
        return I3Summary(
            plan.faulted, plan.baseline, plan.fault,
            others = plan.others.associateWith { sid ->
                I3Other(
                    PerWindow(rate(at(sid, true), plan.baseline), rate(at(sid, false), plan.fault)),
                    PerWindow(at(sid, true)?.quoteP95Ms, at(sid, false)?.quoteP95Ms),
                    PerWindow(at(sid, true)?.quotes?.roundToLong(), at(sid, false)?.quotes?.roundToLong()),
                )
            },
            faultEvidence = plan.faulted.associateWith { sid ->
                I3Evidence(
                    PerWindow(rate(at(sid, true), plan.baseline), rate(at(sid, false), plan.fault)),
                    PerWindow(at(sid, true)?.mockP99Ms, at(sid, false)?.mockP99Ms),
                )
            },
        )
    }

    fun verdict(plan: I3Plan?, m: I3Metrics?): Verdict {
        if (plan == null || m == null) return Verdict(null, "I3의 구간이나 지표가 없어 판정 불가")
        val b = plan.baseline
        val d = plan.fault
        if (b.lengthSec() < I3Plan.MIN_WINDOW_SEC || d.lengthSec() < I3Plan.MIN_WINDOW_SEC) {
            return Verdict(null, "구간이 ${I3Plan.MIN_WINDOW_SEC}초 미만이라 판정 불가(평상시 ${b.lengthSec()}초, 장애 ${d.lengthSec()}초)")
        }
        val failed = mutableListOf<String>()
        val unknown = mutableListOf<String>()
        val passed = mutableListOf<String>()
        plan.others.forEach { sid ->
            val before = m.baseline[sid]
            val during = m.fault[sid]
            var ok = true
            // 수집: r_D >= 0.9 r_B 를 10 × calls_D × sec_B >= 9 × calls_B × sec_D 로 비교한다
            val callsB = before?.syncOkCalls
            val callsD = during?.syncOkCalls
            if (callsB == null || callsD == null) {
                unknown += "$sid 수집 호출 수를 읽지 못함"
                ok = false
            } else if (callsB <= 0) {
                unknown += "$sid 평상시 수집 호출이 0건"
                ok = false
            } else if (10 * callsD * b.lengthSec() < 9 * callsB * d.lengthSec()) {
                failed += "$sid 수집 처리량 ${callsB / b.lengthSec()}/s -> ${callsD / d.lengthSec()}/s(10% 넘게 줄면 실패)"
                ok = false
            }
            // 결제: q_D <= 1.1 q_B + 50ms 를 10 × q_D <= 11 × q_B + 500 으로 비교한다
            val qB = before?.quoteP95Ms
            val qD = during?.quoteP95Ms
            val nB = before?.quotes
            val nD = during?.quotes
            // 건수가 모자라면 p95가 없어도(0건이면 NaN) 읽지 못한 것이 아니라 건수 부족이다
            if (nB != null && nD != null && (nB < MIN_QUOTES || nD < MIN_QUOTES)) {
                unknown += "$sid 결제 확인 ${nB.toLong()}건, ${nD.toLong()}건(구간마다 ${MIN_QUOTES}건 필요)"
                ok = false
            } else if (qB == null || qD == null || nB == null || nD == null) {
                unknown += "$sid 결제 확인 지표를 읽지 못함"
                ok = false
            } else if (10 * qD > 11 * qB + 500) {
                failed += "$sid 결제 확인 p95 ${qB}ms -> ${qD}ms(10% + 50ms 넘게 늘면 실패)"
                ok = false
            }
            if (ok) passed += "$sid 수집 ${callsB!! / b.lengthSec()}/s -> ${callsD!! / d.lengthSec()}/s, 결제 p95 ${qB}ms -> ${qD}ms"
        }
        return when {
            failed.isNotEmpty() -> Verdict(false, failed.joinToString("; "))
            unknown.isNotEmpty() -> Verdict(null, "판정 불가: ${unknown.joinToString("; ")}")
            else -> Verdict(true, "장애 ${plan.faulted}, 다른 공급사 ${passed.joinToString("; ")}")
        }
    }
}
