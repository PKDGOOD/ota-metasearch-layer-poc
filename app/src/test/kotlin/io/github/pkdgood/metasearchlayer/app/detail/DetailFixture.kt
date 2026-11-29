package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.catalog.BrowseMarkerFilter
import io.github.pkdgood.metasearchlayer.app.catalog.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.sync.ChangeRates
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import java.time.Duration
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.RateTypeStay
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.app.sync.PiggybackQueue
import io.github.pkdgood.metasearchlayer.app.sync.StayDemand
import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

val NOW: Instant = Instant.parse("2026-12-01T03:00:00Z")

fun fixedClock(at: Instant = NOW): Clock = Clock.fixed(at, ZoneOffset.UTC)

fun opt(propertyId: PropertyId, room: Int, option: Int, rateType: String, totalMinor: Long) = OptionPrice(
    RoomTypeId("${propertyId.value}-r%02d".format(room)),
    OptionId("${propertyId.value}-r%02d-o%02d".format(room, option)),
    RateType(rateType), totalMinor, "KRW", 1,
)

fun rate(
    vararg options: OptionPrice,
    state: StockState = StockState.AVAILABLE,
    requestedAt: Instant = NOW,
    version: Long = 1,
) = RateTypeStay(state, version, requestedAt, if (state == StockState.AVAILABLE) options.toList() else emptyList())

fun stay(supplier: SupplierId, vararg rates: Pair<String, RateTypeStay>) =
    SupplierStay(supplier, rates.associate { (type, r) -> RateType(type) to r })

class RecordingDemand : DemandSignals {
    data class Entry(val clientId: String, val channel: DemandChannel, val stay: StayQuery, val region: RegionId?, val ids: List<PropertyId>)

    val entries = CopyOnWriteArrayList<Entry>()

    /** record가 불린 시점의 탐색 표시 */
    val markers = CopyOnWriteArrayList<String?>()

    override fun record(clientId: String, channel: DemandChannel, stay: StayQuery, regionId: RegionId?, propertyIds: List<PropertyId>) {
        entries += Entry(clientId, channel, stay, regionId, propertyIds)
        markers += BrowseMarker.current()
    }

    override fun read(stay: StayQuery): StayDemand = throw UnsupportedOperationException()
}

class RecordingDetailAudit : AuditRecorder {
    val samples = CopyOnWriteArrayList<DetailSample>()
    var failure: RuntimeException? = null

    override fun listSample(record: ListSample) = Unit

    override fun coverageSnapshot(record: CoverageSnapshot) = Unit

    override fun quote(record: QuoteRecord) = Unit

    override fun detailSample(record: DetailSample) {
        failure?.let { throw it }
        samples += record
    }
}

/** 저장값만 돌려주는 상세 API 조립. 저장소, 수요 신호, 대조용 기록은 가짜다. */
class DetailApiFixture(properties: List<PropertyInfo> = listOf(property(1, listOf(SUPPLIER_S1, SUPPLIER_S2)))) {
    val clock: Clock = fixedClock()
    val store = MapPriceStore()
    val demand = RecordingDemand()
    val audit = RecordingDetailAudit()
    val meters = SimpleMeterRegistry()
    val props = DetailProperties(waitCapMs = 250, reflectPollMs = 10)

    val gateway = FakeDetailGateway().apply { respond = { _, _, _ -> GatewayResult.NoBudget } }
    private val executor = ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, ArrayBlockingQueue(8))
    private val service = buildDetailService(
        FakeCatalog(properties), store, demand, gateway, ApplyingPublisher(store), FixedRates(0.0), props, clock, meters, executor,
    )

    val mvc: MockMvc = MockMvcBuilders
        .standaloneSetup(DetailController(service, DetailAuditor(audit), clock))
        .addFilters<StandaloneMockMvcBuilder>(BrowseMarkerFilter())
        .build()

    fun detail(
        propertyId: String = "p000001",
        query: String = VALID_QUERY,
        vararg headers: Pair<String, String>,
    ) = mvc.perform(get("/api/properties/$propertyId?$query").also { r -> headers.forEach { (k, v) -> r.header(k, v) } })

    companion object {
        const val VALID_QUERY = "checkin=2026-12-10&nights=2&adults=2"
        val STAY: StayQuery = StayQuery.parse("2026-12-10:2:2-0")
    }
}

val SUPPLIER_S1 = SupplierId("S1")
val SUPPLIER_S2 = SupplierId("S2")

/** (숙소) 단위로 공급사별 저장값을 들고 있는 가짜 저장소 */
class MapPriceStore : PriceStore {
    private val data = java.util.concurrent.ConcurrentHashMap<PropertyId, Map<SupplierId, SupplierStay>>()
    var failure: RuntimeException? = null

    fun put(propertyId: PropertyId, vararg stays: SupplierStay) {
        data[propertyId] = stays.associateBy { it.supplierId }
    }

    override fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>): Map<SupplierId, SupplierStay> {
        failure?.let { throw it }
        return data[propertyId].orEmpty().filterKeys { it in suppliers }
    }

    override fun getMany(
        propertyIds: List<PropertyId>,
        stay: StayQuery,
        suppliersOf: (PropertyId) -> List<SupplierId>,
    ): Map<PropertyId, Map<SupplierId, SupplierStay>> =
        propertyIds.associateWith { get(it, stay, suppliersOf(it)) }

    /** store_put과 같은 규칙: 버전이 더 크면 값을 바꾸고, 같으면 확인 시각만 늦추고, 낮으면 버린다. */
    @Synchronized
    fun apply(o: Observation) {
        val stays = data[o.propertyId].orEmpty()
        val current = stays[o.supplierId]?.byRateType.orEmpty()
        val old = current[o.rateType]
        // 실제 저장소처럼 확인 시각을 밀리초로 담는다
        val at = o.requestedAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
        val next = when {
            old == null || o.version > old.version -> RateTypeStay(o.state, o.version, at, o.options)
            o.version == old.version && at > old.requestedAt -> old.copy(requestedAt = at)
            else -> return
        }
        data[o.propertyId] = stays + (o.supplierId to SupplierStay(o.supplierId, current + (o.rateType to next)))
    }
}

