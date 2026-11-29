package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** `budget_report.lua`가 돌려준 값(04 문서 3.2절). [lowered]는 이번 보고로 실효 한도를 낮췄는지다. */
data class ReportResult(val effectivePermits: Int, val blockedUntilMs: Long, val nowMs: Long, val lowered: Boolean)

/** 한도 신호를 예산에 기록하는 한 번의 호출. 실제 구현은 Redis의 Lua 스크립트이고, 임대 클라이언트 테스트에서는 가짜로 바꾼다. */
fun interface BudgetReporter {
    /** [untilMs]는 BLOCKED의 차단이 풀리는 시각(epoch 밀리초). 모르면 0 */
    fun report(supplierId: SupplierId, signal: LimitSignal, untilMs: Long, params: BudgetParams): ReportResult
}
