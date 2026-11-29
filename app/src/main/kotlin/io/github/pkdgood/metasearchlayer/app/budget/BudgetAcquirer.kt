package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 받은 양, 스크립트가 읽은 Redis 시각(epoch 밀리초), 그때의 실효 한도와 차단이 풀리는 시각(없으면 0). */
data class Acquired(val granted: Int, val nowMs: Long, val effectivePermits: Int = 0, val blockedUntilMs: Long = 0)

/** 예산 토큰을 받는 한 번의 호출. 실제 구현은 Redis의 Lua 스크립트이고, 임대 클라이언트 테스트에서는 가짜로 바꾼다. */
fun interface BudgetAcquirer {
    /** 받은 토큰 수(0 이상)와 Redis 시각 */
    fun acquireAt(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Acquired

    /** 받은 토큰 수. 0 이상 */
    fun acquire(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Int =
        acquireAt(supplierId, budgetClass, want, params).granted
}
