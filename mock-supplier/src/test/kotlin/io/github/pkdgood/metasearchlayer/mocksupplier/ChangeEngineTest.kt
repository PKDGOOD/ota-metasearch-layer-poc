package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.OptionSeed
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedConfig
import io.github.pkdgood.metasearchlayer.core.seed.SeedPricing
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.ChangingUnitValues
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.PriceEngine
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.Random

class ChangeEngineTest {
    private val s1 = SupplierId("S1")
    private val config = SeedConfig(seed = 21, properties = 2000, regions = 4)
    private val catalog = SeedCatalog(config)
    private val pricing = SeedPricing(catalog)
    private val start = 1_800_000_000_000L
    private val hour = 3_600_000L
    private val day = LocalDate.of(2027, 3, 1)

    private fun values(rate: Double = 2.0, skew: Double = 1.0) =
        ChangingUnitValues(catalog, pricing, mapOf(s1 to rate), skew, start)

    private fun optionsOf(n: Int): List<OptionSeed> =
        catalog.rooms(PropertyId("p%06d".format(n))).flatMap { it.options }

    @Test
    fun `변경 전에는 처음 값이고 버전은 시작 시각이다`() {
        val v = values()
        val option = optionsOf(5).first()

        val price = v.nightly(s1, option.optionId, day, start)
        val stock = v.stock(s1, option.roomTypeId, day, start)

        assertThat(price.value).isEqualTo(pricing.nightlyBase(s1, option.optionId, day))
        assertThat(price.version).isEqualTo(start)
        assertThat(stock.value).isEqualTo(pricing.initialStock(s1, option.roomTypeId, day))
        assertThat(stock.version).isEqualTo(start)
    }

    @Test
    fun `조회 순서를 바꿔도 같은 시드면 같은 변경 이력이 나온다`() {
        val ascending = values()
        val shuffled = values()
        val targets = (0 until 40).flatMap { n -> optionsOf(n).map { it to day.plusDays((n % 5).toLong()) } }
        val times = (1..30).map { start + it * hour }

        for (t in times) for ((o, d) in targets) ascending.nightly(s1, o.optionId, d, t)
        val random = Random(1)
        val queries = targets.flatMap { target -> times.map { target to it } }.shuffled(random)
        for ((target, t) in queries) shuffled.nightly(s1, target.first.optionId, target.second, t)
        val end = times.last()

        for ((o, d) in targets) {
            assertThat(shuffled.priceHistory(s1, o.optionId, d, end)).isEqualTo(ascending.priceHistory(s1, o.optionId, d, end))
        }
        assertThat(targets.sumOf { (o, d) -> ascending.priceHistory(s1, o.optionId, d, end).size }).isGreaterThan(targets.size * 2)
    }

    @Test
    fun `이력이 한 번에 만들어지든 나눠서 만들어지든 같다`() {
        val once = values()
        val stepwise = values()
        val option = optionsOf(3).first()

        for (h in 1..48) stepwise.stock(s1, option.roomTypeId, day, start + h * hour)

        assertThat(stepwise.stockHistory(s1, option.roomTypeId, day, start + 48 * hour))
            .isEqualTo(once.stockHistory(s1, option.roomTypeId, day, start + 48 * hour))
    }

    @Test
    fun `과거 시각을 물으면 그 시각의 이력 항목과 일치한다`() {
        val v = values(skew = 0.0)
        val option = optionsOf(7).first()
        val end = start + 72 * hour
        val history = v.priceHistory(s1, option.optionId, day, end)

        for (minute in 0..(72 * 60) step 17) {
            val t = start + minute * 60_000L
            val expected = history.last { it.atMs <= t }
            val actual = v.nightly(s1, option.optionId, day, t)
            assertThat(actual.value).isEqualTo(expected.value)
            assertThat(actual.version).isEqualTo(expected.atMs)
        }
        assertThat(history.size).isGreaterThan(3)
    }

    @Test
    fun `이력의 시각은 시작 이후이고 앞에서 뒤로 늘어난다`() {
        val v = values()
        val option = optionsOf(8).first()

        val times = v.priceHistory(s1, option.optionId, day, start + 200 * hour).map { it.atMs }

        assertThat(times.first()).isEqualTo(start)
        assertThat(times.zipWithNext()).allMatch { (a, b) -> b >= a }
    }

