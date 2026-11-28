package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class RatesValidationTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    private fun hotel(sid: String, n: Int) = catalog.toSupplier(SupplierId(sid), PropertyId("p%06d".format(n)))!!

    private fun body(hotels: List<String>, nights: Int = 2, adults: Int = 2, rateType: String = "A") =
        """{"hotelIds":[${hotels.joinToString(",") { "\"$it\"" }}],"checkIn":"2027-01-10","nights":$nights,"adults":$adults,"children":0,"rateType":"$rateType"}"""

    private fun assertBadRequest(reply: Reply) {
        assertThat(reply.status).isEqualTo(400)
        assertThat(reply.body).isEqualTo("""{"error":"BAD_REQUEST"}""")
    }

    @Test
    fun `묶음 크기를 넘는 숙소 수는 400이다`() {
        val hotels = (1..6).map { hotel("S1", it) }

        assertBadRequest(postA("/a/S1/rates", body(hotels)))
        assertThat(postA("/a/S1/rates", body(hotels.take(5))).status).isEqualTo(200)
    }

    @Test
    fun `묶음 크기는 공급사마다 프로필을 따른다`() {
        val hotels = (1..4).map { hotel("S2", it) }

        assertBadRequest(postA("/a/S2/rates", body(hotels), secret = "test-secret-s2"))
    }

    @Test
    fun `숙소 목록이 비면 400이다`() {
        assertBadRequest(postA("/a/S1/rates", body(emptyList())))
    }

    @Test
    fun `프로필에 없는 요금 유형은 400이다`() {
        assertBadRequest(postA("/a/S3/rates", body(listOf(hotel("S3", 1)), rateType = "B"), secret = "test-secret-s3"))
    }

    @Test
    fun `깨진 JSON, 빠진 필드, 범위를 벗어난 값은 400이다`() {
        val hotel = hotel("S1", 1)

        assertBadRequest(postA("/a/S1/rates", "{not json"))
        assertBadRequest(postA("/a/S1/rates", ""))
        assertBadRequest(postA("/a/S1/rates", """{"hotelIds":["$hotel"]}"""))
        assertBadRequest(postA("/a/S1/rates", body(listOf(hotel), nights = 8)))
        assertBadRequest(postA("/a/S1/rates", body(listOf(hotel), adults = 0)))
        assertBadRequest(postA("/a/S1/rates", body(listOf(hotel)).replace("2027-01-10", "soon")))
    }

    @Test
    fun `알 수 없는 공급사 경로는 404다`() {
        assertThat(postA("/a/S9/rates", body(listOf(hotel("S1", 1)))).status).isEqualTo(404)
    }

    @Test
    fun `오류율이 1인 공급사는 503을 돌려준다`() {
        val reply = postA("/a/S3/rates", body(listOf(hotel("S3", 1))), secret = "test-secret-s3")

        assertThat(reply.status).isEqualTo(503)
        assertThat(reply.body).isEqualTo("""{"error":"UNAVAILABLE"}""")
    }

    @Test
    fun `잘못된 요청은 오류율과 상관없이 400이다`() {
        assertBadRequest(postA("/a/S3/rates", body(emptyList()), secret = "test-secret-s3"))
    }

    @Test
    fun `프로필의 지연만큼 응답이 늦어진다`() {
        val start = System.nanoTime()

        val reply = postA("/a/S4/rates", body(listOf(hotel("S4", 1))), secret = "test-secret-s4")

        assertThat(reply.status).isEqualTo(200)
        assertThat((System.nanoTime() - start) / 1_000_000).isGreaterThanOrEqualTo(190)
    }
}
