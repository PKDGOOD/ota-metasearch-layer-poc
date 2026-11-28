package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

data class TruthOption(val available: Boolean, val total: Long?)

data class TruthChanges(val units: Long, val changes: Long)

/** mock 공급사가 그 가격 확인에 내준 응답 하나. 서비스 쪽 ID(03 문서 6절). */
data class PriceCheckRecord(
    val atMs: Long,
    val propertyId: String,
    val optionId: String,
    val rateType: String,
    val stayKey: String,
    val available: Boolean,
    val total: Long?,
)

/** mock 공급사의 관리용 API(03 문서 6절). 사후 대조의 정답이다. 테스트에서는 이 인터페이스를 스텁으로 쓴다. */
interface GroundTruth {
    fun option(
        supplierId: String, propertyId: String, roomTypeId: String, optionId: String,
        rateType: String, stayKey: String, atMs: Long,
    ): TruthOption

    /** 그 시각에 어느 공급사에서든 팔 수 있는 옵션이 하나라도 있는 숙소(서비스 쪽 ID) */
    fun bookable(regionId: String, stayKey: String, atMs: Long): Set<String>

    fun changes(supplierId: String, fromMs: Long, toMs: Long): TruthChanges

    fun priceChecks(supplierId: String, fromMs: Long, toMs: Long): List<PriceCheckRecord>
}

/** [GroundTruth]를 HTTP로 구현한다. `baseUrl`은 mock 공급사의 주소. */
class HttpGroundTruth(
    private val baseUrl: String,
    private val client: HttpClient = HttpClient.newHttpClient(),
    private val timeout: Duration = Duration.ofSeconds(30),
) : GroundTruth {
    private val mapper: JsonMapper = JsonMapper.builder()
        .addModule(kotlinModule())
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build()

    override fun option(
        supplierId: String, propertyId: String, roomTypeId: String, optionId: String,
        rateType: String, stayKey: String, atMs: Long,
    ): TruthOption {
        val stay = StayQuery.parse(stayKey)
        val node = get(
            "/admin/truth/option",
            "sid" to supplierId, "propertyId" to propertyId, "roomTypeId" to roomTypeId, "optionId" to optionId,
            "rateType" to rateType, "checkIn" to stay.checkin.toString(), "nights" to stay.nights.toString(),
            "adults" to stay.occupancy.adults.toString(), "children" to stay.occupancy.children.toString(),
            "at" to atMs.toString(),
        )
        return TruthOption(node.get("available").asBoolean(), node.get("total")?.takeIf { !it.isNull }?.asLong())
    }

    override fun bookable(regionId: String, stayKey: String, atMs: Long): Set<String> {
        val stay = StayQuery.parse(stayKey)
        val node = get(
            "/admin/truth/bookable",
            "region" to regionId, "checkIn" to stay.checkin.toString(), "nights" to stay.nights.toString(),
            "adults" to stay.occupancy.adults.toString(), "children" to stay.occupancy.children.toString(),
            "at" to atMs.toString(),
        )
        return node.get("propertyIds").values().map { it.asString() }.toSet()
    }

    override fun changes(supplierId: String, fromMs: Long, toMs: Long): TruthChanges {
        val node = get("/admin/truth/changes", "sid" to supplierId, "from" to fromMs.toString(), "to" to toMs.toString())
        return TruthChanges(node.get("units").asLong(), node.get("changes").asLong())
    }

    override fun priceChecks(supplierId: String, fromMs: Long, toMs: Long): List<PriceCheckRecord> {
        val node = get("/admin/price-checks", "sid" to supplierId, "from" to fromMs.toString(), "to" to toMs.toString())
        return node.get("items").values().map {
            PriceCheckRecord(
                atMs = it.get("atMs").asLong(),
                propertyId = it.get("propertyId").asString(),
                optionId = it.get("optionId").asString(),
                rateType = it.get("rateType").asString(),
                stayKey = it.get("stayKey").asString(),
                available = it.get("available").asBoolean(),
                total = it.get("total")?.takeIf { v -> !v.isNull }?.asLong(),
            )
        }
    }

    private fun get(path: String, vararg params: Pair<String, String>): JsonNode {
        val query = params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        val request = HttpRequest.newBuilder(URI.create("${baseUrl.trimEnd('/')}$path?$query")).timeout(timeout).GET().build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "관리용 API 오류: $path ${response.statusCode()} ${response.body()}" }
        return mapper.readTree(response.body())
    }
}