    @Test
    fun `가격은 변경마다 직전 값의 0점85에서 1점15배가 되고 재고는 뒤바뀐다`() {
        val v = values(rate = 4.0)
        val option = optionsOf(9).first()
        val end = start + 100 * hour

        val prices = v.priceHistory(s1, option.optionId, day, end).map { it.value }
        val stocks = v.stockHistory(s1, option.roomTypeId, day, end).map { it.value }

        assertThat(prices.size).isGreaterThan(20)
        assertThat(prices.zipWithNext()).allMatch { (a, b) -> b.toDouble() / a in 0.849..1.151 }
        assertThat(stocks.zipWithNext()).allMatch { (a, b) -> a + b == 1L }
    }

    @Test
    fun `시간당 변경률이 클수록 변경이 많고 포아송 평균에 가깝다`() {
        val v = values(rate = 1.0, skew = 0.0)
        val units = (0 until 200).map { n -> optionsOf(n).first() to day.plusDays((n % 7).toLong()) }
        val end = start + 100 * hour

        val changes = units.sumOf { (o, d) -> v.priceHistory(s1, o.optionId, d, end).size - 1 }

        // 단위 200개 x 시간당 1 x 100시간 = 20000
        assertThat(changes.toDouble()).isBetween(19_000.0, 21_000.0)
    }

    @Test
    fun `skew가 있으면 추천 순위가 앞선 숙소의 단위가 더 자주 변한다`() {
        val v = values(rate = 1.0, skew = 1.0)
        val region = catalog.regions().maxBy { catalog.propertiesInRegion(it).size }
        val ranked = catalog.propertiesInRegion(region)
        val top = ranked.take(20)
        val bottom = ranked.takeLast(20)
        val end = start + 100 * hour
        val count = { list: List<io.github.pkdgood.metasearchlayer.core.model.PropertyInfo> ->
            list.sumOf { p ->
                val o = catalog.rooms(p.id).first().options.first()
                v.priceHistory(s1, o.optionId, day, end).size - 1
            }
        }

        assertThat(count(top)).isGreaterThan(count(bottom) * 3)
    }

    @Test
    fun `skew가 0이면 순위와 무관하게 비슷하게 변한다`() {
        val v = values(rate = 1.0, skew = 0.0)
        val ranked = catalog.propertiesInRegion(catalog.regions().maxBy { catalog.propertiesInRegion(it).size })
        val end = start + 100 * hour
        val count = { list: List<io.github.pkdgood.metasearchlayer.core.model.PropertyInfo> ->
            list.sumOf { p -> v.priceHistory(s1, catalog.rooms(p.id).first().options.first().optionId, day, end).size - 1 }
        }

        val top = count(ranked.take(40)).toDouble()
        val bottom = count(ranked.takeLast(40)).toDouble()

        assertThat(top / bottom).isBetween(0.85, 1.18)
    }

    @Test
    fun `변경률 배율을 바꾸면 그 시각부터만 달라지고 조회 순서와 무관하다`() {
        val a = values(rate = 1.0, skew = 0.0)
        val b = values(rate = 1.0, skew = 0.0)
        val option = optionsOf(11).first()
        val switch = start + 50 * hour
        a.setChangeRateMultiplier(s1, switch, 0.0)
        b.setChangeRateMultiplier(s1, switch, 0.0)

        a.nightly(s1, option.optionId, day, start + 100 * hour) // 먼 시각을 먼저 물은 쪽
        val historyA = a.priceHistory(s1, option.optionId, day, start + 100 * hour)
        b.nightly(s1, option.optionId, day, start + 10 * hour)
        val historyB = b.priceHistory(s1, option.optionId, day, start + 100 * hour)

        assertThat(historyB).isEqualTo(historyA)
        assertThat(historyA.map { it.atMs }).allMatch { it <= switch }
        assertThat(historyA.size).isGreaterThan(10)
    }

