package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.catalog.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.app.sync.PiggybackQueue
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 재조회 판단과 실행(09 문서 2, 3절) 테스트의 조립. 게이트웨이와 발행기는 가짜, 저장소는 메모리다. */
class RefetchFixture(
    val suppliers: List<SupplierId> = listOf(SUPPLIER_S1),
    rateTypes: List<String> = listOf("A"),
    waitCapMs: Long = 200,
    executor: Executor = ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS, ArrayBlockingQueue(64)),
    flightStore: FlightStore = MemoryFlightStore(),
    flightLeaseMs: Long = 2000,
    batchSize: Int = 250,
    piggybackMax: Int = 49,
    val piggyback: PiggybackQueue = EmptyPiggybackQueue,
    cap: ClientRefetchCap = UnlimitedCap,
    val clock: java.time.Clock = fixedClock(),
) {
    val p = pid(1)
    val query = DetailApiFixture.STAY
    val store = MapPriceStore()
    val demand = RecordingDemand()
    val gateway = FakeDetailGateway(rateTypes, batchSize)
    val publisher = ApplyingPublisher(store)
    val rates = FixedRates(perHour(0.05))
    val meters = SimpleMeterRegistry()
    val props = DetailProperties(waitCapMs = waitCapMs, reflectPollMs = 10, flightLeaseMs = flightLeaseMs, piggybackMax = piggybackMax)

    val service = buildDetailService(
        FakeCatalog(listOf(property(1, suppliers))), store, demand, gateway, publisher, rates, props, clock, meters, executor, flightStore, piggyback, cap,
    )

    /** 조합의 저장값. 공급사마다 (유형 -> 가격, 확인한 지 얼마)를 준다. */
    fun seed(vararg stays: SupplierStay) = store.put(p, *stays)

    fun stored(supplier: SupplierId, rateType: String, totalMinor: Long, age: Duration, version: Long = 5, state: StockState = StockState.AVAILABLE) =
        stay(
            supplier,
            rateType to rate(opt(p, 1, 1, rateType, totalMinor).copy(version = version), state = state, version = version, requestedAt = NOW.minus(age)),
        )

    fun detail() = service.detail(p, query, "c-1")

    fun priceOf(view: DetailView, supplier: SupplierId, rateType: String = "A"): Long? =
        view.suppliers.firstOrNull { it.stay.supplierId == supplier }?.stay?.byRateType?.get(io.github.pkdgood.metasearchlayer.core.model.RateType(rateType))
            ?.options?.firstOrNull()?.totalMinor

    fun refetchOf(view: DetailView, supplier: SupplierId): RefetchOutcome? =
        view.suppliers.firstOrNull { it.stay.supplierId == supplier }?.refetch
}

fun eventually(timeoutMs: Long = 2000, condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
        if (condition()) return true
        Thread.sleep(10)
    }
    return condition()
}
