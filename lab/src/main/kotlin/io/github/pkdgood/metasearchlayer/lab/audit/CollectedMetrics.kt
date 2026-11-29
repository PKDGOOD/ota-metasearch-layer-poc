package io.github.pkdgood.metasearchlayer.lab.audit

/** `metrics.json`에 쓰는, 실행에서 수집한 지표 원본(08 문서 5절 7단계). */
data class CollectedMetrics(
    /** `metasearchlayer_gateway_calls_on_browse_total`의 합 */
    val gatewayCallsOnBrowse: Double,
    /** 공급사 -> 실행 구간의 `mocksupplier_requests_total{outcome="rate_limited"}` 증가분 */
    val rateLimited: Map<String, Double>,
    /** 공급사 -> 실행 구간 안에서 본 `mocksupplier_window_requests_max`의 최댓값(지표가 지금까지의 최댓값이라 이전 실행의 값이 남을 수 있다) */
    val windowRequestsMax: Map<String, Double>,
    /** 실행 구간(부하 시작 ~ 수집)에 반영기가 반영한 이벤트 수 */
    val projectorAppliedInRun: Double,
    /** 공급사 -> 실행 구간의 `mocksupplier_requests_total` 증가분 */
    val supplierRequestsInRun: Map<String, Double>,
    val listRequests: Double,
    val quoteRequests: Double,
    /** 구간 이름("all", 중단마다 "beforeOutage<i>", "duringOutage<i>") -> 리스트 응답 시간 p95(ms). 데이터가 없으면 null */
    val listP95Ms: Map<String, Double?>,
    val quoteP95Ms: Double?,
    val storeMemoryMaxBytes: Double?,
    /** 기록 종류(`LIST_SAMPLE`, `COVERAGE_SNAPSHOT`, `QUOTE`) -> 실행 구간의 `metasearchlayer_audit_publish_failed_total` 증가분 */
    val auditPublishFailed: Map<String, Double> = emptyMap(),
    /** 직전 같은 길이의 기준 구간이 부하 구간 안에 온전히 없는 중단의 번호. 그 중단의 I1 p95 비교는 판정 불가다. */
    val outageBaselineIncomplete: Set<Int> = emptySet(),
    /** `traffic.shape`이 burst일 때의 G1용 호출 수. burst가 아니면 null. */
    val burstCalls: BurstCalls? = null,
)

/**
 * 버스트 전 평상시 구간과 유지 구간의 공급사 호출 수(공급사 합)와 구간 길이(초). 길이가 달라 초당 호출률로 견준다.
 * 구간이 너무 짧거나 Prometheus가 값을 주지 못하면(결과가 비거나 NaN) 그 구간의 호출 수는 null(측정 없음)이다.
 */
data class BurstCalls(val baselineSec: Double, val baseline: Double?, val holdSec: Double, val hold: Double?)
