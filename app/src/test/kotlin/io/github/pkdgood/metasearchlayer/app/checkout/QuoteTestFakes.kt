package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class FakeGateway(var onPriceCheck: (PriceCheckRequest) -> GatewayResult<PriceCheck>) : SupplierGateway {
    val priceCheckCalls = AtomicInteger()

    override fun fetchRates(
        supplierId: SupplierId,
        request: RateRequest,
        budgetClass: BudgetClass,
    ): GatewayResult<List<Observation>> = error("결제 확인은 fetchRates를 부르지 않는다")

    override fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck> {
        priceCheckCalls.incrementAndGet()
        return onPriceCheck(request)
    }

    override fun capabilities(supplierId: SupplierId): Capabilities = error("쓰지 않는다")
}

class RecordingPublisher(var behavior: (List<Observation>) -> Boolean = { true }) : ObservationPublisher {
    val published = CopyOnWriteArrayList<Observation>()

    override fun publish(observations: List<Observation>): Boolean {
        published.addAll(observations)
        return behavior(observations)
    }
}

class RecordingAudit : AuditRecorder {
    val quotes = CopyOnWriteArrayList<QuoteRecord>()

    override fun listSample(record: ListSample) = error("쓰지 않는다")

    override fun coverageSnapshot(record: CoverageSnapshot) = error("쓰지 않는다")

    override fun quote(record: QuoteRecord) {
        quotes.add(record)
    }
}

class OnePropertyCatalog(private val info: PropertyInfo) : Catalog {
    override fun property(id: PropertyId): PropertyInfo? = info.takeIf { it.id == id }

    override fun propertiesInRegion(regionId: RegionId): List<PropertyInfo> = listOf(info)

    override fun propertiesOfSupplier(supplierId: SupplierId): List<PropertyId> = listOf(info.id)

    override fun regions(): List<RegionId> = listOf(info.regionId)
}

object QuoteFixtures {
    val property = PropertyInfo(
        id = PropertyId("p000123"),
        name = "시험 숙소",
        regionId = RegionId("rg001"),
        starRating = 4,
        reviewScore = 4.3,
        rank = 0,
        suppliers = listOf(SupplierId("S1")),
    )

    val context = RequestContext("req-1", "client-1")

    fun input(displayed: Long = 184_000) = QuoteInput(
        supplierId = SupplierId("S1"),
        propertyId = PropertyId("p000123"),
        roomTypeId = RoomTypeId("p000123-r02"),
        optionId = OptionId("p000123-r02-o03"),
        rateType = RateType("A"),
        stay = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0)),
        displayedTotalMinor = displayed,
    )

    fun available(total: Long, validUntilMs: Long? = 1_795_889_183_456) = PriceCheck(
        state = StockState.AVAILABLE,
        totalMinor = total,
        currency = "KRW",
        version = 77,
        validUntil = validUntilMs?.let { Instant.ofEpochMilli(it) },
        requestedAt = Instant.ofEpochMilli(1_795_889_123_456),
    )

    fun soldOut() = PriceCheck(
        state = StockState.SOLD_OUT,
        totalMinor = null,
        currency = null,
        version = 78,
        validUntil = null,
        requestedAt = Instant.ofEpochMilli(1_795_889_123_456),
    )
}
