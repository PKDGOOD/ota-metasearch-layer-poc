package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a.FixedWindowLimiter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/** S2의 한도는 10초에 3번이다. 테스트마다 서로 다른 구간으로 시계를 옮겨 구간이 겹치지 않게 한다. */
class RateLimitTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    private val body get() =
        """{"hotelIds":["${catalog.toSupplier(SupplierId("S2"), PropertyId("p000001"))}"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}"""

    private fun call(secret: String = "test-secret-s2", signature: String? = null) =
        postA("/a/S2/rates", body, secret = secret, signature = signature)

    private fun window(n: Int) = clock.set(TestClockConfig.START_MS + n * 100_000L)

    @Test
    fun `구간 안에서 permits를 넘는 요청은 429다`() {
        window(1)

        val statuses = (1..5).map { call().status }

        assertThat(statuses).containsExactly(200, 200, 200, 429, 429)
    }

    @Test
    fun `429 응답은 오류 본문을 담고 Retry-After 헤더가 없다`() {
        window(2)
        repeat(3) { call() }
        val timestamp = clock.millis() / 1000
        val path = "/a/S2/rates"
        val request = HttpRequest.newBuilder(url(path)).header("Content-Type", "application/json")
            .header("X-Timestamp", timestamp.toString()).header("X-Signature", sign("test-secret-s2", timestamp, "POST", path))
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()

        val response = http.send(request, HttpResponse.BodyHandlers.ofString())

        assertThat(response.statusCode()).isEqualTo(429)
        assertThat(response.body()).isEqualTo("""{"error":"RATE_LIMITED"}""")
        assertThat(response.headers().firstValue("Retry-After")).isEmpty
    }

    @Test
    fun `다음 구간이 되면 다시 받는다`() {
        window(3)
        repeat(4) { call() }

        clock.advance(10_000)

        assertThat(call().status).isEqualTo(200)
    }

    @Test
    fun `구간은 시계에 맞춰 잘리므로 경계를 넘으면 곧바로 새로 센다`() {
        window(4)
        clock.advance(9_000) // 구간의 마지막 초
        repeat(3) { call() }
        assertThat(call().status).isEqualTo(429)

        clock.advance(1_000) // 다음 구간의 첫 초

        assertThat(call().status).isEqualTo(200)
    }

    @Test
    fun `인증에 실패한 요청과 잘못된 요청도 한도에서 차감한다`() {
        window(5)

        val statuses = listOf(
            call(signature = "bad").status,
            postA("/a/S2/rates", "{bad", secret = "test-secret-s2").status,
            call(signature = "bad").status,
            call().status,
        )

        assertThat(statuses).containsExactly(401, 400, 401, 429)
    }

    @Test
    fun `한도 초과는 인증보다 먼저 판정한다`() {
        window(6)
        repeat(3) { call() }

        assertThat(call(signature = "bad").status).isEqualTo(429)
    }

    @Test
    fun `한도는 공급사마다 따로 센다`() {
        window(7)
        repeat(4) { call() }

        val s1 = postA("/a/S1/rates", body.replace(Regex("s2-h-\\d+"), catalog.toSupplier(SupplierId("S1"), PropertyId("p000001"))!!))

        assertThat(s1.status).isEqualTo(200)
    }

    @Test
    fun `제한기는 구간의 최대 요청 수를 거부한 요청까지 세어 기억한다`() {
        val limiter = FixedWindowLimiter()

        val results = (1..5).map { limiter.hit(nowMs = 20_000, permits = 3, perMs = 10_000) }
        limiter.hit(nowMs = 30_000, permits = 3, perMs = 10_000)

        assertThat(results).containsExactly(true, true, true, false, false)
        assertThat(limiter.windowMax).isEqualTo(5)
    }

    @Test
    fun `제한기의 구간은 epoch 초를 per초로 나눈 몫이다`() {
        val limiter = FixedWindowLimiter()

        assertThat(limiter.hit(9_999, 1, 10_000)).isTrue()
        assertThat(limiter.hit(9_999, 1, 10_000)).isFalse()
        assertThat(limiter.hit(10_000, 1, 10_000)).isTrue()
    }

    @Test
    fun `1초보다 짧은 구간도 밀리초로 잘라 센다`() {
        val limiter = FixedWindowLimiter()

        assertThat(limiter.hit(1_000, 1, 500)).isTrue()
        assertThat(limiter.hit(1_499, 1, 500)).isFalse()
        assertThat(limiter.hit(1_500, 1, 500)).isTrue()
    }

    @Test
    fun `1점5초 구간은 epoch 밀리초를 1500으로 나눈 몫으로 자른다`() {
        val limiter = FixedWindowLimiter()

        assertThat(limiter.hit(3_000, 2, 1_500)).isTrue()
        assertThat(limiter.hit(4_499, 2, 1_500)).isTrue()
        assertThat(limiter.hit(4_499, 2, 1_500)).isFalse()
        assertThat(limiter.hit(4_500, 2, 1_500)).isTrue()
    }
}
