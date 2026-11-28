package io.github.pkdgood.metasearchlayer.core.supplier

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import java.time.Duration
import java.time.Instant

/**
 * 공급사 어댑터(02 문서). 구현은 app.adapter.<방언>에 두고, 부르는 것은 app.gateway뿐이다(구조 규칙 R3).
 * 지켜야 할 규칙 A1 ~ A10은 02 문서에 있다. 잘못된 인자 말고는 예외를 밖으로 던지지 않는다.
 */
interface SupplierAdapter {
    val supplierId: SupplierId
    val capabilities: Capabilities

    /** 조합 하나, 요금 유형 하나에 대해 숙소 묶음의 가격과 재고를 묻는다. */
    fun fetchRates(request: RateRequest): AdapterResult<List<Observation>>

    /** 옵션 하나의 지금 가격과 재고를 확인한다. */
    fun priceCheck(request: PriceCheckRequest): AdapterResult<PriceCheck>
}

data class RateRequest(
    val stay: StayQuery,
    /** 크기는 capabilities.batchSize 이하. 넘으면 어댑터가 IllegalArgumentException */
    val propertyIds: List<PropertyId>,
    /** capabilities.rateTypes 중 하나 */
    val rateType: RateType,
    /** 관측에 그대로 실어 준다 */
    val source: ObservationSource,
    val timeout: Duration,
)

data class PriceCheckRequest(
    val propertyId: PropertyId,
    val roomTypeId: RoomTypeId,
    val optionId: OptionId,
    val rateType: RateType,
    val stay: StayQuery,
    val timeout: Duration,
)

data class PriceCheck(
    val state: StockState,
    /** SOLD_OUT이면 null */
    val totalMinor: Long?,
    val currency: String?,
    val version: Long,
    /** 이 시각까지 같은 값이 유효하다고 공급사가 보장. 보장이 없으면 null */
    val validUntil: Instant?,
    val requestedAt: Instant,
)
