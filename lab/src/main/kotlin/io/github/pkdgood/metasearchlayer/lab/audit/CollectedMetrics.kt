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
    /** 2단계 지표(08 문서 2.2, 6.4, 6.5). 값이 없으면 기본값이다. */
    val stage2: Stage2Metrics = Stage2Metrics(),
    /** 3단계 지표(08 문서 6.6). 값이 없으면 기본값이다. */
    val stage3: Stage3Metrics = Stage3Metrics(),
)

/** 공급사 하나의 `scorer` 담당 수. `max`는 부하 구간 중 가장 컸던 값, `atEnd`는 수집 시점의 값(08 문서 6.6) */
data class ScorerHolders(val max: Double, val atEnd: Double?)

/** 3단계에서 더하는 지표 원본. 앱 지표는 인스턴스별로 긁히므로 모두 집계해서 읽는다. */
data class Stage3Metrics(
    /** 수집 시점의 `count(up{job="app"} == 1)`. 읽지 못했으면 null */
    val replicasObserved: Double? = null,
    /** 공급사 -> 인스턴스 -> 받은 토큰 수(실행 구간의 증가량) */
    val grantedByInstance: Map<String, Map<String, Double>> = emptyMap(),
    val scorerHolders: Map<String, ScorerHolders> = emptyMap(),
    /** `assert`에 I3이 있을 때만 잰다(08 문서 6.6) */
    val i3: I3Metrics? = null,
)

/** `le` 버킷의 수와 전체 수. 판정은 분위수를 보간하지 않고 이 수로 한다(08 문서 2.2). */
data class BucketCount(val within: Double, val total: Double)

/** 버스트의 한 구간(평상시 또는 유지)에서 잰 값(08 문서 6.5 `windows`). 지표가 없으면 null. */
data class WindowMetrics(
    val seconds: Double,
    val supplierCallsPerSec: Double? = null,
    val quoteP95Ms: Double? = null,
    val listP95Ms: Double? = null,
    val detailP95Ms: Double? = null,
    val detailRefetchNoBudget: Double? = null,
    /** 등급 -> 초당 받은 토큰 수 */
    val grantedPerSec: Map<String, Double> = emptyMap(),
)

data class DetailRefetchCount(val sid: String, val clazz: String, val outcome: String, val joined: Boolean, val count: Double)

/** 2단계에서 더하는 지표 원본. 모두 실행 구간의 증가량이거나 히스토그램 버킷 수다. */
data class Stage2Metrics(
    /** 공급사 -> 실행 구간의 `mocksupplier_requests_total{outcome="blocked"}` 증가분 */
    val blocked: Map<String, Double> = emptyMap(),
    /** `metasearchlayer_detail_requests_total`의 전체와 `called="true"` */
    val detailRequests: Double = 0.0,
    val detailRequestsCalled: Double = 0.0,
    /** `metasearchlayer_partner_seconds_count` */
    val partnerRequests: Double = 0.0,
    val partnerItemsPriced: Double = 0.0,
    val partnerItemsTotal: Double = 0.0,
    val detailRefetch: List<DetailRefetchCount> = emptyList(),
    val listWait: Map<String, Double> = emptyMap(),
    /** 공급사 -> 등급 -> 증가량 */
    val budgetGranted: Map<String, Map<String, Double>> = emptyMap(),
    /** 공급사 -> 신호 -> 증가량 */
    val limitSignals: Map<String, Map<String, Double>> = emptyMap(),
    val detailP95Ms: Double? = null,
    val listNowaitP95Ms: Double? = null,
    val partnerP95Ms: Double? = null,
    /** N1과 I1의 버킷 수. 요청이 없으면(전체 0) 건너뛴다. 지표를 읽지 못했으면 null */
    val list300ms: BucketCount? = null,
    val listNowait300ms: BucketCount? = null,
    val detailNotRefetched300ms: BucketCount? = null,
    /** `refetched="true"` 요청 중 `wait-cap-ms + 100ms` 안 */
    val detailRefetchedWithinCap: BucketCount? = null,
    /** 두 라벨 합쳐 `wait-cap-ms + 100ms` 안(I1) */
    val detailAllWithinCap: BucketCount? = null,
    val partnerWithinDeadline: BucketCount? = null,
    /** 공급사 -> 부하 구간 평균 `metasearchlayer_sync_observation_rate`(이론 한계의 `R_s`) */
    val syncObservationRate: Map<String, Double> = emptyMap(),
    /** 공급사 -> `metasearchlayer_sync_targets`의 마지막 값 */
    val syncTargets: Map<String, Double> = emptyMap(),
    /** 평상시와 유지 구간. burst가 아니면 null */
    val baselineWindow: WindowMetrics? = null,
    val holdWindow: WindowMetrics? = null,
)

/**
 * 버스트 전 평상시 구간과 유지 구간의 공급사 호출 수(공급사 합)와 구간 길이(초). 길이가 달라 초당 호출률로 견준다.
 * 구간이 너무 짧거나 Prometheus가 값을 주지 못하면(결과가 비거나 NaN) 그 구간의 호출 수는 null(측정 없음)이다.
 */
data class BurstCalls(val baselineSec: Double, val baseline: Double?, val holdSec: Double, val hold: Double?)
