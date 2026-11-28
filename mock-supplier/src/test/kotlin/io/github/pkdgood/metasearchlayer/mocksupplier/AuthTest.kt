package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.net.http.HttpRequest

class AuthTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    private val path = "/a/S1/rates"
    private val body get() =
        """{"hotelIds":["${catalog.toSupplier(SupplierId("S1"), PropertyId("p000001"))}"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}"""

    private fun assertUnauthorized(reply: Reply) {
        assertThat(reply.status).isEqualTo(401)
        assertThat(reply.body).isEqualTo("""{"error":"UNAUTHORIZED"}""")
    }

    @Test
    fun `올바른 서명이면 통과한다`() {
        assertThat(postA(path, body).status).isEqualTo(200)
    }

    @Test
    fun `서명이 틀리면 401이다`() {
        assertUnauthorized(postA(path, body, signature = "0".repeat(64)))
    }

    @Test
    fun `다른 공급사의 비밀로 만든 서명은 401이다`() {
        assertUnauthorized(postA(path, body, secret = "test-secret-s2"))
    }

    @Test
    fun `서명에 쓴 경로나 메서드가 요청과 다르면 401이다`() {
        val ts = clock.millis() / 1000

        assertUnauthorized(postA(path, body, signature = sign("test-secret-s1", ts, "POST", "/a/S1/price-check")))
        assertUnauthorized(postA(path, body, signature = sign("test-secret-s1", ts, "GET", path)))
    }

    @Test
    fun `서명 헤더가 없으면 401이다`() {
        val request = HttpRequest.newBuilder(url(path)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()

        val response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString())

        assertThat(response.statusCode()).isEqualTo(401)
    }

    @Test
    fun `타임스탬프가 서버 시각과 300초 넘게 다르면 서명이 맞아도 401이다`() {
        val now = clock.millis() / 1000

        assertUnauthorized(postA(path, body, timestampSec = now - 301))
        assertUnauthorized(postA(path, body, timestampSec = now + 301))
    }

    @Test
    fun `타임스탬프가 300초 안쪽으로 다르면 통과한다`() {
        val now = clock.millis() / 1000

        assertThat(postA(path, body, timestampSec = now - 300).status).isEqualTo(200)
        assertThat(postA(path, body, timestampSec = now + 300).status).isEqualTo(200)
    }

    @Test
    fun `인증은 본문 검사보다 먼저다`() {
        assertUnauthorized(postA(path, "{bad", signature = "0".repeat(64)))
    }
}
