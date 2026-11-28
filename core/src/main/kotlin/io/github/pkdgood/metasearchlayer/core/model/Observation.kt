package io.github.pkdgood.metasearchlayer.core.model

import java.time.Instant

enum class StockState { AVAILABLE, SOLD_OUT }

enum class ObservationSource { SYNC, DETAIL, CHECKOUT }

data class OptionPrice(
    val roomTypeId: RoomTypeId,
    val optionId: OptionId,
    val rateType: RateType,
    /** 숙박 전체 금액. 통화 최소 단위 */
    val totalMinor: Long,
    /** ISO 4217. 1단계는 "KRW"만 */
    val currency: String,
    /** 공급사가 준 버전. 없으면 요청을 보낸 시각(epoch 밀리초) */
    val version: Long,
)

/**
 * 공급사가 조합 하나에 대해 숙소 하나에 관해 답한 것. (공급사, 숙소, 조합, 요금 유형) 하나에 대한 것이다.
 * 같은 (공급사, 숙소, 조합, 요금 유형) 안에서 뒤에 일어난 관측의 [version]이 더 크다.
 */
data class Observation(
    val supplierId: SupplierId,
    val propertyId: PropertyId,
    val stay: StayQuery,
    /** 이 관측이 다루는 요금 유형 */
    val rateType: RateType,
    /** 이 요금 유형에서 팔 수 있는 옵션이 하나라도 있으면 AVAILABLE */
    val state: StockState,
    /** SOLD_OUT이면 빈 목록 */
    val options: List<OptionPrice>,
    /** 이 관측 전체의 버전. 규칙은 OptionPrice.version과 같다 */
    val version: Long,
    /** 게이트웨이가 요청을 보낸 시각 */
    val requestedAt: Instant,
    val source: ObservationSource,
)
