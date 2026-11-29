package io.github.pkdgood.metasearchlayer.app.integration

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.app.sync.RedisSeenStays
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 수집 -> 발행 -> 반영 -> 리스트에 나타남 -> 결제 확인의 한 줄 흐름.
 * app 컨텍스트를 실제 Redis, Kafka(IntegrationTestBase)와 실제 mock-supplier(컨테이너)에 붙인다.
 *
 * 이 테스트가 하는 것은 `seen:stays`에 조합을 넣는 것뿐이다. 그 뒤의 수집, 발행, 반영은 app이 스스로 한다.
 * app이 돌리는 수집 엔진은 테스트가 끝나면 멈추도록 컨텍스트를 버린다.
 */
@Tag("slow")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "metasearchlayer.sync.schedule-interval-ms=500",
        "metasearchlayer.sync.workers=2",
    ],
)
class EndToEndFlowTest : IntegrationTestBase() {
    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var catalog: Catalog

    @Value("\${local.server.port}")
    var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val json = JsonMapper()
    private val stay = StayQuery(LocalDate.now(ZoneOffset.UTC).plusDays(30), 2, Occupancy(2, 0))

    @BeforeEach
    fun prepare() {
        // 이 테스트만 쓰는 DB(ISOLATED_DB)를 비운다. 지난 실행이나 다른 테스트의 일정 계산 담당(scorer) 기록이 남지 않게 한다.
        redis.execute { it.serverCommands().flushDb() }
        // 가격이 그사이 바뀌어 결제 확인이 CHANGED가 되는 일이 없게 하고, 오류와 지연도 없앤다.
        MockSupplierFixture.reset()
        MockSupplierFixture.chaos("""{"errorRate": 0.0, "latencyMultiplier": 0.05, "changeRateMultiplier": 0.0}""")
    }

    @Test
    fun `조회된 조합을 seen stays에 넣으면 수집되어 리스트에 나타나고 그 옵션의 결제 확인이 MATCH다`() {
        // 준비: 숙소가 있는 지역 하나와 조합을 조회된 것으로 기록한다
        val region = catalog.regions().first { catalog.propertiesInRegion(it).isNotEmpty() }
        redis.opsForZSet().add(RedisSeenStays.KEY, RedisSeenStays.member(region, stay), System.currentTimeMillis().toDouble())

        // 실행: 리스트에 숙소가 나타날 때까지 기다린다(수집 -> 발행 -> 반영)
        val item = awaitFirstItem(region.value)

        // 확인: 리스트의 가격이 공급사 쪽 값이고, 그 옵션으로 결제 확인하면 MATCH
        val price = item.get("price")
        assertThat(price.get("supplierId").stringValue()).isEqualTo(MockSupplierFixture.SUPPLIER)
        val displayed = price.get("totalMinor").longValue()
        assertThat(displayed).isPositive()

        val quote = post(
            "/api/checkout/quote",
            """
            {"supplierId": "${price.get("supplierId").stringValue()}", "propertyId": "${item.get("propertyId").stringValue()}",
             "roomTypeId": "${price.get("roomTypeId").stringValue()}", "optionId": "${price.get("optionId").stringValue()}",
             "rateType": "${price.get("rateType").stringValue()}", "checkin": "${stay.checkin}", "nights": ${stay.nights},
             "adults": ${stay.occupancy.adults}, "children": ${stay.occupancy.children}, "displayedTotalMinor": $displayed}
            """.trimIndent(),
        )

        assertThat(quote.statusCode()).describedAs(quote.body()).isEqualTo(200)
        val body = json.readTree(quote.body())
        assertThat(body.get("result").stringValue()).isEqualTo("MATCH")
        assertThat(body.get("totalMinor").longValue()).isEqualTo(displayed)
        // 결제 확인이 실제로 mock까지 갔다
        val checks = json.readTree(MockSupplierFixture.get("/admin/price-checks?sid=${MockSupplierFixture.SUPPLIER}&from=0&to=${Long.MAX_VALUE / 2}"))
        assertThat(checks.get("items").values().map { it.get("optionId").stringValue() }).contains(price.get("optionId").stringValue())
    }

    private fun awaitFirstItem(region: String): JsonNode {
        val deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos()
        var last = ""
        while (System.nanoTime() < deadline) {
            val response = get(
                "/api/properties?region=$region&checkin=${stay.checkin}&nights=${stay.nights}" +
                    "&adults=${stay.occupancy.adults}&children=${stay.occupancy.children}",
            )
            last = response.body()
            if (response.statusCode() == 200) {
                json.readTree(last).get("items").values().firstOrNull()?.let { return it }
            }
            Thread.sleep(500)
        }
        throw AssertionError("90초 안에 리스트에 숙소가 나타나지 않았다. 마지막 응답: $last")
    }

    private fun get(path: String): HttpResponse<String> = send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).header("X-Debug-Option", "true").GET().build(),
    )

    private fun post(path: String, body: String): HttpResponse<String> = send(
        HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
    )

    private fun send(request: HttpRequest) = http.send(request, HttpResponse.BodyHandlers.ofString())

    companion object {
        private const val ISOLATED_DB = 1

        @JvmStatic
        @DynamicPropertySource
        fun mockSupplierProperties(registry: DynamicPropertyRegistry) {
            // 같은 Redis 컨테이너를 쓰는 다른 테스트의 캐시된 컨텍스트가 수집 엔진을 계속 돌려 scorer를 쥐고 있을 수 있어 키 공간을 나눈다
            registry.add("spring.data.redis.database") { ISOLATED_DB }
            registry.add("metasearchlayer.config.seed") { MockSupplierFixture.SEED }
            registry.add("metasearchlayer.config.properties") { MockSupplierFixture.PROPERTIES }
            registry.add("metasearchlayer.config.regions") { MockSupplierFixture.REGIONS }
            registry.add("metasearchlayer.config.suppliers-dir") { MockSupplierFixture.profilesDir().toString() }
        }
    }
}
