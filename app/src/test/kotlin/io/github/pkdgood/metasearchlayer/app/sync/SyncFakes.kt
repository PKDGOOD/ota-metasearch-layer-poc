package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.budget.BudgetReader
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.RateTypeStay
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList

val STAY = StayQuery(LocalDate.of(2027, 1, 10), 2, Occupancy(2, 0))

fun capabilities(
    batchSize: Int = 250,
    rateTypes: List<String> = listOf("A"),
    limit: LimitSpec = LimitSpec.Rate(600, Duration.ofSeconds(60), windowAligned = true),
) = Capabilities(batchSize, rateTypes.map(::RateType), limit, PriceCheckSupport.ViaRates, providesVersion = true)

class FakeGateway(var caps: Capabilities = capabilities()) : SupplierGateway {
    val calls = CopyOnWriteArrayList<RateRequest>()
    val budgetClasses = CopyOnWriteArrayList<BudgetClass>()

    /** 호출마다 돌려줄 값. 기본은 요청한 숙소마다 SOLD_OUT 관측 하나 */
    var respond: (RateRequest) -> GatewayResult<List<Observation>> = { req ->
        GatewayResult.Ok(req.propertyIds.map { observation(SupplierId("S1"), it, req.rateType) })
    }

    override fun fetchRates(
        supplierId: SupplierId,
        request: RateRequest,
        budgetClass: BudgetClass,
    ): GatewayResult<List<Observation>> {
        calls.add(request)
        budgetClasses.add(budgetClass)
        return respond(request)
    }

    override fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck> =
        throw UnsupportedOperationException()

    override fun capabilities(supplierId: SupplierId): Capabilities = caps
}

fun observation(sid: SupplierId, propertyId: PropertyId, rateType: RateType) = Observation(
    supplierId = sid,
    propertyId = propertyId,
    stay = STAY,
    rateType = rateType,
    state = StockState.SOLD_OUT,
    options = emptyList(),
    version = 1,
    requestedAt = Instant.EPOCH,
    source = ObservationSource.SYNC,
)

class FakePublisher(var succeed: Boolean = true) : ObservationPublisher {
    val published = CopyOnWriteArrayList<Observation>()

    override fun publish(observations: List<Observation>): Boolean {
        if (succeed) published.addAll(observations)
        return succeed
    }
}

class FakePriceStore(private val confirmedAt: Map<PropertyId, Instant> = emptyMap()) : PriceStore {
    override fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>): Map<SupplierId, SupplierStay> =
        throw UnsupportedOperationException()

    override fun getMany(
        propertyIds: List<PropertyId>,
        stay: StayQuery,
        suppliersOf: (PropertyId) -> List<SupplierId>,
    ): Map<PropertyId, Map<SupplierId, SupplierStay>> =
        propertyIds.filter { it in confirmedAt }.associateWith { id ->
            val sid = suppliersOf(id).first()
            val rate = RateTypeStay(StockState.SOLD_OUT, 1, confirmedAt.getValue(id), emptyList())
            mapOf(sid to SupplierStay(sid, mapOf(RateType("A") to rate)))
        }
}

class FakeSeenStays(private val seen: List<Pair<RegionId, StayQuery>>) : SeenStays {
    override fun touch(regionId: RegionId, stay: StayQuery) = Unit

    override fun all(): List<Pair<RegionId, StayQuery>> = seen
}

class FakeCatalog(private val regions: Map<RegionId, List<PropertyInfo>>) : Catalog {
    override fun property(id: PropertyId): PropertyInfo? = regions.values.flatten().firstOrNull { it.id == id }

    override fun propertiesInRegion(regionId: RegionId): List<PropertyInfo> = regions[regionId].orEmpty()

    override fun propertiesOfSupplier(supplierId: SupplierId): List<PropertyId> =
        regions.values.flatten().filter { supplierId in it.suppliers }.map { it.id }

    override fun regions(): List<RegionId> = regions.keys.toList()
}

fun properties(region: RegionId, count: Int, suppliers: List<SupplierId>, prefix: String = "p"): List<PropertyInfo> =
    (0 until count).map {
        PropertyInfo(PropertyId("$prefix%05d".format(it)), "n$it", region, 3, 4.0, it, suppliers)
    }

/** 일정 계산이 읽는 BACKGROUND 몫(초당 토큰). 기본 8.36은 S1의 9.83 x 0.85다. */
class FakeBudgetReader(var ratePerSec: Double = 8.36) : BudgetReader {
    override fun backgroundRatePerSec(supplierId: SupplierId): Double = ratePerSec
}

/** 조합마다 정해 둔 수요를 돌려준다. 정하지 않은 조합은 수요가 없다. */
class FakeDemandSignals(var byStay: Map<String, StayDemand> = emptyMap()) : DemandSignals {
    override fun record(clientId: String, channel: DemandChannel, stay: StayQuery, regionId: RegionId?, propertyIds: List<PropertyId>) =
        Unit

    override fun read(stay: StayQuery): StayDemand = byStay[stay.key] ?: StayDemand(emptyMap(), emptyMap())
}

/** 숙소마다 정해 둔 변경 빈도(초당)를 돌려준다. 정하지 않은 숙소는 [default]다. */
class FakeChangeRates(var default: Double = 1.0 / 3600, var byProperty: Map<PropertyId, Double> = emptyMap()) : ChangeRates {
    override fun perSec(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): Double =
        byProperty[propertyId] ?: default

    override fun perSecMany(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>): Map<PropertyId, Double> =
        propertyIds.associateWith { perSec(supplierId, it, stay) }
}
