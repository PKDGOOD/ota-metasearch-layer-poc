package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedPricing
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.ChangingUnitValues

class RatesApiTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    @Autowired lateinit var pricing: SeedPricing

    @Autowired lateinit var mapper: JsonMapper

    @Autowired lateinit var units: ChangingUnitValues

    private val s1 = SupplierId("S1")
    private val checkin = LocalDate.of(2027, 1, 10)

    private fun hotel(n: Int) = catalog.toSupplier(s1, PropertyId("p%06d".format(n)))!!

    private fun rates(hotels: List<String>, nights: Int = 2, adults: Int = 2, children: Int = 0, rateType: String = "A"): JsonNode {
        val ids = hotels.joinToString(",") { "\"$it\"" }
        val reply = postA("/a/S1/rates", """{"hotelIds":[$ids],"checkIn":"$checkin","nights":$nights,"adults":$adults,"children":$children,"rateType":"$rateType"}""")
        assertThat(reply.status).isEqualTo(200)
        return mapper.readTree(reply.body)
    }

    @Test
    fun `팔 수 있는 옵션마다 항목 하나가 평면으로 오고 금액이 시드 가격과 같다`() {
        val propertyId = PropertyId("p000004")
        val stay = StayQuery(checkin, 2, Occupancy(2, 0))

        val results = rates(listOf(hotel(4)))["results"]

        val sellable = results.filter { it["available"].asBoolean() }
        assertThat(sellable).isNotEmpty()
        for (item in sellable) {
            assertThat(item["hotelId"].asString()).isEqualTo(hotel(4))
            assertThat(item["currency"].asString()).isEqualTo("KRW")
            val (_, optionId) = catalog.toServiceOption(s1, io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef(hotel(4), item["roomId"].asString(), item["rateId"].asString()))!!
            val option = catalog.option(optionId)!!
            assertThat(option.roomTypeId.value).startsWith(propertyId.value)
            val expected = pricing.stayTotal(s1, optionId, RateType("A"), stay) { pricing.nightlyBase(s1, optionId, it) }
            assertThat(item["total"].asLong()).isEqualTo(expected)
            assertThat(item["version"].asLong()).isEqualTo(testStartMs)
        }
    }

    @Test
    fun `같은 숙소의 항목은 팔 수 없게 된 옵션의 변경까지 담은 같은 버전을 갖는다`() {
        clock.set(testStartMs + 800 * 3_600_000L)
        val nights = 2
        val dates = (0L until nights).map { checkin.plusDays(it) }
        fun latest(options: List<io.github.pkdgood.metasearchlayer.core.seed.OptionSeed>) = options.maxOf { o ->
            dates.maxOf { d ->
                maxOf(
                    units.priceHistory(s1, o.optionId, d, clock.millis()).maxOf { it.atMs },
                    units.stockHistory(s1, o.roomTypeId, d, clock.millis()).maxOf { it.atMs },
                )
            }
        }
        // 팔 수 있는 옵션만의 최신 변경 시각보다 숙소 전체의 것이 늦은 숙소를 찾는다(옵션 버전을 실으면 틀리는 경우)
        val target = (1..300).map { PropertyId("p%06d".format(it)) }.firstNotNullOfOrNull { id ->
            val options = catalog.rooms(id).flatMap { it.options }
            val reply = rates(listOf(catalog.toSupplier(s1, id)!!), nights)["results"].filter { it["available"].asBoolean() }
            val soldOut = options.filter { o -> reply.none { r -> catalog.toSupplierOption(s1, o.optionId)!!.rateId == r["rateId"].asString() } }
            val sellable = options - soldOut.toSet()
            if (sellable.size >= 2 && soldOut.isNotEmpty() && latest(soldOut) > latest(sellable)) id to options else null
        }
        assertThat(target).describedAs("조건에 맞는 숙소").isNotNull()
        val (id, options) = target!!

        val items = rates(listOf(catalog.toSupplier(s1, id)!!), nights)["results"].filter { it["available"].asBoolean() }

        assertThat(items.map { it["version"].asLong() }.distinct()).containsExactly(latest(options))
    }

    @Test
    fun `팔 수 있는 옵션이 하나도 없는 숙소는 available false 항목 하나로 명시한다`() {
        // 정원은 최대 6이라 성인 7명이면 어느 옵션도 팔 수 없다
        val results = rates(listOf(hotel(4)), adults = 7)["results"]

        assertThat(results).hasSize(1)
        assertThat(results[0]["available"].asBoolean()).isFalse()
        assertThat(results[0]["hotelId"].asString()).isEqualTo(hotel(4))
        assertThat(results[0].has("roomId")).isFalse()
        assertThat(results[0].has("rateId")).isFalse()
        assertThat(results[0].has("total")).isFalse()
        assertThat(results[0]["version"].asLong()).isPositive()
    }

    @Test
    fun `공급사가 모르는 숙소 ID는 응답에서 빠진다`() {
        val results = rates(listOf(hotel(4), "s1-h-123456789", "garbage"))["results"]

        assertThat(results.toList().map { it["hotelId"].asString() }.toSet()).isEqualTo(setOf(hotel(4)))
    }

    @Test
    fun `요금 유형 B는 A와 다른 금액이다`() {
        val a = rates(listOf(hotel(4)), rateType = "A")["results"].filter { it["available"].asBoolean() }
        val b = rates(listOf(hotel(4)), rateType = "B")["results"].filter { it["available"].asBoolean() }

        assertThat(b.map { it["rateId"].asString() }).isEqualTo(a.map { it["rateId"].asString() })
        assertThat(b.map { it["total"].asLong() }).isNotEqualTo(a.map { it["total"].asLong() })
    }

    @Test
    fun `여러 숙소를 한 번에 물으면 숙소마다 항목이 온다`() {
        val hotels = listOf(hotel(1), hotel(2), hotel(3))

        val results = rates(hotels)["results"]

        assertThat(results.toList().map { it["hotelId"].asString() }.toSet()).isEqualTo(hotels.toSet())
    }
}
