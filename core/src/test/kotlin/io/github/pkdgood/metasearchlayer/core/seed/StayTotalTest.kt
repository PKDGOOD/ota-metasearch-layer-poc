package io.github.pkdgood.metasearchlayer.core.seed

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class StayTotalTest {
    private val s1 = SupplierId("S1")
    private val a = RateType("A")
    private val b = RateType("B")
    private val catalog = SeedCatalog(SeedConfig(seed = 3, properties = 800))
    private val pricing = SeedPricing(catalog)
    private val checkin = LocalDate.of(2027, 1, 10)
    private val options = (0 until 300).flatMap { catalog.rooms(PropertyId("p%06d".format(it))) }.flatMap { it.options }
    private val plain = options.first { it.losRule == null && it.capacity >= 4 }
    private val discount = options.first { it.losRule == LosRule.DISCOUNT_FROM_3_NIGHTS && it.capacity >= 4 }
    private val minTwo = options.first { it.losRule == LosRule.MIN_2_NIGHTS && it.capacity >= 4 }

    private fun stay(nights: Int, adults: Int = 2, children: Int = 0) =
        StayQuery(checkin, nights, Occupancy(adults, children))

    private val flat = { _: LocalDate -> 100_000L }

    private fun total(option: OptionSeed, rate: RateType, stay: StayQuery, nightly: (LocalDate) -> Long = flat) =
        pricing.stayTotal(s1, option.optionId, rate, stay, nightly)

    @Test
    fun `총액은 날짜별 1박 값의 합이다`() {
        val byDate = { d: LocalDate -> 100_000L + d.dayOfMonth * 1_000L }

        val result = total(plain, a, stay(3), byDate)

        assertThat(result).isEqualTo(110_000L + 111_000L + 112_000L)
    }

    @Test
    fun `성인 둘까지는 추가 요금이 없다`() {
        assertThat(total(plain, a, stay(2, adults = 1))).isEqualTo(200_000L)
        assertThat(total(plain, a, stay(2, adults = 2))).isEqualTo(200_000L)
    }

    @Test
    fun `성인 셋째부터 1인당 1박 기준값의 15퍼센트를 박수만큼 더한다`() {
        val result = total(plain, a, stay(2, adults = 3, children = 0))!!

        assertThat(result).isEqualTo(Math.round(200_000 + plain.referenceMinor * 0.15 * 2))
    }

    @Test
    fun `아동은 1인당 1박 기준값의 8퍼센트를 박수만큼 더한다`() {
        val result = total(plain, a, stay(3, adults = 2, children = 2))!!

        assertThat(result).isEqualTo(Math.round(300_000 + plain.referenceMinor * 0.08 * 2 * 3))
    }

    @Test
    fun `인원이 정원을 넘으면 판매 불가다`() {
        val over = Occupancy(plain.capacity, 1)

        assertThat(total(plain, a, StayQuery(checkin, 2, over))).isNull()
        val exact = Occupancy(1, plain.capacity - 1)
        assertThat(total(plain, a, StayQuery(checkin, 2, exact))).isNotNull()
    }

    @Test
    fun `3박 이상 할인 규칙은 3박부터 10퍼센트를 뺀다`() {
        assertThat(total(discount, a, stay(2))).isEqualTo(200_000L)
        assertThat(total(discount, a, stay(3))).isEqualTo(270_000L)
        assertThat(total(discount, a, stay(7))).isEqualTo(630_000L)
    }

    @Test
    fun `최소 2박 규칙은 1박 조회를 판매 불가로 하고 2박부터 판다`() {
        assertThat(total(minTwo, a, stay(1))).isNull()
        assertThat(total(minTwo, a, stay(2))).isEqualTo(200_000L)
    }

    @Test
    fun `박수 규칙이 없는 옵션은 1박도 판다`() {
        assertThat(total(plain, a, stay(1))).isEqualTo(100_000L)
    }

    @Test
    fun `요금 유형 B는 A의 총액에 옵션별 값을 곱한다`() {
        val result = total(plain, b, stay(2))!!

        assertThat(result).isEqualTo(Math.round(200_000 * plain.rateBFactor))
        assertThat(result.toDouble() / 200_000).isBetween(0.92, 1.05)
    }

    @Test
    fun `모르는 옵션이나 요금 유형은 판매 불가다`() {
        assertThat(pricing.stayTotal(s1, OptionId("p000001-r99-o01"), a, stay(2), flat)).isNull()
        assertThat(total(plain, RateType("Z"), stay(2))).isNull()
    }

    @Test
    fun `nightly를 따로 주지 않아도 기본가로 총액을 낼 수 있다`() {
        val nightly = { d: LocalDate -> pricing.nightlyBase(s1, plain.optionId, d) }

        val result = total(plain, a, stay(2), nightly)!!

        assertThat(result).isEqualTo(nightly(checkin) + nightly(checkin.plusDays(1)))
    }
}
