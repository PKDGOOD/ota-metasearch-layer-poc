package io.github.pkdgood.metasearchlayer.app.adapter.a

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierIdMapping
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef
import io.micrometer.core.instrument.MeterRegistry
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 공급사 프로필(03 문서 3절)에서 방언 A 어댑터가 쓰는 값. */
data class DialectAConfig(
    val supplierId: SupplierId,
    val batchSize: Int,
    val rateTypes: List<RateType>,
    val limit: LimitSpec,
    val priceCheckValidity: Duration,
    val baseUrl: String,
    val key: String,
    val secret: String,
)

/**
 * 방언 A 어댑터(03 문서 4절). HMAC 서명 헤더, JSON 요청과 응답.
 * 다시 시도하지 않고(A2), 예산과 저장소를 알지 못한다(A10). 인증은 요청마다 서명하므로 상태가 없다(A9).
 */
class DialectAAdapter(
    private val config: DialectAConfig,
    private val mapping: SupplierIdMapping,
    private val clock: Clock,
    meterRegistry: MeterRegistry,
    private val http: HttpClient = HttpClient.newHttpClient(),
) : SupplierAdapter {
    override val supplierId: SupplierId = config.supplierId

    override val capabilities = Capabilities(
        batchSize = config.batchSize,
        rateTypes = config.rateTypes,
        limit = config.limit,
        priceCheck = PriceCheckSupport.Dedicated(config.priceCheckValidity),
        providesVersion = true,
    )

    private val unmapped = meterRegistry.counter("metasearchlayer.adapter.unmapped", "sid", supplierId.value)
    private val mapper = JsonMapper.builder().build()

    override fun fetchRates(request: RateRequest): AdapterResult<List<Observation>> {
        require(request.propertyIds.isNotEmpty()) { "propertyIds가 비어 있다" }
        require(request.propertyIds.size <= capabilities.batchSize) {
            "묶음 크기 초과: ${request.propertyIds.size} > ${capabilities.batchSize}"
        }
        require(request.rateType in capabilities.rateTypes) { "지원하지 않는 요금 유형: ${request.rateType.value}" }

        val hotelIds = request.propertyIds.mapNotNull { mapping.toSupplier(supplierId, it) }
        unmapped.increment((request.propertyIds.size - hotelIds.size).toDouble())
        if (hotelIds.isEmpty()) return AdapterResult.Ok(emptyList())

        val body = stayBody(request.stay, request.rateType) + ("hotelIds" to hotelIds)
        return post("rates", body, request.timeout) { root, requestedAt -> parseRates(root, request, hotelIds.toSet(), requestedAt) }
    }

    override fun priceCheck(request: PriceCheckRequest): AdapterResult<PriceCheck> {
        require(request.rateType in capabilities.rateTypes) { "지원하지 않는 요금 유형: ${request.rateType.value}" }
        val ref = mapping.toSupplierOption(supplierId, request.optionId)
        if (ref == null) {
            unmapped.increment()
            return AdapterResult.Failed(FailureKind.OTHER, "공급사 쪽 ID로 바꾸지 못함: ${request.optionId.value}")
        }
        require(mapping.toSupplier(supplierId, request.propertyId) == ref.propertyId) {
            "propertyId가 optionId와 맞지 않음: ${request.propertyId.value}, ${request.optionId.value}"
        }
        require(mapping.toServiceOption(supplierId, ref)?.first == request.roomTypeId) {
            "roomTypeId가 optionId와 맞지 않음: ${request.roomTypeId.value}, ${request.optionId.value}"
        }
        val body = stayBody(request.stay, request.rateType) +
            mapOf("hotelId" to ref.propertyId, "roomId" to ref.roomId, "rateId" to ref.rateId)
        return post("price-check", body, request.timeout) { root, requestedAt -> parsePriceCheck(root, requestedAt) }
    }

    private fun stayBody(stay: StayQuery, rateType: RateType): Map<String, Any> = mapOf(
        "checkIn" to stay.checkin.toString(),
        "nights" to stay.nights,
        "adults" to stay.occupancy.adults,
        "children" to stay.occupancy.children,
        "rateType" to rateType.value,
    )

    private fun <T> post(
        endpoint: String,
        body: Map<String, Any>,
        timeout: Duration,
        parse: (JsonNode, Instant) -> AdapterResult<T>,
    ): AdapterResult<T> {
        return try {
            val uri = URI.create("${config.baseUrl.trimEnd('/')}/a/${supplierId.value}/$endpoint")
            val requestedAt = clock.instant()
            val timestamp = requestedAt.epochSecond
            val httpRequest = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("X-Timestamp", timestamp.toString())
                .header("X-Signature", sign(timestamp, "POST", uri.path))
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build()
            val response = http.send(httpRequest, HttpResponse.BodyHandlers.ofString())
            when (val status = response.statusCode()) {
                200 -> {
                    val root = mapper.readTree(response.body())
                    if (root == null || root.isMissingNode || root.isNull) malformed("본문이 비어 있다") else parse(root, requestedAt)
                }
                429 -> AdapterResult.Throttled(null)
                401 -> AdapterResult.Failed(FailureKind.AUTH, "401")
                in 500..599 -> AdapterResult.Failed(FailureKind.SERVER_ERROR, "status=$status")
                else -> AdapterResult.Failed(FailureKind.OTHER, "status=$status")
            }
        } catch (e: HttpTimeoutException) {
            AdapterResult.Failed(FailureKind.TIMEOUT, e.message ?: "timeout")
        } catch (e: IOException) {
            AdapterResult.Failed(FailureKind.CONNECT, e.message ?: e.javaClass.simpleName)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            AdapterResult.Failed(FailureKind.OTHER, "interrupted")
        } catch (e: tools.jackson.core.JacksonException) {
            AdapterResult.Failed(FailureKind.MALFORMED, e.originalMessage ?: "JSON 해석 실패")
        } catch (e: RuntimeException) {
            AdapterResult.Failed(FailureKind.OTHER, e.javaClass.simpleName + ": " + e.message)
        }
    }

    private fun sign(timestamp: Long, method: String, path: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(config.secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal("$timestamp\n$method\n$path".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private class RateItem(
        val hotelId: String,
        val available: Boolean,
        val version: Long,
        val roomId: String?,
        val rateId: String?,
        val total: Long?,
        val currency: String?,
    )

    private fun parseRates(root: JsonNode, request: RateRequest, requested: Set<String>, requestedAt: Instant): AdapterResult<List<Observation>> {
        val results = root.get("results")
        if (results == null || !results.isArray) return malformed("results가 배열이 아니다")
        val items = mutableListOf<RateItem>()
        for (node in results) {
            items += parseItem(node) ?: return malformed("깨진 항목: $node")
        }

        val observations = items.groupBy { it.hotelId }.mapNotNull { (hotelId, hotelItems) ->
            val propertyId = mapping.toService(supplierId, hotelId)
            if (propertyId == null) {
                unmapped.increment(hotelItems.size.toDouble())
                return@mapNotNull null
            }
            // 매핑은 되지만 이번 요청의 숙소가 아니면 버린다. 매핑 실패가 아니므로 세지 않는다.
            if (hotelId !in requested) return@mapNotNull null
            observationOf(request, propertyId, hotelItems, requestedAt)
        }
        return AdapterResult.Ok(observations)
    }

    private fun observationOf(
        request: RateRequest,
        propertyId: PropertyId,
        items: List<RateItem>,
        requestedAt: Instant,
    ): Observation? {
        val options = items.filter { it.available }.mapNotNull { item ->
            val ref = SupplierOptionRef(item.hotelId, item.roomId!!, item.rateId!!)
            val mapped = mapping.toServiceOption(supplierId, ref)
            if (mapped == null) unmapped.increment()
            mapped?.let { (roomTypeId, optionId) ->
                OptionPrice(roomTypeId, optionId, request.rateType, item.total!!, item.currency!!, item.version)
            }
        }
        val state = when {
            options.isNotEmpty() -> StockState.AVAILABLE
            items.any { !it.available } -> StockState.SOLD_OUT
            else -> return null
        }
        val version = if (state == StockState.AVAILABLE) options.maxOf { it.version } else items.maxOf { it.version }
        return Observation(supplierId, propertyId, request.stay, request.rateType, state, options, version, requestedAt, request.source)
    }

    private fun parseItem(node: JsonNode): RateItem? {
        val hotelId = node.text("hotelId") ?: return null
        val available = node.get("available")?.takeIf { it.isBoolean }?.booleanValue() ?: return null
        val version = node.long("version") ?: return null
        if (!available) return RateItem(hotelId, false, version, null, null, null, null)
        return RateItem(
            hotelId, true, version,
            roomId = node.text("roomId") ?: return null,
            rateId = node.text("rateId") ?: return null,
            total = node.long("total")?.takeIf { it >= 0 } ?: return null,
            currency = node.text("currency")?.takeIf { it == CURRENCY } ?: return null,
        )
    }

    private fun parsePriceCheck(root: JsonNode, requestedAt: Instant): AdapterResult<PriceCheck> {
        val available = root.get("available")?.takeIf { it.isBoolean }?.booleanValue() ?: return malformed("available")
        val version = root.long("version") ?: return malformed("version")
        val validUntil = root.long("validUntil")?.let(Instant::ofEpochMilli) ?: return malformed("validUntil")
        if (!available) {
            return AdapterResult.Ok(PriceCheck(StockState.SOLD_OUT, null, null, version, validUntil, requestedAt))
        }
        val total = root.long("total")?.takeIf { it >= 0 } ?: return malformed("total")
        val currency = root.text("currency")?.takeIf { it == CURRENCY } ?: return malformed("currency")
        return AdapterResult.Ok(PriceCheck(StockState.AVAILABLE, total, currency, version, validUntil, requestedAt))
    }

    private fun malformed(detail: String) = AdapterResult.Failed(FailureKind.MALFORMED, detail)

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isString }?.stringValue()

    private fun JsonNode.long(field: String): Long? = get(field)?.takeIf { it.isIntegralNumber && it.canConvertToLong() }?.longValue()

    private companion object {
        /** 1단계는 KRW만(01 문서) */
        const val CURRENCY = "KRW"
    }
}
