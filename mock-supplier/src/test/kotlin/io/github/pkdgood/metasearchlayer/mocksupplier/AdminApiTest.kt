package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.IOException

class AdminApiTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    @Autowired lateinit var mapper: JsonMapper

    private val topProperty get() = catalog.propertiesInRegion(catalog.regions().first()).first()

    private fun hotel(sid: String = "S1") = catalog.toSupplier(SupplierId(sid), topProperty.id)!!

    private fun ratesBody(sid: String = "S1") =
        """{"hotelIds":["${hotel(sid)}"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}"""

    private fun rates(sid: String = "S1", secret: String = "test-secret-s1") = postA("/a/$sid/rates", ratesBody(sid), secret = secret)

    private fun chaos(json: String, sid: String = "S1") = put("/admin/suppliers/$sid/chaos", json)

    private fun anOption(): JsonNode = mapper.readTree(rates().body)["results"].toList().first { it["available"].asBoolean() }

    @Test
    fun `chaos는 보낸 필드만 바꾸고 바뀐 뒤의 전체 값을 돌려준다`() {
        val reply = chaos("""{"errorRate":0.25,"limitPermits":7}""")

        assertThat(reply.status).isEqualTo(200)
        val json = mapper.readTree(reply.body)
        assertThat(json["errorRate"].asDouble()).isEqualTo(0.25)
        assertThat(json["limitPermits"].asInt()).isEqualTo(7)
        assertThat(json["latencyMultiplier"].asDouble()).isEqualTo(1.0)
        assertThat(json["changeRateMultiplier"].asDouble()).isEqualTo(1.0)
        assertThat(json["outage"].asBoolean()).isFalse()
        assertThat(mapper.readTree(chaos("""{"outage":false}""").body)["errorRate"].asDouble()).isEqualTo(0.25)
    }

    @Test
    fun `chaos의 값이 범위를 벗어나거나 형식이 틀리면 400이고 아무것도 바꾸지 않는다`() {
        assertThat(chaos("""{"errorRate":1.5}""").status).isEqualTo(400)
        assertThat(chaos("""{"limitPermits":-1}""").status).isEqualTo(400)
        assertThat(chaos("""{"latencyMultiplier":"fast"}""").status).isEqualTo(400)
        assertThat(chaos("""{"outage":"yes"}""").status).isEqualTo(400)
        assertThat(chaos("{bad").status).isEqualTo(400)
        assertThat(chaos("""{"errorRate":0.5,"limitPermits":-1}""").status).isEqualTo(400)
        assertThat(mapper.readTree(chaos("{}").body)["errorRate"].asDouble()).isEqualTo(0.0)
    }

    @Test
    fun `모르는 공급사의 chaos는 400이다`() {
        assertThat(chaos("""{"errorRate":0.1}""", sid = "S9").status).isEqualTo(400)
    }

    @Test
    fun `오류율을 올리면 다음 요청부터 503이고 되돌리면 다시 200이다`() {
        assertThat(rates().status).isEqualTo(200)

        chaos("""{"errorRate":1.0}""")
        assertThat(rates().status).isEqualTo(503)

        chaos("""{"errorRate":0.0}""")
        assertThat(rates().status).isEqualTo(200)
    }

    @Test
    fun `한도를 바꾸면 다음 요청부터 새 한도로 거부한다`() {
        chaos("""{"limitPermits":2}""")

        val statuses = (1..4).map { rates().status }

        assertThat(statuses).containsExactly(200, 200, 429, 429)
    }

    @Test
    fun `지연 배율을 0으로 하면 프로필의 지연이 사라진다`() {
        chaos("""{"latencyMultiplier":0.0}""", sid = "S4")
        val start = System.nanoTime()

        val reply = rates("S4", "test-secret-s4")

        assertThat(reply.status).isEqualTo(200)
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(150)
    }

    @Test
    fun `중단하면 연결이 끊기고 풀면 다시 응답한다`() {
        chaos("""{"outage":true}""")

        assertThatThrownBy { rates() }.isInstanceOf(IOException::class.java)

        chaos("""{"outage":false}""")
        assertThat(rates().status).isEqualTo(200)
    }

    @Test
    fun `변경률 배율을 올린 뒤에는 시간이 흐르면 정답이 변한다`() {
        val before = anOption()
        val total = before["total"].asLong()
        chaos("""{"changeRateMultiplier":30000}""")

        clock.advance(3_600_000)
        val after = rates()
        val changed = mapper.readTree(after.body)["results"].toList().filter { it["available"].asBoolean() }

        assertThat(changed.map { it["version"].asLong() }.max()).isGreaterThan(testStartMs)
        assertThat(changed.map { it["total"].asLong() }).isNotEqualTo(listOf(total))
    }

    @Test
    fun `가격 확인의 고정은 정답 조회에 반영되지 않는다`() {
        val option = anOption()
        chaos("""{"changeRateMultiplier":30000}""")
        val checkBody = """{"hotelId":"${hotel()}","roomId":"${option["roomId"].asString()}","rateId":"${option["rateId"].asString()}","checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}"""
        val pinned = mapper.readTree(postA("/a/S1/price-check", checkBody).body)

        clock.advance(30_000)
        val stillPinned = mapper.readTree(postA("/a/S1/price-check", checkBody).body)
        val truth = mapper.readTree(
            get(
                "/admin/truth/option?sid=S1&hotelId=${hotel()}&roomId=${option["roomId"].asString()}&rateId=${option["rateId"].asString()}" +
                    "&rateType=A&checkIn=2027-01-10&nights=2&adults=2&children=0&at=${clock.millis()}",
            ).body,
        )

        assertThat(stillPinned).isEqualTo(pinned)
        assertThat(truth["version"].asLong()).isGreaterThan(pinned["version"].asLong())
    }

    @Test
    fun `내준 가격 확인 응답을 구간으로 조회한다`() {
        val option = anOption()
        val checkBody = """{"hotelId":"${hotel()}","roomId":"${option["roomId"].asString()}","rateId":"${option["rateId"].asString()}","checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}"""
        val first = clock.millis()
        postA("/a/S1/price-check", checkBody)
        clock.advance(5_000)
        postA("/a/S1/price-check", checkBody) // 고정된 응답을 다시 내준다

        val all = mapper.readTree(get("/admin/price-checks?sid=S1&from=$first&to=${clock.millis()}").body)["items"].toList()
        val later = mapper.readTree(get("/admin/price-checks?sid=S1&from=${first + 1}&to=${clock.millis()}").body)["items"].toList()

        assertThat(all).hasSize(2)
        assertThat(later).hasSize(1)
        val item = all.first()
        assertThat(item["atMs"].asLong()).isEqualTo(first)
        assertThat(item["propertyId"].asString()).isEqualTo(topProperty.id.value)
        assertThat(item["optionId"].asString()).startsWith("${topProperty.id.value}-r")
        assertThat(item["rateType"].asString()).isEqualTo("A")
        assertThat(item["stayKey"].asString()).isEqualTo("2027-01-10:2:2-0")
        assertThat(item["available"].asBoolean()).isTrue()
        assertThat(item["total"].asLong()).isEqualTo(option["total"].asLong())
        assertThat(item["validUntil"].asLong()).isEqualTo(first + 60_000)
    }

    @Test
    fun `가격 확인 기록의 구간이 거꾸로거나 공급사를 모르면 400이다`() {
        assertThat(get("/admin/price-checks?sid=S1&from=5&to=1").status).isEqualTo(400)
        assertThat(get("/admin/price-checks?sid=S9&from=1&to=5").status).isEqualTo(400)
        assertThat(mapper.readTree(get("/admin/price-checks?sid=S1&from=1&to=5").body)["items"].toList()).isEmpty()
    }

    @Test
    fun `reset하면 혼란 값, 한도, 가격 확인 기록, 변경 이력이 처음으로 돌아간다`() {
        val option = anOption()
        chaos("""{"errorRate":1.0,"changeRateMultiplier":30000}""", sid = "S1")
        chaos("""{"errorRate":0.0}""")
        postA("/a/S1/price-check", """{"hotelId":"${hotel()}","roomId":"${option["roomId"].asString()}","rateId":"${option["rateId"].asString()}","checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}""")
        clock.advance(3_600_000)
        rates()
        val resetAt = clock.millis()

        assertThat(postAdmin("/admin/reset").status).isEqualTo(200)

        val chaos = mapper.readTree(chaos("{}").body)
        assertThat(chaos["changeRateMultiplier"].asDouble()).isEqualTo(1.0)
        assertThat(mapper.readTree(get("/admin/price-checks?sid=S1&from=0&to=${Long.MAX_VALUE}").body)["items"].toList()).isEmpty()
        val version = mapper.readTree(rates().body)["results"].toList().maxOf { it["version"].asLong() }
        assertThat(version).isEqualTo(resetAt)
    }
}
