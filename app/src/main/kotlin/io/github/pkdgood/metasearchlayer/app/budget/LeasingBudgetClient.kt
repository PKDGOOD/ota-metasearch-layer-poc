package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 04 문서 4절의 임대 클라이언트.
 * CHECKOUT은 부를 때마다 Redis에서 1개를 받고, BACKGROUND는 1초 분량을 임대로 받아 로컬에서 나눠 쓴다.
 * 임대 만료는 단조 시계로 재고, windowAligned 한도에서는 다음 구간 경계에서 더 이르게 끝난다. Redis에 닿지 않으면 false를 돌려준다.
 */
class LeasingBudgetClient(
    private val acquirer: BudgetAcquirer,
    private val paramsOf: (SupplierId) -> BudgetParams,
    private val leaseTtlMs: Long,
    private val meters: MeterRegistry,
    private val nanoTime: () -> Long = System::nanoTime,
) : BudgetClient {
    private class Lease {
        var remaining = 0
        var receivedAtNanos = 0L
        var ttlNanos = 0L
    }

    private val leases = ConcurrentHashMap<SupplierId, Lease>()

    override fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean =
        when (budgetClass) {
            BudgetClass.CHECKOUT -> acquireFromRedis(supplierId, budgetClass, 1, paramsOf(supplierId)).granted > 0
            BudgetClass.BACKGROUND -> tryTakeFromLease(supplierId)
            else -> throw IllegalArgumentException("1단계에서 지원하지 않는 예산 등급: $budgetClass")
        }

    private fun tryTakeFromLease(supplierId: SupplierId): Boolean {
        val params = paramsOf(supplierId)
        val lease = leases.computeIfAbsent(supplierId) { Lease() }
        synchronized(lease) {
            val expired = (nanoTime() - lease.receivedAtNanos) >= lease.ttlNanos
            if (expired) lease.remaining = 0
            if (lease.remaining == 0) {
                val want = max(1, ceil(params.ratePerSec).toInt())
                // 만료는 요청을 보내기 직전부터 잰다. 응답이 늦어도 Redis 시각 기준의 경계를 넘기지 않는다.
                val requestedAtNanos = nanoTime()
                val acquired = acquireFromRedis(supplierId, BudgetClass.BACKGROUND, want, params)
                lease.remaining = acquired.granted
                lease.receivedAtNanos = requestedAtNanos
                lease.ttlNanos = leaseTtlNanos(params, acquired.nowMs)
                if (nanoTime() - requestedAtNanos >= lease.ttlNanos) lease.remaining = 0
            }
            if (lease.remaining == 0) return false
            lease.remaining--
            return true
        }
    }

    /** windowAligned면 Redis 시각 기준 다음 구간 경계까지 남은 시간으로 더 이르게 자른다. */
    private fun leaseTtlNanos(params: BudgetParams, redisNowMs: Long): Long {
        val windowMs = params.alignedWindowMs ?: return leaseTtlMs * 1_000_000
        val untilBoundaryMs = windowMs - redisNowMs.mod(windowMs)
        return min(leaseTtlMs, untilBoundaryMs) * 1_000_000
    }

    /** Redis 실패는 0으로 돌려준다. 예외를 밖으로 던지지 않는다. */
    private fun acquireFromRedis(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Acquired {
        val acquired = try {
            acquirer.acquireAt(supplierId, budgetClass, want, params)
        } catch (e: Exception) {
            log.warn("[budget] 예산 확인 실패: sid={} class={} error={}", supplierId.value, budgetClass, e.toString())
            return Acquired(0, 0)
        }
        if (acquired.granted > 0) {
            meters.counter("metasearchlayer_budget_granted_total", "sid", supplierId.value, "class", budgetClass.name)
                .increment(acquired.granted.toDouble())
        }
        return acquired
    }

    private companion object {
        val log = LoggerFactory.getLogger(LeasingBudgetClient::class.java)
    }
}
