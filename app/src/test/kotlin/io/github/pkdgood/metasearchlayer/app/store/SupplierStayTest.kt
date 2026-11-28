package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class SupplierStayTest {
    private val a = RateType("A")
    private val b = RateType("B")

    private fun option(rateType: RateType, id: String, total: Long) =
        OptionPrice(RoomTypeId("p000001-r01"), OptionId("p000001-r01-$id"), rateType, total, "KRW", 1L)

    private fun available(rateType: RateType, requestedAtMs: Long, vararg options: OptionPrice) =
        RateTypeStay(StockState.AVAILABLE, 1L, Instant.ofEpochMilli(requestedAtMs), options.toList())

    private fun soldOut(requestedAtMs: Long) =
        RateTypeStay(StockState.SOLD_OUT, 1L, Instant.ofEpochMilli(requestedAtMs), emptyList())

    @Test
    fun `요금 유형 중 하나라도 팔 수 있으면 available이고 가장 싼 옵션을 고른다`() {
        val stay = SupplierStay(
            SupplierId("S1"),
            mapOf(
                a to available(a, 1_000, option(a, "o01", 200_000), option(a, "o02", 150_000)),
                b to available(b, 2_000, option(b, "o01", 170_000)),
            ),
        )

        assertThat(stay.available).isTrue()
        assertThat(stay.cheapest).isEqualTo(option(a, "o02", 150_000))
    }

    @Test
    fun `품절인 요금 유형의 옵션은 가장 싼 옵션 후보에서 빠진다`() {
        val stale = RateTypeStay(StockState.SOLD_OUT, 1L, Instant.ofEpochMilli(1_000), listOf(option(b, "o01", 1_000)))
        val stay = SupplierStay(SupplierId("S1"), mapOf(a to available(a, 1_000, option(a, "o01", 90_000)), b to stale))

        assertThat(stay.cheapest).isEqualTo(option(a, "o01", 90_000))
    }

    @Test
    fun `모든 요금 유형이 품절이면 available이 아니고 가장 싼 옵션이 없다`() {
        val stay = SupplierStay(SupplierId("S1"), mapOf(a to soldOut(1_000), b to soldOut(2_000)))

        assertThat(stay.available).isFalse()
        assertThat(stay.cheapest).isNull()
    }

    @Test
    fun `confirmedAt은 요금 유형별 requestedAt 중 가장 이른 것이다`() {
        val stay = SupplierStay(SupplierId("S1"), mapOf(a to soldOut(5_000), b to available(b, 3_000, option(b, "o01", 1L))))

        assertThat(stay.confirmedAt).isEqualTo(Instant.ofEpochMilli(3_000))
    }

    @Test
    fun `요금 유형이 하나만 저장돼 있어도 그것만으로 답한다`() {
        val stay = SupplierStay(SupplierId("S1"), mapOf(b to available(b, 4_000, option(b, "o01", 120_000))))

        assertThat(stay.available).isTrue()
        assertThat(stay.cheapest?.totalMinor).isEqualTo(120_000)
        assertThat(stay.confirmedAt).isEqualTo(Instant.ofEpochMilli(4_000))
    }
}
