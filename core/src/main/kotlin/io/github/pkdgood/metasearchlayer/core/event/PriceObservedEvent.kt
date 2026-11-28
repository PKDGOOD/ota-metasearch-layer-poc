package io.github.pkdgood.metasearchlayer.core.event

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import java.time.Instant
import java.util.UUID

/** 토픽 price-observed의 값. Observation 하나가 이벤트 하나다. 필드를 빼거나 뜻을 바꾸는 것은 인터페이스 명세 변경이다. */
data class PriceObservedEvent(
    /** UUID. 추적용. 중복 판단에는 쓰지 않는다 */
    val eventId: String,
    val supplierId: String,
    val propertyId: String,
    /** StayQuery.key */
    val stayKey: String,
    val rateType: String,
    /** "AVAILABLE" | "SOLD_OUT" */
    val state: String,
    /** SOLD_OUT이면 빈 목록 */
    val options: List<OptionPayload>,
    val version: Long,
    val requestedAtMs: Long,
    /** "SYNC" | "DETAIL" | "CHECKOUT" */
    val source: String,
)

data class OptionPayload(
    val roomTypeId: String,
    val optionId: String,
    val totalMinor: Long,
    val currency: String,
    val version: Long,
)

/** requestedAt은 epoch 밀리초로 줄여 담는다. */
fun Observation.toEvent(eventId: String = UUID.randomUUID().toString()): PriceObservedEvent =
    PriceObservedEvent(
        eventId = eventId,
        supplierId = supplierId.value,
        propertyId = propertyId.value,
        stayKey = stay.key,
        rateType = rateType.value,
        state = state.name,
        options = options.map {
            OptionPayload(
                roomTypeId = it.roomTypeId.value,
                optionId = it.optionId.value,
                totalMinor = it.totalMinor,
                currency = it.currency,
                version = it.version,
            )
        },
        version = version,
        requestedAtMs = requestedAt.toEpochMilli(),
        source = source.name,
    )

/** 옵션의 요금 유형은 이벤트의 rateType이다. 값이 틀리면 IllegalArgumentException. */
fun PriceObservedEvent.toObservation(): Observation {
    val rateType = RateType(rateType)
    return Observation(
        supplierId = SupplierId(supplierId),
        propertyId = PropertyId(propertyId),
        stay = StayQuery.parse(stayKey),
        rateType = rateType,
        state = StockState.valueOf(state),
        options = options.map {
            OptionPrice(
                roomTypeId = RoomTypeId(it.roomTypeId),
                optionId = OptionId(it.optionId),
                rateType = rateType,
                totalMinor = it.totalMinor,
                currency = it.currency,
                version = it.version,
            )
        },
        version = version,
        requestedAt = Instant.ofEpochMilli(requestedAtMs),
        source = ObservationSource.valueOf(source),
    )
}
