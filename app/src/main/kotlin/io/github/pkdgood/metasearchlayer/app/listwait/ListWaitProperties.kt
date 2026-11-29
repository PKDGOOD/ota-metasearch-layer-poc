package io.github.pkdgood.metasearchlayer.app.listwait

import org.springframework.boot.context.properties.ConfigurationProperties

/** 설정 접두사 `metasearchlayer.listwait`(06 문서 1.2). 기본값은 초안 값이다. */
@ConfigurationProperties("metasearchlayer.listwait")
data class ListWaitProperties(
    val enabled: Boolean = true,
    /** 리스트 요청이 기다리는 상한. 첫 스캔이 끝난 때부터 잰다. 반영 확인의 상한이기도 하다. */
    val waitCapMs: Long = 1000,
    val fetchTimeoutMs: Long = 5000,
    val reflectPollMs: Long = 50,
    val threads: Int = 8,
    /** 채우기를 마친 조합을 다시 채우지 않는 시간(`DONE`의 TTL) */
    val refillAfterMs: Long = 600_000,
    /** 채우기가 실패한 조합을 다시 채우지 않는 시간(`FAILED`의 TTL) */
    val retryAfterMs: Long = 5000,
    /** `RUNNING` 키의 TTL. 소유자가 이 값의 3분의 1마다 연장한다. */
    val leaseMs: Long = 2000,
) {
    init {
        require(waitCapMs >= 0) { "metasearchlayer.listwait.wait-cap-ms는 0 이상이어야 한다: $waitCapMs" }
        require(reflectPollMs >= 1) { "metasearchlayer.listwait.reflect-poll-ms는 1 이상이어야 한다: $reflectPollMs" }
        require(threads >= 1) { "metasearchlayer.listwait.threads는 1 이상이어야 한다: $threads" }
        require(leaseMs >= 3) { "metasearchlayer.listwait.lease-ms는 3 이상이어야 한다: $leaseMs" }
    }
}
