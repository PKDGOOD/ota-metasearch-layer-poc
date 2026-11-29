package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.RateTypeStay
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.app.sync.SeenStays
import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SubRegionId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

val REGION = RegionId("rg001")
val S1 = SupplierId("S1")
val S2 = SupplierId("S2")
val CONFIRMED_AT: Instant = Instant.ofEpochMilli(1_795_889_123_456)

fun pid(rank: Int) = PropertyId("p%06d".format(rank))

fun property(
    rank: Int,
    suppliers: List<SupplierId> = listOf(S1),
    region: RegionId = REGION,
    stars: Int = 4,
    review: Double = 4.3,
    subRegion: String = "${region.value}-s01",
) = PropertyInfo(pid(rank), "숙소 $rank", region, stars, review, rank, suppliers, SubRegionId(subRegion))

fun option(propertyId: PropertyId, totalMinor: Long, rateType: String = "A") = OptionPrice(
    RoomTypeId("${propertyId.value}-r01"), OptionId("${propertyId.value}-r01-o01"),
    RateType(rateType), totalMinor, "KRW", 1,
)

fun available(supplier: SupplierId, vararg options: OptionPrice) = SupplierStay(
    supplier,
    mapOf(RateType("A") to RateTypeStay(StockState.AVAILABLE, 1, CONFIRMED_AT, options.toList())),
)

fun soldOut(supplier: SupplierId) = SupplierStay(
    supplier,
    mapOf(RateType("A") to RateTypeStay(StockState.SOLD_OUT, 1, CONFIRMED_AT, emptyList())),
)

class FakeCatalog(private val properties: List<PropertyInfo>) : Catalog {
    private val byRegion = properties.groupBy { it.regionId }.mapValues { (_, v) -> v.sortedBy { it.rank } }

    override fun property(id: PropertyId) = properties.firstOrNull { it.id == id }
    override fun propertiesInRegion(regionId: RegionId) = byRegion[regionId].orEmpty()
    override fun propertiesOfSupplier(supplierId: SupplierId) =
        properties.filter { supplierId in it.suppliers }.map { it.id }

    override fun regions() = byRegion.keys.toList()
}

class FakePriceStore(
    private val data: MutableMap<PropertyId, Map<SupplierId, SupplierStay>> = mutableMapOf(),
) : PriceStore {
    var failure: RuntimeException? = null
    val readSizes = CopyOnWriteArrayList<Int>()
    val readIds = CopyOnWriteArrayList<PropertyId>()

    fun put(propertyId: PropertyId, vararg stays: SupplierStay) {
        data[propertyId] = stays.associateBy { it.supplierId }
    }

    override fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>) =
        data[propertyId].orEmpty().filterKeys { it in suppliers }

    override fun getMany(
        propertyIds: List<PropertyId>,
        stay: StayQuery,
        suppliersOf: (PropertyId) -> List<SupplierId>,
    ): Map<PropertyId, Map<SupplierId, SupplierStay>> {
        failure?.let { throw it }
        readSizes += propertyIds.size
        readIds += propertyIds
        return propertyIds.mapNotNull { id ->
            data[id]?.let { id to it.filterKeys { s -> s in suppliersOf(id) } }
        }.toMap()
    }
}

class RecordingSeenStays : SeenStays {
    val touched = CopyOnWriteArrayList<Pair<RegionId, StayQuery>>()

    /** touch가 불린 시점에 탐색 표시가 달려 있었는지 */
    val markerAtTouch = CopyOnWriteArrayList<String?>()

    override fun touch(regionId: RegionId, stay: StayQuery) {
        touched += regionId to stay
        markerAtTouch += BrowseMarker.current()
    }

    override fun all() = touched.toList()
}

class RecordingAuditRecorder : AuditRecorder {
    val listSamples = CopyOnWriteArrayList<ListSample>()
    val coverageSnapshots = CopyOnWriteArrayList<CoverageSnapshot>()
    var failure: RuntimeException? = null

    override fun listSample(record: ListSample) {
        failure?.let { throw it }
        listSamples += record
    }

    override fun coverageSnapshot(record: CoverageSnapshot) {
        failure?.let { throw it }
        coverageSnapshots += record
    }

    override fun quote(record: QuoteRecord) = Unit
}
