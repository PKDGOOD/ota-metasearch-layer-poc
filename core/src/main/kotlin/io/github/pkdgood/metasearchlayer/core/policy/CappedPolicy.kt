package io.github.pkdgood.metasearchlayer.core.policy

/**
 * 정책 다섯의 공통 뼈대(07 문서 9절 "상한"). 상한 없이 푼 결과가 `maxRate`를 넘는 대상을
 * `maxRate`에 고정하고 남은 대상과 남은 예산으로 다시 푸는 일을 되풀이한다.
 */
internal abstract class CappedPolicy : SyncPolicy {
    /** 이 정책이 빈도를 줄 수 있는 대상인가. 상한 처리 중 남은 대상 가운데 하나도 없으면 멈춘다. */
    protected abstract fun eligible(target: PolicyTarget): Boolean

    /**
     * 상한 없이 푼다. [active] 대상에 [budget]을 나눠 [active]와 같은 순서의 배열로 돌려준다.
     * 줄 수 없는 대상은 0이다.
     */
    protected abstract fun allocate(targets: List<PolicyTarget>, active: List<Int>, budget: Double): DoubleArray

    override fun rates(targets: List<PolicyTarget>, observationsPerSec: Double, maxRate: Double): DoubleArray {
        val result = DoubleArray(targets.size)
        if (targets.isEmpty() || observationsPerSec <= 0.0 || maxRate <= 0.0) return result

        var active = targets.indices.toList()
        var budget = observationsPerSec
        while (budget > 0.0 && active.any { eligible(targets[it]) }) {
            val solved = allocate(targets, active, budget)
            val over = active.indices.filter { solved[it] > maxRate * (1 + OVER_TOLERANCE) }
            if (over.isEmpty()) {
                active.forEachIndexed { k, i -> result[i] = solved[k].coerceIn(0.0, maxRate) }
                break
            }
            over.forEach { result[active[it]] = maxRate }
            budget -= over.size * maxRate
            val fixed = over.map { active[it] }.toSet()
            active = active.filter { it !in fixed }
        }
        return result
    }

    private companion object {
        const val OVER_TOLERANCE = 1e-12
    }
}

/** μ > 0인 대상에만 빈도를 주는 정책의 뼈대. 모든 μ가 0이면 `uniform`으로 계산한다(07 문서 9절). */
internal abstract class DemandBasedPolicy : CappedPolicy() {
    override fun eligible(target: PolicyTarget) = target.demand > 0.0

    override fun rates(targets: List<PolicyTarget>, observationsPerSec: Double, maxRate: Double): DoubleArray =
        if (targets.all { it.demand <= 0.0 }) UniformPolicy.rates(targets, observationsPerSec, maxRate)
        else super.rates(targets, observationsPerSec, maxRate)
}
