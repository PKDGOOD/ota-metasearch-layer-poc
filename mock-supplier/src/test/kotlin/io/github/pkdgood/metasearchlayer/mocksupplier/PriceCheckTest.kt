package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a.PriceCheckBook
import io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a.PriceCheckRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

class PriceCheckTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    @Autowired lateinit var mapper: JsonMapper

    private val s1 = SupplierId("S1")
    private val hotel get() = catalog.toSupplier(s1, PropertyId("p000007"))!!

    /** 요금 조회로 팔 수 있는 옵션 하나를 고른다. */
    private fun anOption(): JsonNode {
        val reply = postA("/a/S1/rates", """{"hotelIds":["$hotel"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}""")
        return mapper.readTree(reply.body)["results"].toList().first { it["available"].asBoolean() }
    }

    private fun check(option: JsonNode, adults: Int = 2, rateType: String = "A"): Reply =
        postA(
            "/a/S1/price-check",
            """{"hotelId":"$hotel","roomId":"${option["roomId"].asString()}","rateId":"${option["rateId"].asString()}","checkIn":"2027-01-10","nights":2,"adults":$adults,"children":0,"rateType":"$rateType"}""",
        )

    @Test
    fun `가격 확인은 요금 조회와 같은 금액과 유효 시간을 돌려준다`() {
        val option = anOption()

        val reply = check(option)

        assertThat(reply.status).isEqualTo(200)
        val json = mapper.readTree(reply.body)
        assertThat(json["available"].asBoolean()).isTrue()
        assertThat(json["total"].asLong()).isEqualTo(option["total"].asLong())
        assertThat(json["currency"].asString()).isEqualTo("KRW")
        assertThat(json["version"].asLong()).isEqualTo(option["version"].asLong())
        assertThat(json["validUntil"].asLong()).isEqualTo(clock.millis() + 60_000)
    }

    @Test
    fun `유효 시간 안에 다시 확인하면 같은 응답이고 유효 시간은 늘지 않는다`() {
        val option = anOption()
        val first = check(option)

        clock.advance(59_000)
        val second = check(option)

        assertThat(second.body).isEqualTo(first.body)
    }

    @Test
    fun `유효 시간이 지나면 새로 계산하고 새 유효 시간이 붙는다`() {
        val option = anOption()
        val first = mapper.readTree(check(option).body)

        clock.advance(60_000)
        val second = mapper.readTree(check(option).body)

        assertThat(second["validUntil"].asLong()).isEqualTo(first["validUntil"].asLong() + 60_000)
    }

    @Test
    fun `정원을 넘는 인원은 품절로 답하고 금액이 없다`() {
        val option = anOption()

        val json = mapper.readTree(check(option, adults = 8).body)

        assertThat(json["available"].asBoolean()).isFalse()
        assertThat(json.has("total")).isFalse()
        assertThat(json.has("currency")).isFalse()
        assertThat(json["validUntil"].asLong()).isGreaterThan(clock.millis())
    }

    @Test
    fun `대상이 다르면 고정도 따로다`() {
        val option = anOption()

        val a = mapper.readTree(check(option, rateType = "A").body)
        clock.advance(10_000)
        val b = mapper.readTree(check(option, rateType = "B").body)

        assertThat(b["total"].asLong()).isNotEqualTo(a["total"].asLong())
        assertThat(b["validUntil"].asLong()).isEqualTo(a["validUntil"].asLong() + 10_000)
    }

    @Test
    fun `모르는 객실이나 요금을 가리키면 400이다`() {
        val reply = postA(
            "/a/S1/price-check",
            """{"hotelId":"$hotel","roomId":"rm99","rateId":"rt01","checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}""",
        )

        assertThat(reply.status).isEqualTo(400)
    }

    @Test
    fun `가격 확인도 요금 조회와 같은 한도에서 차감한다`() {
        clock.set(TestClockConfig.START_MS + 900_000L)
        val option = anOption()
        val body = """{"hotelId":"${catalog.toSupplier(SupplierId("S2"), PropertyId("p000007"))}","roomId":"${option["roomId"].asString()}","rateId":"${option["rateId"].asString()}","checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}"""

        val statuses = (1..4).map { postA("/a/S2/price-check", body, secret = "test-secret-s2").status }

        assertThat(statuses.last()).isEqualTo(429)
    }

    @Test
    fun `내준 응답은 모두 장부에 기록되고 고정으로 다시 내준 것도 남는다`() {
        val book = PriceCheckBook()
        val record = PriceCheckRecord(1_000, "p1", "p1-r01-o01", "A", "2027-01-10:2:2-0", true, 100, 5, 61_000)

        book.pinOrIssue("k", 1_000) { record }
        val again = book.pinOrIssue("k", 30_000) { error("고정이 유효하면 새로 만들지 않는다") }

        assertThat(again).isEqualTo(record.copy(atMs = 30_000))
        val renewed = book.pinOrIssue("k", 61_000) { record.copy(atMs = 61_000, validUntil = 121_000) }
        assertThat(renewed.validUntil).isEqualTo(121_000)
        assertThat(book.between(0, 40_000)).hasSize(2)
        assertThat(book.between(2_000, 40_000)).hasSize(1)
    }

    @Test
    fun `같은 대상에 동시에 처음 오는 가격 확인은 모두 같은 값을 받고 기록 하나만 만든다`() {
        val book = PriceCheckBook()
        val created = java.util.concurrent.atomic.AtomicInteger()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(16)
        val start = java.util.concurrent.CountDownLatch(1)

        val futures = (1..16).map {
            pool.submit<PriceCheckRecord> {
                start.await()
                book.pinOrIssue("k", 1_000) {
                    Thread.sleep(20)
                    PriceCheckRecord(1_000, "p1", "p1-r01-o01", "A", "s", true, 100L + created.incrementAndGet(), 5, 61_000)
                }
            }
        }
        start.countDown()
        val totals = futures.map { it.get().total }.toSet()
        pool.shutdown()

        assertThat(created.get()).isEqualTo(1)
        assertThat(totals).hasSize(1)
    }
}
