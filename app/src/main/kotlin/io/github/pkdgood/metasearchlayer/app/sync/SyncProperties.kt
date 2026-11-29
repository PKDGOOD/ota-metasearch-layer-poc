package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.policy.SyncPolicies
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 07 문서 5절. `demand`, `rate` 하위 설정은 각자의 패키지(`app.sync.demand`, `app.sync.rate`)가 읽는다.
 * `budget-share`는 2단계에서 쓰지 않는다. 예산을 등급별로 나누는 것은 04 문서의 일이다.
 */
@ConfigurationProperties("metasearchlayer.sync")
data class SyncProperties(
    val enabled: Boolean = true,
    /** uniform, change-proportional, demand-only, binary-optimal, harmonic-optimal. 이 밖의 값이면 기동이 실패한다. */
    val policy: String = "uniform",
    val packing: Boolean = true,
    /** 0이면 공급사마다 자동(07 문서 11절). 1 이상이면 그 수로 고정 */
    val workers: Int = 0,
    val workersMax: Int = 64,
    val initialLatencyMs: Long = 1000,
    val seenTtlMs: Long = 604_800_000,
    val scheduleIntervalMs: Long = 5000,
    val minPeriodMs: Long = 10000,
    val retryDelayMs: Long = 5000,
) {
    init {
        SyncPolicies.byName(policy)
        require(workers >= 0) { "workers는 0 이상이어야 한다: $workers" }
        require(workersMax >= 1) { "workers-max는 1 이상이어야 한다: $workersMax" }
        require(initialLatencyMs > 0) { "initial-latency-ms는 0보다 커야 한다: $initialLatencyMs" }
        require(seenTtlMs > 0) { "seen-ttl-ms는 0보다 커야 한다: $seenTtlMs" }
        require(minPeriodMs > 0) { "min-period-ms는 0보다 커야 한다: $minPeriodMs" }
    }

    /** 정책이 받는 갱신 빈도의 상한(초당). min-period-ms의 역수다. */
    val maxRatePerSec: Double get() = 1000.0 / minPeriodMs
}
