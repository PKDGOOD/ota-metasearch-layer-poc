package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/** 방언 B(S2, 짧은 `blockFor` 5초)와 방언 A(S1)가 함께 있는 프로필 디렉터리로 띄운다. 시계는 고정이다. */
@TestPropertySource(properties = ["metasearchlayer.mocksupplier.suppliers-dir=src/test/resources/suppliers-b"])
abstract class DialectBTestBase : MockSupplierTestBase() {
    @Autowired protected lateinit var catalog: SeedCatalog

    @Autowired protected lateinit var mapper: JsonMapper

    @Autowired protected lateinit var registry: MeterRegistry

    @Autowired protected lateinit var runtimes: SupplierRuntimes

    protected val s2 = SupplierId("S2")

    /** S2가 파는 숙소의 공급사 쪽 ID. 번호 [n]번째 S2 숙소 */
    protected fun hotelB(n: Int = 0): String =
        (1..300).mapNotNull { catalog.toSupplier(s2, PropertyId("p%06d".format(it))) }[n]

    protected data class BReply(val status: Int, val body: String, val contentType: String?) {
        val json: JsonNode by lazy { JsonMapper().readTree(body) }
    }

    /** 요청 하나를 그대로 보낸다. 시계는 움직이지 않는다. */
    protected fun availability(
        hotel: String? = hotelB(),
        arrival: String? = "2027-01-10",
        departure: String? = "2027-01-12",
        adults: Int? = 2,
        children: Int? = 0,
        key: String? = "test-key-s2",
        sid: String = "S2",
        extra: String = "",
    ): BReply {
        val query = listOfNotNull(
            hotel?.let { "hotel=$it" }, arrival?.let { "arrival=$it" }, departure?.let { "departure=$it" },
            adults?.let { "adults=$it" }, children?.let { "children=$it" },
        ).joinToString("&") + extra
        val builder = HttpRequest.newBuilder(url("/b/$sid/availability?$query")).GET()
        if (key != null) builder.header("X-Api-Key", key)
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        return BReply(response.statusCode(), response.body(), response.headers().firstValue("Content-Type").orElse(null))
    }

    /** 요청 하나를 보내고 시계를 1초 넘긴다. 한 구간에 permits를 넘지 않게 하려는 테스트용이다. */
    protected fun spaced(block: () -> BReply): BReply = block().also { clock.advance(1_000) }

    protected fun count(outcome: String, sid: String = "S2"): Double =
        registry.find("mocksupplier.requests").tags("sid", sid, "endpoint", "availability", "outcome", outcome).counter()?.count() ?: 0.0

    protected fun chaos(json: String, sid: String = "S2") = put("/admin/suppliers/$sid/chaos", json)

    protected fun errorCode(reply: BReply): String? = reply.json["error"]?.get("code")?.asString()
}
