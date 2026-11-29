package io.github.pkdgood.metasearchlayer.app.partner

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.http.HttpStatus
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 서버 간 조회(06 문서 5절). 저장소만 읽고 공급사를 부르지 않는다.
 * 저장소 읽기는 [executor]에서 하고 시한까지만 기다린다. 시한을 넘기면 읽기를 기다리지 않고 모두 가격 없음으로 답한다.
 */
class PartnerService(
    private val catalog: Catalog,
    private val priceStore: PriceStore,
    private val executor: Executor,
    private val props: PartnerProperties,
    meters: MeterRegistry,
) {
    private val pricedItems = meters.counter("metasearchlayer.partner.items", "priced", "true")
    private val unpricedItems = meters.counter("metasearchlayer.partner.items", "priced", "false")
    private val deadlineMissed = meters.counter("metasearchlayer.partner.deadline.missed")

    /** 요청 순서대로, 요청한 숙소 수만큼 돌려준다. 저장소가 예외로 실패하면 503이다. */
    fun availability(propertyIds: List<PropertyId>, stay: StayQuery): List<PartnerItem> {
        val known = propertyIds.mapNotNull { catalog.property(it) }
        val stays = readWithinDeadline(known, stay)
        val items = propertyIds.map { id -> PartnerItem(id.value, stays?.get(id)?.let(::pick)) }
        val priced = items.count { it.price != null }
        pricedItems.increment(priced.toDouble())
        unpricedItems.increment((items.size - priced).toDouble())
        return items
    }

    /** 시한을 넘기면 null */
    private fun readWithinDeadline(known: List<PropertyInfo>, stay: StayQuery): Map<PropertyId, Map<SupplierId, SupplierStay>>? {
        if (known.isEmpty()) return emptyMap()
        val suppliers = known.associate { it.id to it.suppliers }
        val task = FutureTask {
            BrowseMarker.during("partner") { priceStore.getMany(known.map { it.id }, stay) { suppliers.getValue(it) } }
        }
        try {
            executor.execute(task)
            return task.get(props.deadlineMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            task.cancel(true)
        } catch (e: RejectedExecutionException) {
            task.cancel(true)
        } catch (e: ExecutionException) {
            throw PartnerApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORE_UNAVAILABLE", "가격 저장소에 닿지 않는다")
        }
        deadlineMissed.increment()
        return null
    }

    /** 리스트(06 문서 1절 3항)와 같은 규칙. 가장 싼 옵션, 금액이 같으면 supplierId가 사전순으로 앞선 것. */
    private fun pick(stays: Map<SupplierId, SupplierStay>): PartnerPrice? =
        stays.values
            .mapNotNull { s -> s.cheapest?.let { s to it } }
            .minWithOrNull(compareBy({ it.second.totalMinor }, { it.first.supplierId.value }))
            ?.let { (s, option) ->
                PartnerPrice(s.supplierId.value, option.totalMinor, option.currency, s.confirmedAt.toEpochMilli())
            }
}
