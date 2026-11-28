package io.github.pkdgood.metasearchlayer.app.sync

import org.springframework.boot.context.properties.ConfigurationProperties

/** 07 문서 5절. 1단계는 uniform 정책만 있다. */
@ConfigurationProperties("metasearchlayer.sync")
data class SyncProperties(
    val enabled: Boolean = true,
    val policy: String = "uniform",
    val packing: Boolean = true,
    val workers: Int = 4,
    val scheduleIntervalMs: Long = 5000,
    val budgetShare: Double = 0.9,
    val minPeriodMs: Long = 10000,
    val retryDelayMs: Long = 5000,
) {
    init {
        require(policy == "uniform") { "1단계는 uniform 정책만 지원한다: $policy" }
        require(workers >= 1) { "workers는 1 이상이어야 한다: $workers" }
        require(budgetShare > 0.0 && budgetShare <= 1.0) { "budget-share는 0 초과 1 이하여야 한다: $budgetShare" }
    }
}
