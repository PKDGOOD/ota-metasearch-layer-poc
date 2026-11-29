package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.data.redis.core.StringRedisTemplate

/** `budget_acquire.lua`를 실행한다. 시각은 스크립트가 Redis `TIME`으로 읽는다. */
class RedisBudgetAcquirer(private val redis: StringRedisTemplate) : BudgetAcquirer {
    private val script = BudgetScripts.load("budget_acquire.lua")

    override fun acquireAt(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Acquired {
        require(want >= 1) { "want는 1 이상이어야 한다: $want" }
        val result = redis.execute(
            script,
            listOf(budgetKey(supplierId)),
            budgetClass.name,
            want.toString(),
            params.permits.toString(),
            params.perMs.toString(),
            if (params.windowAligned) "1" else "0",
            params.checkoutFloor.toString(),
            params.detailShare.toString(),
            params.listWaitShare.toString(),
            params.adapt.minRatio.toString(),
            params.adapt.recoverStepRatio.toString(),
            params.adapt.recoverIntervalMs.toString(),
            params.rateTypes.toString(),
        )
        return Acquired(
            granted = (result!![0] as Number).toInt(),
            nowMs = (result[1] as Number).toLong(),
            effectivePermits = (result[2] as Number).toInt(),
            blockedUntilMs = (result[3] as Number).toLong(),
        )
    }

    companion object {
        fun budgetKey(supplierId: SupplierId): String = "budget:{${supplierId.value}}"
    }
}