class FixedRates(var perSec: Double) : ChangeRates {
    override fun perSec(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery) = perSec

    override fun perSecMany(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>) =
        propertyIds.associateWith { perSec }
}

fun perHour(changes: Double) = changes / 3600.0

fun buildDetailService(
    catalog: Catalog,
    store: PriceStore,
    demand: DemandSignals,
    gateway: SupplierGateway,
    publisher: ObservationPublisher,
    rates: ChangeRates,
    props: DetailProperties,
    clock: Clock,
    meters: io.micrometer.core.instrument.MeterRegistry,
    executor: java.util.concurrent.Executor,
    flightStore: FlightStore = MemoryFlightStore(),
    piggyback: PiggybackQueue = EmptyPiggybackQueue,
    cap: ClientRefetchCap = UnlimitedCap,
) = DefaultDetailService(
    catalog, store, demand, gateway,
    RefetchJudge(rates, clock, props),
    RefetchFlights(flightStore, Refetcher(gateway, publisher, store, props, executor, piggyback, meters), props, clock),
    cap, props, meters,
)

/** 클라이언트 상한을 보지 않는 테스트의 기본값 */
object UnlimitedCap : ClientRefetchCap {
    override fun tryAcquire(clientId: String) = true
}

/** 수집 대기열이 비어 있는 것처럼 구는 가짜. 끼워 싣기를 보지 않는 테스트의 기본값 */
object EmptyPiggybackQueue : PiggybackQueue {
    override fun take(supplierId: SupplierId, stay: StayQuery, count: Int, exclude: PropertyId) = emptyList<PropertyId>()

    override fun giveBack(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>) = Unit
}

/** Redis 없이 쓰는 `flight:` 키. 끝난 키는 남기지 않는다. 합치기 테스트는 진짜 Redis를 쓴다. */
class MemoryFlightStore : FlightStore {
    private val data = java.util.concurrent.ConcurrentHashMap<String, FlightRecord>()

    override fun read(key: String) = data[key]

    override fun tryStart(key: String, record: FlightRecord) = data.putIfAbsent(key, record) == null

    override fun renew(key: String, token: String, earlyReason: RefetchOutcome?): Boolean {
        val record = data[key]?.takeIf { it.token == token } ?: return false
        if (earlyReason != null) data[key] = record.copy(reason = earlyReason)
        return true
    }

    /** 끝난 키는 곧바로 사라진다(남기는 시간이 지난 것으로 본다) */
    override fun finish(key: String, token: String, record: FlightRecord, ttlMs: Long) =
        data[key]?.token == token && data.remove(key) != null
}

class GatewayCall(val supplierId: SupplierId, val request: RateRequest, val budgetClass: BudgetClass, val thread: Thread)

/** 호출을 기록하고 [respond]가 정한 대로 답하는 가짜 게이트웨이 */
class FakeDetailGateway(rateTypes: List<String> = listOf("A"), batchSize: Int = 250) : SupplierGateway {
    var capsOf: (SupplierId) -> Capabilities = {
        Capabilities(
            batchSize, rateTypes.map(::RateType), LimitSpec.Rate(600, Duration.ofSeconds(60), windowAligned = true),
            PriceCheckSupport.ViaRates, providesVersion = true,
        )
    }
    val calls = CopyOnWriteArrayList<GatewayCall>()

    var respond: (SupplierId, RateRequest, BudgetClass) -> GatewayResult<List<Observation>> = { sid, req, _ ->
        GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 100_000, version = 10) })
    }

    override fun fetchRates(supplierId: SupplierId, request: RateRequest, budgetClass: BudgetClass): GatewayResult<List<Observation>> {
        calls += GatewayCall(supplierId, request, budgetClass, Thread.currentThread())
        return respond(supplierId, request, budgetClass)
    }

    override fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck> =
        throw UnsupportedOperationException()

    override fun capabilities(supplierId: SupplierId): Capabilities = capsOf(supplierId)
}

/** 요청한 숙소에 대한 AVAILABLE 관측 하나 */
fun observed(
    supplierId: SupplierId,
    propertyId: PropertyId,
    request: RateRequest,
    totalMinor: Long,
    version: Long,
    requestedAt: Instant = NOW,
) = Observation(
    supplierId, propertyId, request.stay, request.rateType, StockState.AVAILABLE,
    listOf(opt(propertyId, 1, 1, request.rateType.value, totalMinor).copy(version = version)),
    version, requestedAt, request.source,
)

/** 발행한 관측을 반영기 대신 곧바로 [MapPriceStore]에 쓰는 가짜 발행기. 05 문서의 store_put 규칙을 따른다. */
class ApplyingPublisher(private val store: MapPriceStore) : ObservationPublisher {
    val published = CopyOnWriteArrayList<Observation>()
    var succeed = true

    /** false면 발행만 하고 저장소에는 쓰지 않는다. 반영기가 늦는 상황 */
    var apply = true

    override fun publish(observations: List<Observation>): Boolean {
        if (!succeed) return false
        published.addAll(observations)
        if (apply) observations.forEach(store::apply)
        return true
    }
}
