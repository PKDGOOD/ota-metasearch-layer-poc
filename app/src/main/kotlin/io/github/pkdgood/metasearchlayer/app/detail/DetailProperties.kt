package io.github.pkdgood.metasearchlayer.app.detail

import org.springframework.boot.context.properties.ConfigurationProperties

/** 09 문서 9절의 `metasearchlayer.detail`. 기본값 가운데 일부는 초안 값이다. */
@ConfigurationProperties("metasearchlayer.detail")
data class DetailProperties(
    /** 상세 요청이 재조회를 기다리는 상한 */
    val waitCapMs: Long = 1000,
    /** 바뀌었을 확률 p가 이 값을 넘으면 재조회 대상(초안 값) */
    val recheckThreshold: Double = 0.1,
    /** 공급사 호출 하나의 제한 시간. 상한보다 길다. 상한이 지나도 호출은 끝까지 가고 결과는 발행된다 */
    val fetchTimeoutMs: Long = 5000,
    /** 발행한 관측이 저장소에 반영됐는지 확인하는 간격 */
    val reflectPollMs: Long = 50,
    /** 재조회 실행기의 스레드 수 */
    val refetchThreads: Int = 32,
    /** 재조회 호출 하나에 끼워 싣는 숙소 수의 상한. 실제로는 `min(묶음 크기 - 1, 이 값)`(초안 값) */
    val piggybackMax: Int = 49,
    /** 한 클라이언트가 분당 일으킬 수 있는 새 재조회 요청 수(초안 값) */
    val clientRefetchPerMinute: Int = 20,
    /** `flight:` 키의 RUNNING TTL. 소유자가 이 값의 3분의 1마다 연장한다(09 문서 4절) */
    val flightLeaseMs: Long = 2000,
    /** 재조회를 기다린 뒤 두 번째 읽기와 응답에 남겨 두는 시간. 요청 하나의 마감 `D' = D + tail-ms`(09 문서 3절) */
    val tailMs: Long = 50,
) {
    init {
        require(recheckThreshold in 0.0..1.0) { "recheck-threshold는 0 이상 1 이하여야 한다: $recheckThreshold" }
        require(fetchTimeoutMs > 0) { "fetch-timeout-ms는 0보다 커야 한다: $fetchTimeoutMs" }
        require(reflectPollMs > 0) { "reflect-poll-ms는 0보다 커야 한다: $reflectPollMs" }
        require(refetchThreads >= 1) { "refetch-threads는 1 이상이어야 한다: $refetchThreads" }
        require(piggybackMax >= 0) { "piggyback-max는 0 이상이어야 한다: $piggybackMax" }
        require(clientRefetchPerMinute >= 0) { "client-refetch-per-minute는 0 이상이어야 한다: $clientRefetchPerMinute" }
        require(flightLeaseMs >= 3) { "flight-lease-ms는 3 이상이어야 한다: $flightLeaseMs" }
        require(tailMs >= 0) { "tail-ms는 0 이상이어야 한다: $tailMs" }
        require(waitCapMs > 0) { "wait-cap-ms는 0보다 커야 한다: $waitCapMs" }
    }
}
