package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.app.budget.BudgetClient
import io.github.pkdgood.metasearchlayer.app.budget.LimitSignal
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** 04 문서 5.2절, 10 문서 3.5절의 격벽(BH1 ~ BH6, BH8, BH9). BH7은 [BulkheadHttpTest]. */
class BulkheadTest {
    private val s1 = SupplierId("S1")
    private val s2 = SupplierId("S2")
    private val meters = SimpleMeterRegistry()
    private val release = CountDownLatch(1)
    private val callers = Executors.newCachedThreadPool()
    private lateinit var gateway: DefaultSupplierGateway

    private val capabilities = Capabilities(
        batchSize = 5,
        rateTypes = listOf(RateType("RO")),
        limit = LimitSpec.Rate(60, Duration.ofSeconds(60), windowAligned = false),
        priceCheck = PriceCheckSupport.ViaRates,
        providesVersion = true,
    )

    private class FakeAdapter(
        override val supplierId: SupplierId,
        override val capabilities: Capabilities,
        val onRates: () -> AdapterResult<List<Observation>>,
    ) : SupplierAdapter {
        val calls = AtomicInteger()
        val threadName = AtomicReference<String>()

        override fun fetchRates(request: RateRequest): AdapterResult<List<Observation>> {
            calls.incrementAndGet()
            threadName.set(Thread.currentThread().name)
            return onRates()
        }

        override fun priceCheck(request: PriceCheckRequest): AdapterResult<PriceCheck> =
            AdapterResult.Failed(FailureKind.OTHER, "unused")
    }

    private class CountingBudget(var allow: Boolean = true) : BudgetClient {
        val acquired = AtomicInteger()

        override fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean {
            acquired.incrementAndGet()
            return allow
        }

        override fun report(supplierId: SupplierId, signal: LimitSignal) = Unit
    }

    private fun blocking(sid: SupplierId) = FakeAdapter(sid, capabilities) {
        release.await()
        AdapterResult.Ok(emptyList())
    }

    private fun sleeping(sid: SupplierId, ms: Long) = FakeAdapter(sid, capabilities) {
        Thread.sleep(ms)
        AdapterResult.Ok(emptyList())
    }

    private fun newGateway(
        adapters: List<FakeAdapter>,
        budget: BudgetClient = CountingBudget(),
        props: BulkheadProperties = BulkheadProperties(threads = 4),
    ): DefaultSupplierGateway =
        DefaultSupplierGateway({ sid -> adapters.first { it.supplierId == sid } }, budget, meters, adapters.map { it.supplierId }, props)
            .also { gateway = it }

    private fun request(timeout: Duration = Duration.ofSeconds(5)) = RateRequest(
        stay = StayQuery(LocalDate.of(2027, 1, 10), 2, Occupancy(2, 0)),
        propertyIds = listOf(PropertyId("P1")),
        rateType = RateType("RO"),
        source = ObservationSource.SYNC,
        timeout = timeout,
    )

    private fun call(sid: SupplierId, timeout: Duration = Duration.ofSeconds(5), budgetClass: BudgetClass = BudgetClass.BACKGROUND) =
        gateway.fetchRates(sid, request(timeout), budgetClass)

    private fun active(sid: SupplierId): Double = meters.get("metasearchlayer_gateway_bulkhead_active").tag("sid", sid.value).gauge().value()

    private fun count(vararg tags: String): Double = meters.counter("metasearchlayer_gateway_calls_total", *tags).count()

    /** 차단된 호출 [n]개를 동시에 걸고 실행기가 [threads]개를 쓰며 차 있을 때까지 기다린다. 넘치는 호출은 바로 거절된다. */
    private fun saturate(sid: SupplierId, n: Int, threads: Int = n): List<Future<GatewayResult<List<Observation>>>> {
        val futures = (1..n).map { callers.submit<GatewayResult<List<Observation>>> { call(sid, Duration.ofSeconds(60)) } }
        await().atMost(Duration.ofSeconds(5)).until { active(sid) == threads.toDouble() }
        return futures
    }

    @AfterEach
    fun tearDown() {
        release.countDown()
        callers.shutdownNow()
        if (::gateway.isInitialized) gateway.close()
    }

