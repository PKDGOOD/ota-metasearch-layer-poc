package io.github.pkdgood.metasearchlayer.core.policy

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** 두 최적 정책이 빈도를 줄 수 있는 대상: 수요와 변경 빈도가 모두 0보다 크다. Δ = 0이면 늘 최신이라 줄 것이 없다. */
private fun PolicyTarget.optimizable() = demand > 0.0 && changeRate > 0.0

/**
 * `binary-optimal`(07 문서 9절, Azar 외 2018). 요청 시점에 값이 맞을 확률의 합 `Σ μρ ÷ (ρ + Δ)`을
 * `Σρ = R` 아래에서 가장 크게 한다. 수요에 비해 너무 자주 바뀌는 대상은 포기한다(ρ = 0).
 * λ는 `μ/Δ`가 큰 순으로 활성 집합을 늘리며 구한다.
 */
internal object BinaryOptimalPolicy : DemandBasedPolicy() {
    override val name = "binary-optimal"

    override fun allocate(targets: List<PolicyTarget>, active: List<Int>, budget: Double): DoubleArray {
        val result = DoubleArray(active.size)
        val ranked = active.indices
            .filter { targets[active[it]].optimizable() }
            .sortedByDescending { targets[active[it]].let { t -> t.demand / t.changeRate } }
        if (ranked.isEmpty()) return result

        var sqrtSum = 0.0
        var deltaSum = 0.0
        var count = 0
        var lambda = Double.NaN
        while (count < ranked.size) {
            val t = targets[active[ranked[count]]]
            sqrtSum += sqrt(t.demand * t.changeRate)
            deltaSum += t.changeRate
            count++
            lambda = square(sqrtSum / (budget + deltaSum))
            val next = ranked.getOrNull(count)?.let { targets[active[it]] }
            if (next == null || next.demand / next.changeRate <= lambda) break
        }
        for (k in 0 until count) {
            val t = targets[active[ranked[k]]]
            result[ranked[k]] = (sqrt(t.demand * t.changeRate / lambda) - t.changeRate).coerceAtLeast(0.0)
        }
        return result
    }

    private fun square(x: Double) = x * x
}

/**
 * `harmonic-optimal`(07 문서 9절, Kolobov 외 2019). 놓친 변경 `k`번에 벌점 `1 + 1/2 + … + 1/k`를 주는
 * 목적함수의 최적이다. μ > 0인 대상은 모두 0보다 큰 빈도를 받는다. λ는 `Σρ(λ) = R`이 되도록 탐색한다.
 */
internal object HarmonicOptimalPolicy : DemandBasedPolicy() {
    override val name = "harmonic-optimal"

    /**
     * 대상 하나의 빈도. `(−Δ + √(Δ² + 4μΔ/λ)) ÷ 2`와 같은 값이지만, μ가 아주 작을 때 비슷한 두 수의 뺄셈이
     * 0이 되지 않게 분자를 유리화한 꼴로 계산한다.
     */
    fun rhoOf(demand: Double, changeRate: Double, lambda: Double): Double {
        val rho = 2 * demand * changeRate / (lambda * (changeRate + sqrt(changeRate * changeRate + 4 * demand * changeRate / lambda)))
        // λ가 0이나 무한대에 닿아 0 x ∞ 같은 계산이 NaN이 되면 이분 탐색이 틀린 쪽으로 가므로 0으로 둔다.
        return if (rho.isNaN()) 0.0 else rho
    }

    override fun allocate(targets: List<PolicyTarget>, active: List<Int>, budget: Double): DoubleArray {
        val result = DoubleArray(active.size)
        val indices = active.indices.filter { targets[active[it]].optimizable() }
        if (indices.isEmpty()) return result

        fun total(lambda: Double) = indices.sumOf { targets[active[it]].let { t -> rhoOf(t.demand, t.changeRate, lambda) } }

        val lambda = findLambda(budget, ::total)
        for (i in indices) {
            val t = targets[active[i]]
            result[i] = rhoOf(t.demand, t.changeRate, lambda)
        }
        return result
    }

    /** `S(λ)`는 λ에 대해 줄어든다. λ = 1에서 구간을 넓힌 뒤 `ln λ`에 대해 이분 탐색한다. */
    private fun findLambda(budget: Double, total: (Double) -> Double): Double {
        val tolerance = TOLERANCE * budget
        if (abs(total(1.0) - budget) <= tolerance) return 1.0

        var lo: Double
        var hi: Double
        if (total(1.0) > budget) {
            lo = 0.0
            hi = 1.0
            while (hi < LN_LIMIT && total(exp(hi)) > budget) {
                lo = hi
                hi = (hi * 2).coerceAtMost(LN_LIMIT)
            }
        } else {
            hi = 0.0
            lo = -1.0
            while (lo > -LN_LIMIT && total(exp(lo)) < budget) {
                hi = lo
                lo = (lo * 2).coerceAtLeast(-LN_LIMIT)
            }
        }
        var mid = (lo + hi) / 2
        repeat(MAX_ITERATIONS) {
            mid = (lo + hi) / 2
            val sum = total(exp(mid))
            if (abs(sum - budget) <= tolerance) return exp(mid)
            if (sum > budget) lo = mid else hi = mid
        }
        return exp(mid)
    }

    private const val TOLERANCE = 1e-9
    private const val MAX_ITERATIONS = 200
    private const val LN_LIMIT = 700.0
}
