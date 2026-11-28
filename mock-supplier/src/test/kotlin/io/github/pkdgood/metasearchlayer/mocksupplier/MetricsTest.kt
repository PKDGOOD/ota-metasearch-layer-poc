package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.micrometer.core.instrument.MeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class MetricsTest : MockSupplierTestBase() {
    @Autowired lateinit var catalog: SeedCatalog

    @Autowired lateinit var registry: MeterRegistry

    private fun body(sid: String) =
        """{"hotelIds":["${catalog.toSupplier(SupplierId(sid), PropertyId("p000001"))}"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}"""

    private fun count(sid: String, endpoint: String, outcome: String): Double =
        registry.find("mocksupplier.requests").tags("sid", sid, "endpoint", endpoint, "outcome", outcome).counter()?.count() ?: 0.0

    private fun prometheus(): String = get("/actuator/prometheus").body

    @Test
    fun `요청 수는 공급사, 엔드포인트, 결과별로 센다`() {
        val before = count("S1", "rates", "ok")
        val beforePriceCheck = count("S1", "price_check", "bad_request")

        postA("/a/S1/rates", body("S1"))
        postA("/a/S1/rates", body("S1"))
        postA("/a/S1/price-check", "{bad")

        assertThat(count("S1", "rates", "ok")).isEqualTo(before + 2)
        assertThat(count("S1", "price_check", "bad_request")).isEqualTo(beforePriceCheck + 1)
    }

    @Test
    fun `429, 401, 400, 503도 결과 라벨로 센다`() {
        val limited = count("S2", "rates", "rate_limited")
        val unauthorized = count("S1", "rates", "unauthorized")
        val unavailable = count("S3", "rates", "unavailable")

        repeat(5) { postA("/a/S2/rates", body("S2"), secret = "test-secret-s2") }
        postA("/a/S3/rates", body("S3"), secret = "test-secret-s3")
        postA("/a/S1/rates", body("S1"), signature = "bad")

        assertThat(count("S2", "rates", "rate_limited")).isEqualTo(limited + 2)
        assertThat(count("S1", "rates", "unauthorized")).isEqualTo(unauthorized + 1)
        assertThat(count("S3", "rates", "unavailable")).isEqualTo(unavailable + 1)
    }

    @Test
    fun `구간 최대 요청 수 게이지는 거부한 요청까지 센 최댓값이다`() {
        repeat(5) { postA("/a/S2/rates", body("S2"), secret = "test-secret-s2") }

        val gauge = registry.find("mocksupplier.window.requests.max").tag("sid", "S2").gauge()!!

        assertThat(gauge.value()).isEqualTo(5.0)
    }

    @Test
    fun `프로메테우스에서 이름과 라벨 그대로 조회된다`() {
        postA("/a/S1/rates", body("S1"))
        postA("/a/S2/rates", body("S2"), secret = "test-secret-s2")

        val text = prometheus()

        assertThat(text).containsPattern("""mocksupplier_requests_total\{[^}]*endpoint="rates"[^}]*outcome="ok"[^}]*sid="S1"[^}]*}""")
        assertThat(text).containsPattern("""mocksupplier_window_requests_max\{[^}]*sid="S2"[^}]*} \d""")
        assertThat(text).containsPattern("""mocksupplier_response_seconds_bucket\{[^}]*endpoint="rates"[^}]*sid="S1"[^}]*le=""")
        assertThat(text).contains("mocksupplier_response_seconds_count")
        assertThat(text).contains("mocksupplier_response_seconds_sum")
    }

    @Test
    fun `응답 시간 히스토그램은 요청마다 한 번씩 쌓인다`() {
        val timer = { registry.find("mocksupplier.response").tags("sid", "S1", "endpoint", "rates").timer()?.count() ?: 0L }
        val before = timer()

        repeat(3) { postA("/a/S1/rates", body("S1")) }

        assertThat(timer()).isEqualTo(before + 3)
    }

    @Test
    fun `알 수 없는 공급사 요청은 세지 않는다`() {
        val total = { registry.find("mocksupplier.requests").counters().sumOf { it.count() } }
        val before = total()

        postA("/a/S9/rates", body("S1"))

        assertThat(total()).isEqualTo(before)
    }
}
