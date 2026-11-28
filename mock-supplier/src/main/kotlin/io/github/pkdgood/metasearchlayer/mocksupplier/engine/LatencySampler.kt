package io.github.pkdgood.metasearchlayer.mocksupplier.engine

import java.util.random.RandomGenerator
import kotlin.math.exp
import kotlin.math.ln

/**
 * 응답 지연을 로그 정규 분포로 뽑는다. 중앙값이 [p50Ms], 99번째 백분위가 [p99Ms]가 되게 맞춘다.
 * 표준 정규 분포의 99번째 백분위 z는 2.3263이다.
 */
class LatencySampler(p50Ms: Long, p99Ms: Long) {
    private val mu = ln(p50Ms.coerceAtLeast(1).toDouble())
    private val sigma = if (p99Ms > p50Ms) (ln(p99Ms.toDouble()) - mu) / Z_99 else 0.0

    fun sampleMs(random: RandomGenerator, multiplier: Double = 1.0): Long =
        Math.round(exp(mu + sigma * random.nextGaussian()) * multiplier)

    private companion object {
        const val Z_99 = 2.3263478740408408
    }
}
