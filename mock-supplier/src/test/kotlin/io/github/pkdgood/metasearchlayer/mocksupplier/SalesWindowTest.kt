package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.ChangingUnitValues
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.SalesWindow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.JsonNode
import java.time.LocalDate

/** 03 문서 9절. 방언 A(S1)와 방언 B(S2)가 함께 있는 프로필로 띄운다. 판매 기간은 기본 180일이다. */
class SalesWindowTest : DialectBTestBase() {
    @Autowired lateinit var units: ChangingUnitValues

    @Autowired lateinit var window: SalesWindow

    private val s1 = SupplierId("S1")
    private val days = 180L

    private fun today(): LocalDate = window.today(clock.millis())

    private fun hotelA() = catalog.toSupplier(s1, PropertyId("p000004"))!!

    private fun ratesA(checkIn: LocalDate, nights: Int = 2) =
        postA("/a/S1/rates", """{"hotelIds":["${hotelA()}"],"checkIn":"$checkIn","nights":$nights,"adults":2,"children":0,"rateType":"A"}""")

    /** 내일 체크인에 팔 수 있는 S1 옵션 하나. 재고는 확률적이라 여러 숙소에서 찾는다 */
    private fun anOptionA(): Triple<String, String, String> {
        for (n in 1..30) {
            val hotel = catalog.toSupplier(s1, PropertyId("p%06d".format(n)))!!
            val results = mapper.readTree(postA("/a/S1/rates", """{"hotelIds":["$hotel"],"checkIn":"${today().plusDays(1)}","nights":2,"adults":2,"children":0,"rateType":"A"}""").body)["results"]
            val item = results.firstOrNull { it["available"].asBoolean() } ?: continue
            return Triple(hotel, item["roomId"].asString(), item["rateId"].asString())
        }
        error("팔 수 있는 옵션이 없음")
    }

    private fun priceCheckA(checkIn: LocalDate): Reply {
        val (hotel, room, rate) = anOptionA()
        return postA(
            "/a/S1/price-check",
            """{"hotelId":"$hotel","roomId":"$room","rateId":"$rate","checkIn":"$checkIn","nights":2,"adults":2,"children":0,"rateType":"A"}""",
        )
    }

    private fun availabilityB(checkIn: LocalDate, nights: Int = 2) =
        availability(arrival = checkIn.toString(), departure = checkIn.plusDays(nights.toLong()).toString())

    private fun truthOption(checkIn: LocalDate): JsonNode {
        val (hotel, room, rate) = anOptionA()
        val reply = get(
            "/admin/truth/option?sid=S1&hotelId=$hotel&roomId=$room&rateId=$rate" +
                "&rateType=A&checkIn=$checkIn&nights=2&adults=2&children=0",
        )
        assertThat(reply.status).isEqualTo(200)
        return mapper.readTree(reply.body)
    }

    /** MD1 */
    @Test
    fun `체크인이 어제면 방언 A는 400, 방언 B는 INVALID_PARAMETER, 가격 확인은 400이다`() {
        val yesterday = today().minusDays(1)

        val rates = ratesA(yesterday)
        val priceCheck = priceCheckA(yesterday)
        val b = availabilityB(yesterday)

        assertThat(rates.status).isEqualTo(400)
        assertThat(rates.body).isEqualTo("""{"error":"BAD_REQUEST"}""")
        assertThat(priceCheck.status).isEqualTo(400)
        assertThat(b.status).isEqualTo(200)
        assertThat(errorCode(b)).isEqualTo("INVALID_PARAMETER")
    }

    @Test
    fun `체크인이 오늘이면 방언 A와 B 모두 판매 기간 안으로 다룬다`() {
        val rates = ratesA(today())
        val b = availabilityB(today())

        assertThat(rates.status).isEqualTo(200)
        assertThat(mapper.readTree(rates.body)["results"].first()["version"].asLong()).isPositive()
        assertThat(b.json["status"].asString()).isEqualTo("ok")
    }

    /** MD2 */
    @Test
    fun `체크인이 오늘 더하기 days면 방언 A는 available false에 version 0이고 방언 B는 빈 hotels다`() {
        val checkIn = today().plusDays(days)

        val rates = mapper.readTree(ratesA(checkIn).body)["results"]
        val priceCheck = mapper.readTree(priceCheckA(checkIn).body)
        val b = availabilityB(checkIn)

        assertThat(rates).hasSize(1)
        assertThat(rates[0]["hotelId"].asString()).isEqualTo(hotelA())
        assertThat(rates[0]["available"].asBoolean()).isFalse()
        assertThat(rates[0]["version"].asLong()).isEqualTo(0)
        assertThat(rates[0].has("total")).isFalse()
        assertThat(priceCheck["available"].asBoolean()).isFalse()
        assertThat(priceCheck["version"].asLong()).isEqualTo(0)
        assertThat(b.json["status"].asString()).isEqualTo("ok")
        assertThat(b.json["data"]["hotels"]).isEmpty()
    }

