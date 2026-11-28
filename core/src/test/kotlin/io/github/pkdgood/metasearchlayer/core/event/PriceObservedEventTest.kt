package io.github.pkdgood.metasearchlayer.core.event

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class PriceObservedEventTest {
    private val stay = StayQuery(LocalDate.of(2027, 1, 10), 2, Occupancy(2, 0))
    private val requestedAt = Instant.ofEpochMilli(1_795_889_123_456)

    private val available = Observation(
        supplierId = SupplierId("S1"),
        propertyId = PropertyId("p000123"),
        stay = stay,
        rateType = RateType("B"),
        state = StockState.AVAILABLE,
        options = listOf(
            OptionPrice(RoomTypeId("p000123-r02"), OptionId("p000123-r02-o03"), RateType("B"), 184_000, "KRW", 1_795_889_000_000),
            OptionPrice(RoomTypeId("p000123-r01"), OptionId("p000123-r01-o01"), RateType("B"), 152_000, "KRW", 1_795_889_100_000),
        ),
        version = 1_795_889_100_000,
        requestedAt = requestedAt,
        source = ObservationSource.SYNC,
    )

    @Test
    fun `관측을 이벤트로 바꾸면 ID와 열거형이 문자열로, 시각이 epoch 밀리초로 담긴다`() {
        val event = available.toEvent(eventId = "e-1")

        assertThat(event).isEqualTo(
            PriceObservedEvent(
                eventId = "e-1",
                supplierId = "S1",
                propertyId = "p000123",
                stayKey = "2027-01-10:2:2-0",
                rateType = "B",
                state = "AVAILABLE",
                options = listOf(
                    OptionPayload("p000123-r02", "p000123-r02-o03", 184_000, "KRW", 1_795_889_000_000),
                    OptionPayload("p000123-r01", "p000123-r01-o01", 152_000, "KRW", 1_795_889_100_000),
                ),
                version = 1_795_889_100_000,
                requestedAtMs = 1_795_889_123_456,
                source = "SYNC",
            ),
        )
    }

    @Test
    fun `팔 수 있는 관측을 이벤트로 바꿨다가 되돌리면 같은 관측이다`() {
        assertThat(available.toEvent().toObservation()).isEqualTo(available)
    }

    @Test
    fun `품절 관측도 옵션 없이 그대로 되돌아온다`() {
        val soldOut = available.copy(state = StockState.SOLD_OUT, options = emptyList(), source = ObservationSource.CHECKOUT)

        val roundTripped = soldOut.toEvent().toObservation()

        assertThat(roundTripped).isEqualTo(soldOut)
        assertThat(roundTripped.options).isEmpty()
    }

    @Test
    fun `eventId를 주지 않으면 매번 다른 UUID를 만든다`() {
        val first = available.toEvent().eventId
        val second = available.toEvent().eventId

        assertThat(first).isNotEqualTo(second)
        assertThat(first).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }

    @Test
    fun `밀리초보다 작은 시각은 이벤트에서 버려진다`() {
        val withNanos = available.copy(requestedAt = requestedAt.plusNanos(999_999))

        assertThat(withNanos.toEvent().toObservation().requestedAt).isEqualTo(requestedAt)
    }

    @Test
    fun `모르는 상태 값의 이벤트는 IllegalArgumentException으로 거부한다`() {
        val event = available.toEvent().copy(state = "UNKNOWN")

        assertThatThrownBy { event.toObservation() }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `깨진 조합 키의 이벤트는 IllegalArgumentException으로 거부한다`() {
        val event = available.toEvent().copy(stayKey = "2027-01-10:0:2-0")

        assertThatThrownBy { event.toObservation() }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
