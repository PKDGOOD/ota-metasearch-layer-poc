package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript

/** `budget_acquire.lua`를 실행한다. 시각은 스크립트가 Redis `TIME`으로 읽는다. */
class RedisBudgetAcquirer(private val redis: StringRedisTemplate) : BudgetAcquirer {
    private val script = DefaultRedisScript<List<*>>().apply {
        setLocation(ClassPathResource("lua/budget_acquire.lua"))
        resultType = List::class.java
    }

    override fun acquire(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Int =
        acquireAt(supplierId, budgetClass, want, params).granted

    /** 받은 양과 스크립트가 읽은 Redis 시각(epoch 밀리초). 시각이 필요한 테스트와 지표용. */
    fun acquireAt(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Acquired {
        require(want >= 1) { "want는 1 이상이어야 한다: $want" }
        val result = redis.execute(
            script,
            listOf(budgetKey(supplierId)),
            budgetClass.name,
            want.toString(),
            params.ratePerSec.toString(),
            params.burst.toString(),
            params.checkoutFloor.toString(),
        )
        return Acquired((result!![0] as Number).toInt(), (result[1] as Number).toLong())
    }

    data class Acquired(val granted: Int, val nowMs: Long)

    companion object {
        fun budgetKey(supplierId: SupplierId): String = "budget:{${supplierId.value}}"
    }
}
