package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * 상세(06 문서 4절, 09 문서 1 ~ 3절). 저장값을 읽고, 낡은 공급사만 다시 물은 뒤, 저장값을 다시 읽어 응답을 만든다.
 * 같은 대상의 재조회는 합친다(09 문서 4절). 받은 값을 응답에 바로 싣지 않는다. 결과는 이벤트 로그를 거쳐 저장소에 반영되고 요청은 반영된 값을 읽는다.
 */
class DefaultDetailService(
    private val catalog: Catalog,
    private val store: PriceStore,
    private val demand: DemandSignals,
    private val gateway: SupplierGateway,
    private val judge: RefetchJudge,
    private val flights: RefetchFlights,
    private val cap: ClientRefetchCap,
    private val props: DetailProperties,
    private val meters: MeterRegistry,
) : DetailService {
    /**
     * 응답 시간. `refetched`는 이 요청이 재조회를 하나라도 시작했는지다. 응답 공급사 목록이 아니라 대상 목록으로 정한다
     * (저장값이 없는 공급사의 재조회가 실패해 응답에서 빠져도 재조회는 있었다). 버킷 경계는 08 문서 2.2.
     */
    private val detailTimers = listOf(true, false).associateWith { refetched ->
        Timer.builder("metasearchlayer.detail")
            .tag("refetched", refetched.toString())
            .serviceLevelObjectives(Duration.ofMillis(FAST_BOUND_MS), Duration.ofMillis(props.waitCapMs + 100))
            .register(meters)
    }

    private val waitTimer = Timer.builder("metasearchlayer.detail.refetch.wait").publishPercentileHistogram().register(meters)

    override fun detail(propertyId: PropertyId, stay: StayQuery, clientId: String): DetailView {
        val received = System.nanoTime()
        val property = catalog.property(propertyId) ?: throw UnknownProperty(propertyId)
        demand.record(clientId, DemandChannel.DETAIL, stay, null, listOf(propertyId))

        val stored = read(property, stay)
        val targets = property.suppliers.filter {
            judge.needsRefetch(it, propertyId, stay, stored[it], gateway.capabilities(it).rateTypes)
        }
        val results = refetch(property, stay, targets, BudgetClass.DETAIL, received, clientId)

        meters.counter("metasearchlayer_detail_requests_total", "called", results.values.any { it.called }.toString()).increment()
        (property.suppliers - targets.toSet()).forEach { count(it, BudgetClass.DETAIL, RefetchOutcome.NOT_NEEDED) }

        val view = build(property, if (targets.isEmpty()) stored else read(property, stay), results)
        detailTimers.getValue(targets.isNotEmpty()).record(System.nanoTime() - received, TimeUnit.NANOSECONDS)
        return view
    }

    override fun refreshAll(propertyId: PropertyId, stay: StayQuery): DetailView {
        val received = System.nanoTime()
        val property = catalog.property(propertyId) ?: throw UnknownProperty(propertyId)
        val results = refetch(property, stay, property.suppliers, BudgetClass.CHECKOUT, received, clientId = null)
        return build(property, read(property, stay), results)
    }

    /**
     * 진행 중인 재조회에는 합류하고, 새로 시작할 것이 남으면 클라이언트 상한(09 문서 5절)을 거쳐 시작한다.
     * [clientId]가 null이면(결제 확인의 전체 재조회) 상한을 쓰지 않는다.
     * 재조회들을 요청을 받은 때부터 `wait-cap-ms`까지 함께 기다린다. 상한에 닿은 재조회는 TIMED_OUT이고
     * 호출은 계속 간다. 닿은 호출은 아직 결과를 모르므로 어댑터까지 갔다고 본다.
     */
    private fun refetch(
        property: PropertyInfo,
        stay: StayQuery,
        targets: List<SupplierId>,
        budgetClass: BudgetClass,
        received: Long,
        clientId: String?,
    ): Map<SupplierId, RefetchResult> {
        if (targets.isEmpty()) return emptyMap()
        val handles = HashMap<SupplierId, Flight>()
        val fresh = targets.filter { sid -> flights.find(sid, property.id, stay)?.also { handles[sid] = it } == null }
        if (fresh.isNotEmpty()) {
            if (clientId != null && overCap(clientId)) {
                meters.counter("metasearchlayer_detail_client_capped_total").increment()
                fresh.forEach { handles[it] = Flight(joined = false) { RefetchResult(RefetchOutcome.CLIENT_CAP, called = false) } }
            } else {
                fresh.forEach { handles[it] = flights.start(it, property.id, stay, budgetClass) }
            }
        }
        val deadline = received + TimeUnit.MILLISECONDS.toNanos(props.waitCapMs)

        val results = handles.mapValues { (_, flight) -> flight.await(deadline) }
        waitTimer.record(System.nanoTime() - received, TimeUnit.NANOSECONDS)
        results.forEach { (sid, result) -> count(sid, budgetClass, result.outcome, handles.getValue(sid).joined) }
        return results
    }

    /** 새 재조회를 일으키는 요청 하나를 센다. Redis에 닿지 않으면 넘은 것으로 본다(호출을 늘리는 쪽으로 틀리지 않게). */
    private fun overCap(clientId: String): Boolean =
        try {
            !cap.tryAcquire(clientId)
        } catch (e: RuntimeException) {
            true
        }

    private fun count(supplierId: SupplierId, budgetClass: BudgetClass, outcome: RefetchOutcome, joined: Boolean = false) {
        meters.counter(
            "metasearchlayer_detail_refetch_total",
            "sid", supplierId.value, "class", budgetClass.name, "outcome", outcome.name, "joined", joined.toString(),
        ).increment()
    }

    private fun read(property: PropertyInfo, stay: StayQuery): Map<SupplierId, SupplierStay> =
        try {
            store.get(property.id, stay, property.suppliers)
        } catch (e: RuntimeException) {
            throw StoreUnavailable(e)
        }

    /** 저장값이 없는 공급사는 뺀다. 재조회 결과가 없는 공급사는 NOT_NEEDED. */
    private fun build(property: PropertyInfo, stored: Map<SupplierId, SupplierStay>, results: Map<SupplierId, RefetchResult>): DetailView =
        DetailView(
            property,
            stored.values.sortedBy { it.supplierId.value }
                .map { SupplierDetail(it, results[it.supplierId]?.outcome ?: RefetchOutcome.NOT_NEEDED) },
        )

    private companion object {
        const val FAST_BOUND_MS = 300L
    }
}