    @Test
    fun `변경률 배율을 2로 올리면 그 뒤의 변경이 두 배쯤 된다`() {
        val v = values(rate = 1.0, skew = 0.0)
        v.setChangeRateMultiplier(s1, start + 100 * hour, 2.0)
        val units = (0 until 100).map { n -> optionsOf(n).first() to day.plusDays((n % 7).toLong()) }

        val changes = units.flatMap { (o, d) -> v.priceHistory(s1, o.optionId, d, start + 200 * hour).drop(1) }
        val before = changes.count { it.atMs <= start + 100 * hour }
        val after = changes.count { it.atMs > start + 100 * hour }

        assertThat(after.toDouble() / before).isBetween(1.8, 2.2)
    }

    @Test
    fun `reset하면 이력이 비고 새 시작 시각에서 시드부터 다시 시작한다`() {
        val v = values(rate = 4.0)
        val option = optionsOf(2).first()
        val before = v.priceHistory(s1, option.optionId, day, start + 50 * hour)

        v.reset(start + 1000 * hour)
        val after = v.priceHistory(s1, option.optionId, day, start + 1000 * hour)

        assertThat(before.size).isGreaterThan(1)
        assertThat(after).hasSize(1)
        assertThat(after.single().atMs).isEqualTo(start + 1000 * hour)
        assertThat(v.startMs).isEqualTo(start + 1000 * hour)
    }

    @Test
    fun `변경 수 집계는 구간 안의 변경만 세고 조회된 단위만 단위 수에 든다`() {
        val v = values(rate = 1.0, skew = 0.0)
        val options = (0 until 10).map { optionsOf(it).first() }
        options.forEach { v.nightly(s1, it.optionId, day, start) }

        val (units, changes) = v.countChanges(s1, start + 10 * hour, start + 20 * hour)
        val expected = options.sumOf { o -> v.priceHistory(s1, o.optionId, day, start + 20 * hour).drop(1).count { it.atMs in (start + 10 * hour + 1)..(start + 20 * hour) } }

        assertThat(units).isEqualTo(10)
        assertThat(changes).isEqualTo(expected)
        assertThat(changes).isGreaterThan(30)
    }

    @Test
    fun `조합의 버전은 그 조합에 관여한 단위들의 가장 늦은 변경 시각이다`() {
        val v = values(rate = 0.5, skew = 0.0)
        val engine = PriceEngine(catalog, pricing, v)
        val option = optionsOf(13).first()
        val stay = StayQuery(day, 3, Occupancy(2, 0))
        val at = start + 100 * hour

        val quote = engine.optionQuote(s1, option, RateType("A"), stay, at)

        val dates = (0L until 3).map { day.plusDays(it) }
        val latest = dates.flatMap {
            v.priceHistory(s1, option.optionId, it, at) + v.stockHistory(s1, option.roomTypeId, it, at)
        }.maxOf { entry -> entry.atMs }
        assertThat(quote.version).isEqualTo(latest)
        assertThat(latest).isGreaterThan(start)
    }

    @Test
    fun `연박의 재고는 구간의 모든 날짜에 재고가 있을 때만 있다`() {
        val v = values(rate = 0.0)
        val engine = PriceEngine(catalog, pricing, v)
        val option = optionsOf(15).first { it.capacity >= 2 && it.losRule == null }
        val stay = StayQuery(day, 4, Occupancy(2, 0))
        val soldOutDate = (0L until 4).map { day.plusDays(it) }
        val stocks = soldOutDate.map { pricing.initialStock(s1, option.roomTypeId, it) }

        val quote = engine.optionQuote(s1, option, RateType("A"), stay, start)

        assertThat(quote.available).isEqualTo(stocks.all { it })
    }

    @Test
    fun `어느 날 하나라도 재고가 없는 객실은 연박으로 팔 수 없다`() {
        val v = values(rate = 0.0)
        val engine = PriceEngine(catalog, pricing, v)
        val found = (0 until 300).firstNotNullOf { n ->
            optionsOf(n).firstNotNullOfOrNull { option ->
                val flags = (0L until 3).map { pricing.initialStock(s1, option.roomTypeId, day.plusDays(it)) }
                if (flags.any { it } && flags.any { !it } && option.losRule == null) option else null
            }
        }

        val partial = engine.optionQuote(s1, found, RateType("A"), StayQuery(day, 3, Occupancy(2, 0)), start)

        assertThat(partial.available).isFalse()
        assertThat(partial.total).isNull()
    }
}
