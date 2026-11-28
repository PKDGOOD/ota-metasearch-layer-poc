package io.github.pkdgood.metasearchlayer.core.seed

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate

class SeedPricingTest {
    private val s1 = SupplierId("S1")
    private val s2 = SupplierId("S2")
    private val catalog = SeedCatalog(
        SeedConfig(seed = 11, properties = 600, suppliers = listOf(SupplierSeed(s1, 1.0), SupplierSeed(s2, 1.0))),
    )
    private val pricing = SeedPricing(catalog)
    private val start = LocalDate.of(2027, 1, 4) // 월요일
    private val options = (0 until 100).flatMap { catalog.rooms(PropertyId("p%06d".format(it))) }.flatMap { it.options }

    @Test
    fun `같은 입력이면 같은 1박 기본가가 나온다`() {
        val option = options.first().optionId

        assertThat(pricing.nightlyBase(s1, option, start)).isEqualTo(pricing.nightlyBase(s1, option, start))
    }

    @Test
    fun `1박 기본가는 기준값에 요일과 날짜별 ±15%를 곱한 범위 안에 있다`() {
        for (option in options.take(200)) {
            for (offset in 0L until 14) {
                val date = start.plusDays(offset)
                val weekend = date.dayOfWeek == DayOfWeek.FRIDAY || date.dayOfWeek == DayOfWeek.SATURDAY
                val center = option.referenceMinor * (if (weekend) 1.2 else 1.0)

                val price = pricing.nightlyBase(s1, option.optionId, date)

                assertThat(price.toDouble()).isBetween(center * 0.85 - 10, center * 1.15 + 10)
            }
        }
    }