    @Test
    fun `BH1 S1 실행기가 가득 차도 S2 호출은 모두 Ok이고 지연이 늘지 않으며 거절이 없다`() {
        val a1 = blocking(s1)
        val a2 = sleeping(s2, 50)
        newGateway(listOf(a1, a2))
        saturate(s1, 8, threads = 4) // 넷은 실행기에, 넷은 거절

        val elapsed = (1..20).map {
            val startedAt = System.nanoTime()
            val result = call(s2)
            assertThat(result).isInstanceOf(GatewayResult.Ok::class.java)
            Duration.ofNanos(System.nanoTime() - startedAt)
        }

        assertThat(elapsed).allMatch { it < Duration.ofMillis(250) }
        assertThat(count("sid", "S2", "op", "rates", "class", "BACKGROUND", "outcome", "ok")).isEqualTo(20.0)
        assertThat(meters.find("metasearchlayer_gateway_calls_total").tag("sid", "S2").tag("outcome", "rejected").counter()).isNull()
    }

    @Test
    fun `BH2 실행기가 차면 같은 공급사의 다음 호출은 50ms 안에 NoBudget이고 예산과 어댑터를 부르지 않는다`() {
        val adapter = blocking(s1)
        val budget = CountingBudget()
        newGateway(listOf(adapter), budget)
        saturate(s1, 4)
        val acquiredBefore = budget.acquired.get()
        val adapterCallsBefore = adapter.calls.get()

        val startedAt = System.nanoTime()
        val result = call(s1)
        val elapsed = Duration.ofNanos(System.nanoTime() - startedAt)

        assertThat(result).isEqualTo(GatewayResult.NoBudget)
        assertThat(elapsed).isLessThan(Duration.ofMillis(50))
        assertThat(budget.acquired.get()).isEqualTo(acquiredBefore)
        assertThat(adapter.calls.get()).isEqualTo(adapterCallsBefore)
        assertThat(count("sid", "S1", "op", "rates", "class", "BACKGROUND", "outcome", "rejected")).isEqualTo(1.0)
    }

    @Test
    fun `BH3 어댑터가 timeout 더하기 grace보다 오래 걸리면 그 안에 Failed TIMEOUT을 돌려주고 끝날 때까지 active가 1이다`() {
        val adapter = blocking(s1)
        newGateway(listOf(adapter), props = BulkheadProperties(threads = 4, graceMs = 100))

        val startedAt = System.nanoTime()
        val result = call(s1, timeout = Duration.ofMillis(200))
        val elapsed = Duration.ofNanos(System.nanoTime() - startedAt)

        assertThat(result).isEqualTo(GatewayResult.Failed(FailureKind.TIMEOUT, "bulkhead deadline"))
        assertThat(elapsed).isBetween(Duration.ofMillis(300), Duration.ofMillis(400))
        assertThat(active(s1)).isEqualTo(1.0)
        assertThat(count("sid", "S1", "op", "rates", "class", "BACKGROUND", "outcome", "failed")).isEqualTo(1.0)

        release.countDown()
        await().atMost(Duration.ofSeconds(5)).until { active(s1) == 0.0 }
    }

    @Test
    fun `BH3 시한을 넘긴 작업의 결과는 작업 안에서 처리되고 예산 보고도 빠지지 않는다`() {
        val reports = AtomicInteger()
        val budget = object : BudgetClient {
            override fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass) = true

            override fun report(supplierId: SupplierId, signal: LimitSignal) {
                reports.incrementAndGet()
            }
        }
        val adapter = FakeAdapter(s1, capabilities) {
            release.await()
            AdapterResult.Throttled(null)
        }
        newGateway(listOf(adapter), budget, BulkheadProperties(threads = 4, graceMs = 50))

        val result = call(s1, timeout = Duration.ofMillis(100))
        assertThat(result).isInstanceOf(GatewayResult.Failed::class.java)
        assertThat(reports.get()).isZero()

