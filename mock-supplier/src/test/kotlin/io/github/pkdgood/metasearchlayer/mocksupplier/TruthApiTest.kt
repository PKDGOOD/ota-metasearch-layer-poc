package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

class TruthApiTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    @Autowired lateinit var mapper: JsonMapper

    private val s1 = SupplierId("S1")
    private val stayQuery = "checkIn=2027-01-10&nights=2&adults=2&children=0"

    private fun hotel(n: Int) = catalog.toSupplier(s1, PropertyId("p%06d".format(n)))!!

    private fun rates(n: Int): List<JsonNode> {
        val reply = postA("/a/S1/rates", """{"hotelIds":["${hotel(n)}"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}""")
        return mapper.readTree(reply.body)["results"].toList()
    }

    @Test
    fun `정답 조회는 같은 시각의 요금 조회와 같은 금액과 버전을 준다`() {
        val item = rates(6).first { it["available"].asBoolean() }

        val reply = get("/admin/truth/option?sid=S1&hotelId=${hotel(6)}&roomId=${item["roomId"].asString()}&rateId=${item["rateId"].asString()}&rateType=A&$stayQuery&at=${clock.millis()}")

        assertThat(reply.status).isEqualTo(200)
        val json = mapper.readTree(reply.body)
        assertThat(json["available"].asBoolean()).isTrue()
        assertThat(json["total"].asLong()).isEqualTo(item["total"].asLong())
        assertThat(json["version"].asLong()).isEqualTo(item["version"].asLong())
    }

    @Test
    fun `서비스 쪽 ID로도 같은 정답을 물을 수 있다`() {
        val item = rates(6).first { it["available"].asBoolean() }
        val ref = io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef(hotel(6), item["roomId"].asString(), item["rateId"].asString())
        val (roomTypeId, optionId) = catalog.toServiceOption(s1, ref)!!

        val reply = get("/admin/truth/option?sid=S1&propertyId=p000006&roomTypeId=${roomTypeId.value}&optionId=${optionId.value}&rateType=A&$stayQuery")

        assertThat(mapper.readTree(reply.body)["total"].asLong()).isEqualTo(item["total"].asLong())
    }

    @Test
    fun `at을 생략하면 지금의 정답이다`() {
        val item = rates(6).first { it["available"].asBoolean() }

        val reply = get("/admin/truth/option?sid=S1&hotelId=${hotel(6)}&roomId=${item["roomId"].asString()}&rateId=${item["rateId"].asString()}&rateType=A&$stayQuery")

        assertThat(mapper.readTree(reply.body)["total"].asLong()).isEqualTo(item["total"].asLong())
    }

    @Test
    fun `미래 시각의 정답을 물으면 400이다`() {
        val item = rates(6).first { it["available"].asBoolean() }

        val reply = get("/admin/truth/option?sid=S1&hotelId=${hotel(6)}&roomId=${item["roomId"].asString()}&rateId=${item["rateId"].asString()}&rateType=A&$stayQuery&at=${clock.millis() + 1}")

        assertThat(reply.status).isEqualTo(400)
    }

    @Test
    fun `엔진이 시작하기 전 시각은 처음 값이다`() {
        val item = rates(6).first { it["available"].asBoolean() }

        val reply = get("/admin/truth/option?sid=S1&hotelId=${hotel(6)}&roomId=${item["roomId"].asString()}&rateId=${item["rateId"].asString()}&rateType=A&$stayQuery&at=${TestClockConfig.START_MS - 1000}")

        val json = mapper.readTree(reply.body)
        assertThat(json["available"].asBoolean()).isTrue()
        assertThat(json["version"].asLong()).isEqualTo(TestClockConfig.START_MS)
    }

    @Test
    fun `팔 수 없는 조합의 정답은 available false이고 금액이 없다`() {
        val item = rates(6).first { it["available"].asBoolean() }

        val reply = get("/admin/truth/option?sid=S1&hotelId=${hotel(6)}&roomId=${item["roomId"].asString()}&rateId=${item["rateId"].asString()}&rateType=A&checkIn=2027-01-10&nights=2&adults=8&children=0")

        val json = mapper.readTree(reply.body)
        assertThat(json["available"].asBoolean()).isFalse()
        assertThat(json.has("total")).isFalse()
    }

    @Test
    fun `모르는 공급사나 옵션이나 요금 유형은 400이다`() {
        val item = rates(6).first { it["available"].asBoolean() }
        val ids = "hotelId=${hotel(6)}&roomId=${item["roomId"].asString()}&rateId=${item["rateId"].asString()}"

        assertThat(get("/admin/truth/option?sid=S9&$ids&rateType=A&$stayQuery").status).isEqualTo(400)
        assertThat(get("/admin/truth/option?sid=S1&hotelId=${hotel(6)}&roomId=rm99&rateId=rt01&rateType=A&$stayQuery").status).isEqualTo(400)
        assertThat(get("/admin/truth/option?sid=S1&$ids&rateType=Z&$stayQuery").status).isEqualTo(400)
    }

    @Test
    fun `요금 조회에서 팔 수 있는 옵션이 있는 숙소는 팔 수 있는 숙소 목록에 든다`() {
        val region = catalog.regions().first()
        val properties = catalog.propertiesInRegion(region).take(12)

        val reply = get("/admin/truth/bookable?region=${region.value}&$stayQuery&at=${clock.millis()}")

        assertThat(reply.status).isEqualTo(200)
        val bookable = mapper.readTree(reply.body)["propertyIds"].toList().map { it.asString() }.toSet()
        for (property in properties) {
            val sellable = listOf("A", "B").any { type ->
                val hotelId = catalog.toSupplier(s1, property.id)!!
                val body = """{"hotelIds":["$hotelId"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"$type"}"""
                mapper.readTree(postA("/a/S1/rates", body).body)["results"].toList().any { it["available"].asBoolean() }
            }
            // 시험용 프로필의 공급사가 넷이라 목록은 S1이 못 파는 숙소도 담을 수 있다. S1이 팔 수 있으면 반드시 든다
            if (sellable) assertThat(bookable).contains(property.id.value)
        }
    }

    @Test
    fun `팔 수 있는 숙소 목록은 추천 순위 순서다`() {
        val region = catalog.regions().first()

        val ids = mapper.readTree(get("/admin/truth/bookable?region=${region.value}&$stayQuery").body)["propertyIds"].toList().map { it.asString() }

        val ranks = ids.map { catalog.property(PropertyId(it))!!.rank }
        assertThat(ranks).isEqualTo(ranks.sorted())
        assertThat(ids).isNotEmpty()
    }

    @Test
    fun `모르는 지역이나 미래 시각의 목록은 400이다`() {
        assertThat(get("/admin/truth/bookable?region=rg999&$stayQuery").status).isEqualTo(400)
        assertThat(get("/admin/truth/bookable?region=${RegionId("rg000").value}&$stayQuery&at=${clock.millis() + 1}").status).isEqualTo(400)
    }

    @Test
    fun `변경 집계는 조회된 단위 수와 구간의 변경 수를 준다`() {
        rates(6)
        rates(7)
        val from = TestClockConfig.START_MS
        val to = clock.millis()

        val reply = get("/admin/truth/changes?sid=S1&from=$from&to=$to")

        assertThat(reply.status).isEqualTo(200)
        val json = mapper.readTree(reply.body)
        assertThat(json["units"].asInt()).isGreaterThan(0)
        assertThat(json["changes"].asInt()).isGreaterThanOrEqualTo(0)
        assertThat(mapper.readTree(get("/admin/truth/changes?sid=S1&from=$to&to=$to").body)["changes"].asInt()).isZero()
    }

    @Test
    fun `변경 집계의 구간이 거꾸로거나 미래면 400이다`() {
        assertThat(get("/admin/truth/changes?sid=S1&from=10&to=5").status).isEqualTo(400)
        assertThat(get("/admin/truth/changes?sid=S1&from=0&to=${clock.millis() + 1}").status).isEqualTo(400)
        assertThat(get("/admin/truth/changes?sid=S9&from=0&to=1").status).isEqualTo(400)
    }
}