    @Test
    fun `금요일과 토요일은 평일보다 평균 20퍼센트쯤 비싸다`() {
        val ratio = { days: List<DayOfWeek> ->
            options.take(300).sumOf { o ->
                (0L until 28).map { start.plusDays(it) }.filter { it.dayOfWeek in days }
                    .sumOf { pricing.nightlyBase(s1, o.optionId, it).toDouble() / o.referenceMinor }
            } / (300 * 28 * days.size / 7.0)
        }

        val weekend = ratio(listOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY))
        val weekday = ratio(listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY))
        assertThat(weekend / weekday).isBetween(1.15, 1.25)
    }

    @Test
    fun `기준값은 3만원에서 40만원 사이다`() {
        assertThat(options).allMatch { it.referenceMinor in 30_000L..400_000L }
    }

    @Test
    fun `같은 옵션도 공급사마다 날짜별 값이 독립적으로 다르다`() {
        val samples = options.take(300).flatMap { o -> (0L until 7).map { o to start.plusDays(it) } }

        val differing = samples.count { (o, d) -> pricing.nightlyBase(s1, o.optionId, d) != pricing.nightlyBase(s2, o.optionId, d) }

        assertThat(differing.toDouble() / samples.size).isGreaterThan(0.9)
        val noise = { s: SupplierId, o: OptionSeed, d: LocalDate ->
            val weekday = if (d.dayOfWeek == DayOfWeek.FRIDAY || d.dayOfWeek == DayOfWeek.SATURDAY) 1.2 else 1.0
            pricing.nightlyBase(s, o.optionId, d) / (o.referenceMinor * weekday)
        }
        val noiseS1 = samples.map { (o, d) -> noise(s1, o, d) }
        val noiseS2 = samples.map { (o, d) -> noise(s2, o, d) }
        assertThat(correlation(noiseS1, noiseS2)).isBetween(-0.15, 0.15)
    }

    @Test
    fun `없는 옵션의 기본가를 물으면 거절한다`() {
        assertThatThrownBy { pricing.nightlyBase(s1, OptionId("p000001-r99-o01"), start) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `처음 재고는 85퍼센트쯤이 있음이다`() {
        val rooms = (0 until 200).flatMap { catalog.rooms(PropertyId("p%06d".format(it))) }
        val all = rooms.flatMap { r -> (0L until 10).map { r.roomTypeId to start.plusDays(it) } }

        val ratio = all.count { (r, d) -> pricing.initialStock(s1, r, d) }.toDouble() / all.size

        assertThat(ratio).isBetween(0.83, 0.87)
    }

    @Test
    fun `재고는 공급사마다 독립이다`() {
        val rooms = (0 until 200).flatMap { catalog.rooms(PropertyId("p%06d".format(it))) }
        val all = rooms.flatMap { r -> (0L until 10).map { r.roomTypeId to start.plusDays(it) } }

        val both = all.count { (r, d) -> pricing.initialStock(s1, r, d) && pricing.initialStock(s2, r, d) }.toDouble() / all.size

        assertThat(both).isBetween(0.85 * 0.85 - 0.03, 0.85 * 0.85 + 0.03)
    }

    @Test
    fun `인기 가중치는 순위가 앞일수록 크고 0위가 1이다`() {
        val weights = (0 until 100).map { SeedPricing.popularityWeight(it) }

        assertThat(weights.first()).isEqualTo(1.0)
        assertThat(weights.zipWithNext()).allMatch { (a, b) -> a > b }
        assertThat(weights).allMatch { it > 0.0 && it <= 1.0 }
    }

    @Test
    fun `skew가 커질수록 앞 순위와 뒤 순위의 변경률 차이가 커지고 0이면 같다`() {
        val ratio = { skew: Double -> SeedPricing.changeRatePerHour(0.05, 0, skew) / SeedPricing.changeRatePerHour(0.05, 100, skew) }

        assertThat(ratio(0.0)).isEqualTo(1.0)
        assertThat(ratio(1.0)).isGreaterThan(1.0)
        assertThat(ratio(2.0)).isGreaterThan(ratio(1.0))
        assertThat(SeedPricing.changeRatePerHour(0.05, 0, 1.0)).isEqualTo(0.05)
    }

    @Test
    fun `변경 간격은 평균 1인 지수 분포를 따른다`() {
        val unit = pricing.priceUnitKey(s1, options.first().optionId, start)
        val gaps = (0L until 20_000).map { pricing.changeGap(unit, it) }

        assertThat(gaps.average()).isBetween(0.97, 1.03)
        assertThat(gaps).allMatch { it >= 0.0 }
        // 지수 분포의 중앙값은 ln 2
        assertThat(gaps.sorted()[gaps.size / 2]).isBetween(0.66, 0.72)
    }

    @Test
    fun `가격 변경 배율은 0점85에서 1점15 사이이고 같은 입력이면 같다`() {
        val unit = pricing.priceUnitKey(s1, options.first().optionId, start)
        val factors = (0L until 5_000).map { pricing.priceFactor(unit, it) }

        assertThat(factors).allMatch { it in 0.85..1.15 }
        assertThat(factors.average()).isBetween(0.99, 1.01)
        assertThat(pricing.priceFactor(unit, 3)).isEqualTo(pricing.priceFactor(unit, 3))
    }

    @Test
    fun `단위 식별 번호는 공급사, 대상, 날짜가 다르면 다르다`() {
        val room = RoomTypeId("p000001-r01")
        val option = options.first().optionId

        assertThat(pricing.stockUnitKey(s1, room, start)).isNotEqualTo(pricing.stockUnitKey(s2, room, start))
        assertThat(pricing.stockUnitKey(s1, room, start)).isNotEqualTo(pricing.stockUnitKey(s1, room, start.plusDays(1)))
        assertThat(pricing.priceUnitKey(s1, option, start)).isNotEqualTo(pricing.priceUnitKey(s2, option, start))
    }

    private fun correlation(a: List<Double>, b: List<Double>): Double {
        val ma = a.average()
        val mb = b.average()
        val cov = a.indices.sumOf { (a[it] - ma) * (b[it] - mb) }
        return cov / Math.sqrt(a.sumOf { (it - ma) * (it - ma) } * b.sumOf { (it - mb) * (it - mb) })
    }
}
