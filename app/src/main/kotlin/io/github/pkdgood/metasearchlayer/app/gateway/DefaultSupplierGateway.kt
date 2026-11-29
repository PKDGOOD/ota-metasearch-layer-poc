package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.app.budget.BudgetClient
import io.github.pkdgood.metasearchlayer.app.budget.LimitSignal
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * 04 문서 5절, 5.2절. 예산을 확인하고, 어댑터를 부르고, 결과를 바꿔 지표와 함께 돌려준다.
 * 공급사가 한도 초과나 차단을 알리면 예산에 보고한다(한도 적응은 예산이 한다).
 * 공급사마다 실행기를 하나씩 두고 예산 확인과 어댑터 호출은 그 스레드에서만 한다(격벽).
 * 부른 스레드는 `request.timeout + grace-ms`까지만 기다린다.
 */
class DefaultSupplierGateway(
    private val adapterOf: (SupplierId) -> SupplierAdapter,
    private val budget: BudgetClient,
    private val meters: MeterRegistry,
    supplierIds: List<SupplierId> = emptyList(),
    private val bulkhead: BulkheadProperties = BulkheadProperties(),
) : SupplierGateway, AutoCloseable {
    private class Pool(val executor: ThreadPoolExecutor, val active: AtomicInteger)

    private val pools = ConcurrentHashMap<SupplierId, Pool>()

    init {
        supplierIds.forEach { poolOf(it) }
    }

    override fun fetchRates(
        supplierId: SupplierId,
        request: RateRequest,
        budgetClass: BudgetClass,
    ): GatewayResult<List<Observation>> =
        call(supplierId, "rates", budgetClass, request.timeout) { adapterOf(supplierId).fetchRates(request) }

    override fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck> =
        call(supplierId, "price_check", BudgetClass.CHECKOUT, request.timeout) { adapterOf(supplierId).priceCheck(request) }

    override fun capabilities(supplierId: SupplierId): Capabilities = adapterOf(supplierId).capabilities

    /** 공급사 실행기의 스레드 수. 시험용. */
    internal fun bulkheadThreads(supplierId: SupplierId): Int = poolOf(supplierId).executor.maximumPoolSize

    override fun close() {
        pools.values.forEach { it.executor.shutdownNow() }
    }

    private fun <T> call(
        supplierId: SupplierId,
        op: String,
        budgetClass: BudgetClass,
        timeout: Duration,
        invoke: () -> AdapterResult<T>,
    ): GatewayResult<T> {
        BrowseMarker.current()?.let {
            meters.counter("metasearchlayer_gateway_calls_on_browse_total", "endpoint", it).increment()
        }
        adapterOf(supplierId) // 등록되지 않은 공급사는 실행기에 넣기 전에 NoSuchElementException
        val pool = poolOf(supplierId)
        val startedAt = System.nanoTime()
        val future = try {
            pool.executor.submit(Callable { runInBulkhead(pool, supplierId, budgetClass, invoke) })
        } catch (_: RejectedExecutionException) {
            return finish(supplierId, op, budgetClass, GatewayResult.NoBudget, "rejected", startedAt)
        }
        val result = awaitResult(future, timeout)
        return finish(supplierId, op, budgetClass, result, outcomeOf(result), startedAt)
    }

    /** 실행기 스레드에서 도는 작업. 부른 쪽이 시한을 넘겨 떠나도 끝까지 가고, 한도 보고도 여기서 한다. */
    private fun <T> runInBulkhead(
        pool: Pool,
        supplierId: SupplierId,
        budgetClass: BudgetClass,
        invoke: () -> AdapterResult<T>,
    ): GatewayResult<T> {
        pool.active.incrementAndGet()
        try {
            return if (budget.tryAcquire(supplierId, budgetClass)) convert(supplierId, invoke()) else GatewayResult.NoBudget
        } finally {
            pool.active.decrementAndGet()
        }
    }

    private fun <T> awaitResult(future: Future<GatewayResult<T>>, timeout: Duration): GatewayResult<T> =
        try {
            future.get((timeout + bulkhead.grace).toNanos(), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            GatewayResult.Failed(FailureKind.TIMEOUT, "bulkhead deadline")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            GatewayResult.Failed(FailureKind.OTHER, "interrupted")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    private fun <T> finish(
        supplierId: SupplierId,
        op: String,
        budgetClass: BudgetClass,
        result: GatewayResult<T>,
        outcome: String,
        startedAt: Long,
    ): GatewayResult<T> {
        if (result != GatewayResult.NoBudget) {
            Timer.builder("metasearchlayer_gateway_call_seconds")
                .tags("sid", supplierId.value, "op", op, "class", budgetClass.name)
                .publishPercentileHistogram()
                .register(meters)
                .record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS)
        }
        meters.counter(
            "metasearchlayer_gateway_calls_total",
            "sid", supplierId.value, "op", op, "class", budgetClass.name, "outcome", outcome,
        ).increment()
        return result
    }

    private fun poolOf(supplierId: SupplierId): Pool =
        pools.computeIfAbsent(supplierId) {
            val threads = bulkhead.threadsOf(it)
            val sequence = AtomicInteger()
            val executor = ThreadPoolExecutor(
                threads, threads, 60, TimeUnit.SECONDS, SynchronousQueue(),
                { task -> Thread(task, "gateway-${it.value}-${sequence.incrementAndGet()}").apply { isDaemon = true } },
                ThreadPoolExecutor.AbortPolicy(),
            ).apply { allowCoreThreadTimeOut(true) }
            val active = AtomicInteger()
            Gauge.builder("metasearchlayer_gateway_bulkhead_active") { active.get().toDouble() }
                .tag("sid", it.value)
                .register(meters)
            Pool(executor, active)
        }

    private fun <T> convert(supplierId: SupplierId, result: AdapterResult<T>): GatewayResult<T> =
        when (result) {
            is AdapterResult.Ok -> GatewayResult.Ok(result.value)
            is AdapterResult.Throttled -> {
                log.warn("[gateway] 공급사가 한도 초과를 알림: sid={}", supplierId.value)
                budget.report(supplierId, LimitSignal.Throttled)
                GatewayResult.Throttled(null)
            }
            is AdapterResult.Blocked -> {
                log.warn("[gateway] 공급사가 차단을 알림: sid={} until={}", supplierId.value, result.until)
                budget.report(supplierId, LimitSignal.Blocked(result.until))
                GatewayResult.Throttled(result.until)
            }
            is AdapterResult.Failed -> GatewayResult.Failed(result.kind, result.detail)
        }

    private fun outcomeOf(result: GatewayResult<*>): String =
        when (result) {
            is GatewayResult.Ok -> "ok"
            GatewayResult.NoBudget -> "no_budget"
            is GatewayResult.Throttled -> "throttled"
            is GatewayResult.Failed -> "failed"
        }

    private companion object {
        val log = LoggerFactory.getLogger(DefaultSupplierGateway::class.java)
    }
}
