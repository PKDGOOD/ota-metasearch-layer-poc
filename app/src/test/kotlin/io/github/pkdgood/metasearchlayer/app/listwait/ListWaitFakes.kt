package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.RateTypeStay
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentHashMap

/** 가짜 게이트웨이가 한 호출에 어떻게 답할지. */
data class Reply(val delayMs: Long = 0, val kind: Kind = Kind.OK) {
    enum class Kind { OK, NO_BUDGET, THROTTLED, FAILED }
}

class FakeGateway(
    capabilities: Map<SupplierId, Capabilities>,
    /** (공급사, 요청)마다의 응답. 기본은 지연 없이 OK */
    var reply: (SupplierId, RateRequest) -> Reply = { _, _ -> Reply() },
) : SupplierGateway {
    data class Call(
        val supplierId: SupplierId,
        val request: RateRequest,
        val budgetClass: BudgetClass,
        val thread: Thread,
        val marker: String?,
    )

    private val capabilitiesBySupplier = capabilities
    val calls = CopyOnWriteArrayList<Call>()

    /** NoBudget이 아니라서 어댑터까지 갔을 호출 수 */
    val adapterCalls get() = calls.count { reply(it.supplierId, it.request).kind != Reply.Kind.NO_BUDGET }

    override fun fetchRates(supplierId: SupplierId, request: RateRequest, budgetClass: BudgetClass): GatewayResult<List<Observation>> {
        calls += Call(supplierId, request, budgetClass, Thread.currentThread(), BrowseMarker.current())
        val r = reply(supplierId, request)
        if (r.delayMs > 0) Thread.sleep(r.delayMs)
        return when (r.kind) {
            Reply.Kind.OK -> GatewayResult.Ok(request.propertyIds.map { observation(supplierId, it, request) })
            Reply.Kind.NO_BUDGET -> GatewayResult.NoBudget
            Reply.Kind.THROTTLED -> GatewayResult.Throttled(null)
            Reply.Kind.FAILED -> GatewayResult.Failed(FailureKind.CONNECT, "연결 실패")
        }
    }

    private fun observation(supplierId: SupplierId, propertyId: PropertyId, request: RateRequest) = Observation(
        supplierId, propertyId, request.stay, request.rateType, StockState.AVAILABLE,
        listOf(
            OptionPrice(
                RoomTypeId("${propertyId.value}-r01"), OptionId("${propertyId.value}-r01-o01"),
                request.rateType, 100_000, "KRW", 1,
            ),
        ),
        1, Instant.ofEpochMilli(1_795_889_123_456), request.source,
    )

    override fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck> =
        error("리스트 대기는 priceCheck를 부르지 않는다")

    override fun capabilities(supplierId: SupplierId): Capabilities = capabilitiesBySupplier.getValue(supplierId)
}

fun caps(batchSize: Int = 250, vararg rateTypes: String) = Capabilities(
    batchSize, rateTypes.ifEmpty { arrayOf("A") }.map { RateType(it) }, LimitSpec.Rate(10, Duration.ofSeconds(1), false),
    PriceCheckSupport.ViaRates, true,
)

/** 관측을 받아 저장소에 반영하는 반영기 흉내. [frozen]이면 반영하지 않는다. */
class ProjectingStore : PriceStore, ObservationPublisher {
    var frozen = false
    var failPublish = false
    var publishDelayMs = 0L
    val published = CopyOnWriteArrayList<Observation>()
    private val data = ConcurrentHashMap<String, RateTypeStay>()

    override fun publish(observations: List<Observation>): Boolean {
        if (publishDelayMs > 0) Thread.sleep(publishDelayMs)
        if (failPublish) return false
        published += observations
        if (!frozen) observations.forEach(::apply)
        return true
    }

    /** 얼려 둔 동안 쌓인 관측을 반영한다. */
    fun thaw() {
        frozen = false
        published.forEach(::apply)
    }

    fun apply(o: Observation) {
        data[key(o.propertyId, o.stay, o.supplierId, o.rateType)] =
            RateTypeStay(o.state, o.version, o.requestedAt, o.options)
    }

    fun clear() = data.clear()

    private fun key(p: PropertyId, stay: StayQuery, s: SupplierId, r: RateType) = "${p.value}|${stay.key}|${s.value}|${r.value}"

    override fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>): Map<SupplierId, SupplierStay> =
        suppliers.mapNotNull { s -> stayOf(propertyId, stay, s)?.let { s to it } }.toMap()

    override fun getMany(
        propertyIds: List<PropertyId>,
        stay: StayQuery,
        suppliersOf: (PropertyId) -> List<SupplierId>,
    ): Map<PropertyId, Map<SupplierId, SupplierStay>> =
        propertyIds.mapNotNull { id ->
            get(id, stay, suppliersOf(id)).takeIf { it.isNotEmpty() }?.let { id to it }
        }.toMap()

    private fun stayOf(p: PropertyId, stay: StayQuery, s: SupplierId): SupplierStay? {
        val byRate = data.entries
            .filter { it.key.startsWith("${p.value}|${stay.key}|${s.value}|") }
            .associate { RateType(it.key.substringAfterLast('|')) to it.value }
        return byRate.takeIf { it.isNotEmpty() }?.let { SupplierStay(s, it) }
    }
}

/** 호출된 인자와 결과를 남기는 리스트 대기. */
class RecordingListWait(private val delegate: ListWait) : ListWait {
    data class Call(val regionId: RegionId, val filter: ListFilter, val maxWait: Duration)

    val calls = CopyOnWriteArrayList<Call>()
    val outcomes = CopyOnWriteArrayList<ListWaitOutcome>()

    override fun await(regionId: RegionId, stay: StayQuery, filter: ListFilter, maxWait: Duration): ListWaitOutcome {
        calls += Call(regionId, filter, maxWait)
        return delegate.await(regionId, stay, filter, maxWait).also { outcomes += it }
    }
}