    @Test
    fun `판매 기간 밖에서도 공급사가 모르는 숙소는 방언 A 응답에서 빠진다`() {
        val checkIn = today().plusDays(days + 30)

        val reply = postA("/a/S1/rates", """{"hotelIds":["s1-h-123456789"],"checkIn":"$checkIn","nights":2,"adults":2,"children":0,"rateType":"A"}""")

        assertThat(mapper.readTree(reply.body)["results"]).isEmpty()
    }

    /** MD3 */
    @Test
    fun `체크인이 오늘 더하기 days 빼기 1이면 3박이 기간을 넘어도 판매 기간 안으로 다룬다`() {
        val checkIn = today().plusDays(days - 1)

        // 품절이어도 기간 안이면 엔진의 버전(0보다 큼)을 준다
        val a = mapper.readTree(ratesA(checkIn, nights = 3).body)["results"]
        // 재고는 날짜마다 85%라 숙소 하나는 품절일 수 있다. 여러 숙소 가운데 하나는 팔린다
        val b = (0 until 10).map { n -> availability(hotel = hotelB(n), arrival = checkIn.toString(), departure = checkIn.plusDays(3).toString()).also { clock.advance(1_000) } }

        assertThat(a.toList().map { it["version"].asLong() }).allMatch { it > 0 }
        assertThat(b.map { it.json["data"]["hotels"].size() }).contains(1)
    }

    /** MD4 */
    @Test
    fun `MD2의 숙박을 정답 API로 물으면 available false에 version 0이다`() {
        val beyond = truthOption(today().plusDays(days))
        val past = truthOption(today().minusDays(1))

        assertThat(beyond["available"].asBoolean()).isFalse()
        assertThat(beyond["version"].asLong()).isEqualTo(0)
        assertThat(past["available"].asBoolean()).isFalse()
        assertThat(past["version"].asLong()).isEqualTo(0)
    }

    @Test
    fun `bookable은 판매 기간 밖의 숙박에 대해 빈 목록이다`() {
        val region = catalog.property(PropertyId("p000004"))!!.regionId.value

        fun bookable(checkIn: LocalDate) =
            mapper.readTree(get("/admin/truth/bookable?region=$region&checkIn=$checkIn&nights=2&adults=2&children=0").body)["propertyIds"]

        assertThat(bookable(today().plusDays(1))).isNotEmpty()
        assertThat(bookable(today().plusDays(days))).isEmpty()
        assertThat(bookable(today().minusDays(1))).isEmpty()
    }

    /** MD5 */
    @Test
    fun `판매 기간 밖을 1만 번 물어도 엔진의 단위 수가 늘지 않는다`() {
        chaos("""{"limitPermits":1000000,"latencyMultiplier":0.0}""")
        val unitsBefore = units.countChanges(SupplierId("S2"), 0, clock.millis()).first
        val beyond = today().plusDays(days)
        val request = { n: Int -> availability(hotel = hotelB(n % 20), arrival = beyond.toString(), departure = beyond.plusDays(2).toString()) }

        repeat(10_000) { request(it) }

        assertThat(units.countChanges(SupplierId("S2"), 0, clock.millis()).first).isEqualTo(unitsBefore)
        assertThat(count("ok")).isGreaterThanOrEqualTo(10_000.0)
    }

    /** MD6 */
    @Test
    fun `고정 시계를 하루 넘기면 전날 오늘 더하기 days였던 체크인이 판매 기간 안으로 들어오고 버전이 0보다 크다`() {
        val checkIn = today().plusDays(days)
        assertThat(mapper.readTree(ratesA(checkIn).body)["results"][0]["version"].asLong()).isEqualTo(0)
        assertThat(availabilityB(checkIn).json["data"]["hotels"]).isEmpty()

        clock.advance(86_400_000)

        assertThat(today()).isEqualTo(checkIn.minusDays(days - 1))
        val a = mapper.readTree(ratesA(checkIn).body)["results"]
        assertThat(a.toList().map { it["version"].asLong() }).allMatch { it > 0 }
        val b = (0 until 10).map { n -> availability(hotel = hotelB(n), arrival = checkIn.toString(), departure = checkIn.plusDays(2).toString()).also { clock.advance(1_000) } }
        assertThat(b.map { it.json["data"]["hotels"].size() }).contains(1)
        assertThat(truthOption(checkIn)["version"].asLong()).isPositive()
    }

    @Test
    fun `하루 넘기면 어제였던 체크인이 이제 지난 체크인이 된다`() {
        val checkIn = today()
        assertThat(ratesA(checkIn).status).isEqualTo(200)

        clock.advance(86_400_000)

        assertThat(ratesA(checkIn).status).isEqualTo(400)
    }
}