        release.countDown()
        await().atMost(Duration.ofSeconds(5)).until { reports.get() == 1 }
    }

    @Test
    fun `BH4 실행기 안에서 tryAcquire가 false면 NoBudget이고 자리가 곧바로 비어 다음 호출이 들어간다`() {
        val adapter = sleeping(s1, 0)
        val budget = CountingBudget(allow = false)
        newGateway(listOf(adapter), budget)

        val denied = call(s1)
        budget.allow = true
        val granted = call(s1)

        assertThat(denied).isEqualTo(GatewayResult.NoBudget)
        assertThat(granted).isInstanceOf(GatewayResult.Ok::class.java)
        assertThat(count("sid", "S1", "op", "rates", "class", "BACKGROUND", "outcome", "no_budget")).isEqualTo(1.0)
        assertThat(meters.find("metasearchlayer_gateway_calls_total").tag("outcome", "rejected").counter()).isNull()
        assertThat(active(s1)).isEqualTo(0.0)
    }

    @Test
    fun `BH5 탐색 표시는 부른 스레드에서 읽는다`() {
        newGateway(listOf(sleeping(s1, 0)))

        val result = BrowseMarker.during("list") { call(s1) }

        assertThat(result).isInstanceOf(GatewayResult.Ok::class.java)
        assertThat(meters.counter("metasearchlayer_gateway_calls_on_browse_total", "endpoint", "list").count()).isEqualTo(1.0)
    }

    @Test
    fun `BH6 공급사별 스레드 수 덮어쓰기는 그 공급사에만 적용된다`() {
        val props = bind("threads" to "8", "threads-by-supplier.S2" to "2")
        newGateway(listOf(sleeping(s1, 0), sleeping(s2, 0)), props = props)

        assertThat(gateway.bulkheadThreads(s2)).isEqualTo(2)
        assertThat(gateway.bulkheadThreads(s1)).isEqualTo(8)
    }

    @Test
    fun `BH6 threads가 1 미만이거나 grace-ms가 음수이거나 덮어쓴 값이 1 미만이면 기동을 거부한다`() {
        assertThatThrownBy { bind("threads" to "0") }.hasRootCauseInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { bind("grace-ms" to "-1") }.hasRootCauseInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { bind("threads-by-supplier.S1" to "0") }.hasRootCauseInstanceOf(IllegalArgumentException::class.java)
        assertThat(bind()).isEqualTo(BulkheadProperties(threads = 64, graceMs = 500))
    }

    @Test
    fun `BH8 call_seconds는 Ok, Throttled, Failed만 기록하고 NoBudget과 거절은 기록하지 않는다`() {
        val result = AtomicReference<AdapterResult<List<Observation>>>(AdapterResult.Ok(emptyList()))
        val normal = FakeAdapter(s1, capabilities) { result.get() }
        val stuck = blocking(s2)
        val budget = CountingBudget()
        newGateway(listOf(normal, stuck), budget, BulkheadProperties(threads = 4, threadsBySupplier = mapOf("S2" to 1)))

        call(s1)
        result.set(AdapterResult.Throttled(null))
        call(s1)
        result.set(AdapterResult.Failed(FailureKind.SERVER_ERROR, "x"))
        call(s1)
        budget.allow = false
        call(s1) // NoBudget
        budget.allow = true
        saturate(s2, 1)
        assertThat(call(s2)).isEqualTo(GatewayResult.NoBudget) // 거절

        val recorded = meters.find("metasearchlayer_gateway_call_seconds").timers().sumOf { it.count() }
        assertThat(recorded).isEqualTo(3)
        assertThat(meters.find("metasearchlayer_gateway_call_seconds").tag("sid", "S2").timer()).isNull()
    }

    @Test
    fun `BH9 어댑터 호출은 그 공급사의 실행기 스레드에서 일어난다`() {
        val adapter = sleeping(s1, 0)
        newGateway(listOf(adapter))

        call(s1)

        assertThat(adapter.threadName.get()).startsWith("gateway-S1-")
    }

    @Test
    fun `등록되지 않은 공급사는 실행기에 넣기 전에 NoSuchElementException을 던진다`() {
        newGateway(listOf(sleeping(s1, 0)))

        assertThatThrownBy { call(SupplierId("S9")) }.isInstanceOf(NoSuchElementException::class.java)
        assertThat(meters.find("metasearchlayer_gateway_bulkhead_active").tag("sid", "S9").gauge()).isNull()
    }

    private fun bind(vararg values: Pair<String, String>): BulkheadProperties =
        Binder(MapConfigurationPropertySource(values.associate { (k, v) -> "metasearchlayer.gateway.bulkhead.$k" to v }))
            .bind("metasearchlayer.gateway.bulkhead", BulkheadProperties::class.java)
            .orElseGet { BulkheadProperties() }
}
