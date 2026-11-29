package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tag
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 04 문서 4절의 임대 클라이언트.
 * CHECKOUT, DETAIL, LIST_WAIT은 부를 때마다 Redis에서 1개를 받고, BACKGROUND는 1초 분량을 임대로 받아 로컬에서 나눠 쓴다.
 * 임대 만료는 단조 시계로 재고, windowAligned 한도에서는 다음 구간 경계에서 더 이르게 끝난다. Redis에 닿지 않으면 false를 돌려준다.
 */
class LeasingBudgetClient(
    private val acquirer: BudgetAcquirer,
    private val reporter: BudgetReporter,
    private val paramsOf: (SupplierId) -> BudgetParams,
    private val leaseTtlMs: Long,
    private val meters: MeterRegistry,
    private val nanoTime: () -> Long = System::nanoTime,
) : BudgetClient {
    private class Lease {
        var remaining = 0
        var receivedAtNanos = 0L
        var ttlNanos = 0L
        var epoch = 0L
    }

    /**
     * 공급사별 보고 세대. report가 시작과 끝에 올리고 진행 수를 센다.
     * 보고와 겹친 채우기나 보고 전에 받은 임대는 쓰지 않고 버린다(잠금을 Redis 호출 동안 잡지 않는다).
     */
    private class ReportGuard {
        val epoch = AtomicLong()
        val inFlight = AtomicInteger()
    }

    private val guards = ConcurrentHashMap<SupplierId, ReportGuard>()

    private val leases = ConcurrentHashMap<SupplierId, Lease>()
    private val effectivePermitsGauges = ConcurrentHashMap<SupplierId, AtomicLong>()
    private val blockedUntilGauges = ConcurrentHashMap<SupplierId, AtomicLong>()

    override fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean =
        when (budgetClass) {
            BudgetClass.CHECKOUT, BudgetClass.DETAIL, BudgetClass.LIST_WAIT ->
                acquireFromRedis(supplierId, budgetClass, 1, paramsOf(supplierId)).granted > 0
            BudgetClass.BACKGROUND -> tryTakeFromLease(supplierId)
        }

    /** 04 문서 4절. 임대를 먼저 버리고(Redis가 실패해도 버린다), 예산에 기록한다. */
    override fun report(supplierId: SupplierId, signal: LimitSignal) {
        val guard = guards.computeIfAbsent(supplierId) { ReportGuard() }
        guard.inFlight.incrementAndGet()
        guard.epoch.incrementAndGet()
        try {
            recordSignal(supplierId, signal)
        } finally {
            guard.epoch.incrementAndGet()
            guard.inFlight.decrementAndGet()
        }
    }

    private fun recordSignal(supplierId: SupplierId, signal: LimitSignal) {
        val signalName = if (signal is LimitSignal.Blocked) "blocked" else "throttled"
        meters.counter("metasearchlayer_budget_limit_signals_total", "sid", supplierId.value, "signal", signalName).increment()
        try {
            val params = paramsOf(supplierId)
            val untilMs = (signal as? LimitSignal.Blocked)?.until?.toEpochMilli() ?: 0L
            val result = reporter.report(supplierId, signal, untilMs, params)
            // 하향 전 값은 이 인스턴스가 마지막으로 본 값이다. 회복이 그 사이에 올렸다면 실제와 조금 다를 수 있다.
            val from = effectivePermitsGauges[supplierId]?.get()?.toInt() ?: params.permits
            val blockedChanged = blockedUntilGauges[supplierId]?.get() != result.blockedUntilMs
            recordLimitState(supplierId, result.effectivePermits, result.blockedUntilMs)
            logReport(supplierId, signal, params, result, from, blockedChanged)
        } catch (e: Exception) {
            log.warn("[budget] 한도 신호 기록 실패: sid={} signal={} error={}", supplierId.value, signalName, e.toString())
        }
    }

    private fun logReport(supplierId: SupplierId, signal: LimitSignal, params: BudgetParams, result: ReportResult, from: Int, blockedChanged: Boolean) {
        if (signal is LimitSignal.Blocked && blockedChanged) {
            log.warn("[budget] 차단: sid={} until={}", supplierId.value, result.blockedUntilMs)
        }
        if (!result.lowered) return
        log.warn(
            "[budget] 실효 한도 하향: sid={} from={} to={}",
            supplierId.value, from, result.effectivePermits,
        )
        if (result.effectivePermits <= params.minPermits()) {
            log.warn("[budget] 실효 한도 바닥: sid={} permits={}", supplierId.value, result.effectivePermits)
        }
    }

    private fun recordLimitState(supplierId: SupplierId, effectivePermits: Int, blockedUntilMs: Long) {
        gauge("metasearchlayer_budget_effective_permits", effectivePermitsGauges, supplierId).set(effectivePermits.toLong())
        gauge("metasearchlayer_budget_blocked_until_ms", blockedUntilGauges, supplierId).set(blockedUntilMs)
    }

    private fun gauge(name: String, holders: ConcurrentHashMap<SupplierId, AtomicLong>, supplierId: SupplierId): AtomicLong =
        holders.computeIfAbsent(supplierId) { meters.gauge(name, listOf(Tag.of("sid", it.value)), AtomicLong()) }

    private fun tryTakeFromLease(supplierId: SupplierId): Boolean {
        val params = paramsOf(supplierId)
        val lease = leases.computeIfAbsent(supplierId) { Lease() }
        val guard = guards.computeIfAbsent(supplierId) { ReportGuard() }
        synchronized(lease) {
            val startEpoch = guard.epoch.get()
            val expired = (nanoTime() - lease.receivedAtNanos) >= lease.ttlNanos
            if (expired || lease.epoch != startEpoch || guard.inFlight.get() > 0) lease.remaining = 0
            if (lease.remaining == 0) {
                val want = max(1, ceil(params.ratePerSec()).toInt())
                // 만료는 요청을 보내기 직전부터 잰다. 응답이 늦어도 Redis 시각 기준의 경계를 넘기지 않는다.
                val requestedAtNanos = nanoTime()
                val acquired = acquireFromRedis(supplierId, BudgetClass.BACKGROUND, want, params)
                lease.remaining = acquired.granted
                lease.receivedAtNanos = requestedAtNanos
                lease.ttlNanos = leaseTtlNanos(params, acquired.nowMs)
                lease.epoch = startEpoch
                if (guard.inFlight.get() > 0 || guard.epoch.get() != startEpoch) lease.remaining = 0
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
        if (acquired.effectivePermits > 0) recordLimitState(supplierId, acquired.effectivePermits, acquired.blockedUntilMs)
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
