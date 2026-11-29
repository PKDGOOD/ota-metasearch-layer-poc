package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.data.redis.core.StringRedisTemplate

/** `budget_report.lua`를 실행한다. */
class RedisBudgetReporter(private val redis: StringRedisTemplate) : BudgetReporter {
    private val script = BudgetScripts.load("budget_report.lua")

    override fun report(supplierId: SupplierId, signal: LimitSignal, untilMs: Long, params: BudgetParams): ReportResult {
        val result = redis.execute(
            script,
            listOf(RedisBudgetAcquirer.budgetKey(supplierId)),
            when (signal) {
                LimitSignal.Throttled -> "THROTTLED"
                is LimitSignal.Blocked -> "BLOCKED"
            },
            untilMs.toString(),
            params.permits.toString(),
            params.perMs.toString(),
            if (params.windowAligned) "1" else "0",
            params.adapt.minRatio.toString(),
            params.adapt.recoverStepRatio.toString(),
            params.adapt.recoverIntervalMs.toString(),
            (params.adapt.cooldownMs ?: DEFAULT_COOLDOWN_MS).toString(),
            params.adapt.defaultBlockMs.toString(),
        )
        return ReportResult(
            effectivePermits = (result!![0] as Number).toInt(),
            blockedUntilMs = (result[1] as Number).toLong(),
            nowMs = (result[2] as Number).toLong(),
            lowered = (result[3] as Number).toInt() == 1,
        )
    }

    private companion object {
        const val DEFAULT_COOLDOWN_MS = 2000L
    }
}
