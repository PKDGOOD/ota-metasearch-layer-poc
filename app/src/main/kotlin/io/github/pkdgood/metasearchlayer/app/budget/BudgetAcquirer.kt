package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 받은 양과 스크립트가 읽은 Redis 시각(epoch 밀리초). */
data class Acquired(val granted: Int, val nowMs: Long)

/** 예산 토큰을 받는 한 번의 호출. 실제 구현은 Redis의 Lua 스크립트이고, 임대 클라이언트 테스트에서는 가짜로 바꾼다. */
fun interface BudgetAcquirer {
    /** 받은 토큰 수(0 이상)와 Redis 시각 */
    fun acquireAt(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Acquired

    /** 받은 토큰 수. 0 이상 */
    fun acquire(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Int =
        acquireAt(supplierId, budgetClass, want, params).granted
}
