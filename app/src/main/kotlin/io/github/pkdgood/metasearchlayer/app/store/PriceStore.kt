package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import java.time.Instant

/** 가격 저장소 읽기(05 문서 7절). 공급사를 부르지 않고 Kafka에도 닿지 않는다. */
interface PriceStore {
    /** 숙소 하나, 조합 하나의 공급사별 값. 값이 없는 공급사는 맵에 없다. */
    fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>): Map<SupplierId, SupplierStay>

    /** 숙소 여럿을 한 번에. 파이프라인으로 읽는다. */
    fun getMany(
        propertyIds: List<PropertyId>,
        stay: StayQuery,
        suppliersOf: (PropertyId) -> List<SupplierId>,
    ): Map<PropertyId, Map<SupplierId, SupplierStay>>
}

/** 요금 유형이 여럿인 공급사에서 일부 유형만 저장돼 있으면 있는 것만 담는다. */
data class SupplierStay(
    val supplierId: SupplierId,
    val byRateType: Map<RateType, RateTypeStay>,
) {
    /** 요금 유형 중 하나라도 AVAILABLE이면 true. */
    val available: Boolean
        get() = byRateType.values.any { it.state == StockState.AVAILABLE }

    /** 팔 수 있는 옵션 중 가장 싼 것. 없으면 null. */
    val cheapest: OptionPrice?
        get() = byRateType.values
            .filter { it.state == StockState.AVAILABLE }
            .flatMap { it.options }
            .minByOrNull { it.totalMinor }

    /** 요금 유형별 requestedAt 중 가장 이른 것. */
    val confirmedAt: Instant
        get() = byRateType.values.minOf { it.requestedAt }
}

data class RateTypeStay(
    val state: StockState,
    val version: Long,
    val requestedAt: Instant,
    val options: List<OptionPrice>,
)
