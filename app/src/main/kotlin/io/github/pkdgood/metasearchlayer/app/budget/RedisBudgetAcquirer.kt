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

    override fun acquireAt(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Acquired {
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

    companion object {
        fun budgetKey(supplierId: SupplierId): String = "budget:{${supplierId.value}}"
    }
}
