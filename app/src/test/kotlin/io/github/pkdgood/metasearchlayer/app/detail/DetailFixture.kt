package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.catalog.BrowseMarkerFilter
import io.github.pkdgood.metasearchlayer.app.catalog.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.RateTypeStay
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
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
    val props = DetailProperties()

    private val service = DefaultDetailService(FakeCatalog(properties), store, demand)

    val mvc: MockMvc = MockMvcBuilders
        .standaloneSetup(DetailController(service, DetailAuditor(audit), clock, props, meters))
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
}
