package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 상세(06 문서 4절, 09 문서). 저장값을 읽어 응답을 만든다. */
class DefaultDetailService(
    private val catalog: Catalog,
    private val store: PriceStore,
    private val demand: DemandSignals,
) : DetailService {
    override fun detail(propertyId: PropertyId, stay: StayQuery, clientId: String): DetailView {
        val property = catalog.property(propertyId) ?: throw UnknownProperty(propertyId)
        demand.record(clientId, DemandChannel.DETAIL, stay, null, listOf(propertyId))
        return view(property, stay, emptyMap())
    }

    override fun refreshAll(propertyId: PropertyId, stay: StayQuery): DetailView =
        throw UnsupportedOperationException("전체 재조회는 작업 2-15에서 구현한다")

    /** 저장값을 다시 읽어 응답을 만든다. 저장값이 없는 공급사는 뺀다. 결과가 없는 공급사는 NOT_NEEDED. */
    private fun view(property: PropertyInfo, stay: StayQuery, outcomes: Map<SupplierId, RefetchOutcome>): DetailView {
        val stored = try {
            store.get(property.id, stay, property.suppliers)
        } catch (e: RuntimeException) {
            throw StoreUnavailable(e)
        }
        val suppliers = stored.values
            .sortedBy { it.supplierId.value }
            .map { SupplierDetail(it, outcomes[it.supplierId] ?: RefetchOutcome.NOT_NEEDED) }
        return DetailView(property, suppliers)
    }
}
