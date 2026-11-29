package io.github.pkdgood.metasearchlayer.app.adapter.b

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
import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** 공급사 프로필(03 문서 3절)에서 방언 B 어댑터가 쓰는 값. */
data class DialectBConfig(
    val supplierId: SupplierId,
    val batchSize: Int,
    val rateTypes: List<RateType>,
    val limit: LimitSpec,
    val blockFor: Duration,
    val baseUrl: String,
    val key: String,
)

/**
 * 방언 B 어댑터(03 문서 8절). `GET`과 쿼리 문자열, 숙소 하나씩, 중첩 응답, 오류도 200으로 답한다.
 * 품절은 응답에서 빠지는 것으로 알리고(A12), 버전이 없어 요청 직전의 시각을 쓰며(A8), 가격 확인은 요금 조회 한 번으로 대신한다(A11).
 * 다시 시도하지 않고(A2), 예산과 저장소를 알지 못하며(A10), 상태가 없다(A9).
 */
class DialectBAdapter(
    private val config: DialectBConfig,
    private val mapping: SupplierIdMapping,
    private val clock: Clock,
    meterRegistry: MeterRegistry,
    private val http: HttpClient = HttpClient.newHttpClient(),
) : SupplierAdapter {
    init {
        require(config.batchSize == 1) { "방언 B의 batchSize는 1이어야 한다: ${config.batchSize}" }
        require(config.rateTypes == listOf(RATE_TYPE)) { "방언 B의 rateTypes는 [A] 하나여야 한다: ${config.rateTypes}" }
    }

    override val supplierId: SupplierId = config.supplierId

    override val capabilities = Capabilities(
        batchSize = config.batchSize,
        rateTypes = config.rateTypes,
        limit = config.limit,
        priceCheck = PriceCheckSupport.ViaRates,
        providesVersion = false,
    )

    private val unmapped = meterRegistry.counter("metasearchlayer.adapter.unmapped", "sid", supplierId.value)
    private val mapper = JsonMapper.builder().build()

    override fun fetchRates(request: RateRequest): AdapterResult<List<Observation>> {
        require(request.propertyIds.isNotEmpty()) { "propertyIds가 비어 있다" }
        require(request.propertyIds.size <= capabilities.batchSize) {
            "묶음 크기 초과: ${request.propertyIds.size} > ${capabilities.batchSize}"
        }
        require(request.rateType in capabilities.rateTypes) { "지원하지 않는 요금 유형: ${request.rateType.value}" }

        val propertyId = request.propertyIds.single()
        val hotelCode = mapping.toSupplier(supplierId, propertyId)
        if (hotelCode == null) {
            unmapped.increment()
            return AdapterResult.Ok(emptyList())
        }
        return availability(hotelCode, request.stay, request.timeout) { parsed, requestedAt ->
            countUnmappedOtherHotels(parsed, hotelCode)
            val offers = parsed.offers.filter { it.hotelCode == hotelCode }
            val observation = when {
                hotelCode !in parsed.hotelCodes -> observation(request, propertyId, StockState.SOLD_OUT, emptyList(), requestedAt)
                else -> {
                    val options = offers.mapNotNull { optionOf(it, request.rateType, requestedAt) }
                    // 응답에 있는 숙소의 옵션을 하나도 바꾸지 못하면 판단할 수 없다(A12)
                    if (options.isEmpty()) null else observation(request, propertyId, StockState.AVAILABLE, options, requestedAt)
                }
            }
            AdapterResult.Ok(listOfNotNull(observation))
        }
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
        return availability(ref.propertyId, request.stay, request.timeout) { parsed, requestedAt ->
            val offer = parsed.offers.firstOrNull { it.matches(ref) }
            val check = if (offer == null) {
                PriceCheck(StockState.SOLD_OUT, null, null, requestedAt.toEpochMilli(), null, requestedAt)
            } else {
                PriceCheck(StockState.AVAILABLE, offer.total, CURRENCY, requestedAt.toEpochMilli(), null, requestedAt)
            }
            AdapterResult.Ok(check)
        }
    }

    private class Offer(val hotelCode: String, val roomCode: String, val rateCode: String, val total: Long) {
        fun matches(ref: SupplierOptionRef) = hotelCode == ref.propertyId && roomCode == ref.roomId && rateCode == ref.rateId
    }

    /** 성공 응답의 내용. [hotelCodes]는 응답에 실린 숙소, [offers]는 그 숙소들의 요금을 편 것이다. */
    private class Parsed(val hotelCodes: Set<String>, val offers: List<Offer>)

    private fun <T> availability(
        hotelCode: String,
        stay: StayQuery,
        timeout: Duration,
        onOk: (Parsed, Instant) -> AdapterResult<T>,
    ): AdapterResult<T> {
        return try {
            val requestedAt = clock.instant()
            val httpRequest = HttpRequest.newBuilder(availabilityUri(hotelCode, stay))
                .timeout(timeout)
                .header("X-Api-Key", config.key)
                .GET()
                .build()
            val response = http.send(httpRequest, HttpResponse.BodyHandlers.ofString())
            // 차단 시각은 응답을 받은 시각에서 센다(02 문서 `Blocked.until`)
            val respondedAt = clock.instant()
            when (val status = response.statusCode()) {
                200 -> parseEnvelope(response.body(), respondedAt) { onOk(it, requestedAt) }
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

    private fun availabilityUri(hotelCode: String, stay: StayQuery): URI {
        val query = listOf(
            "hotel" to hotelCode,
            "arrival" to stay.checkin.toString(),
            "departure" to stay.checkin.plusDays(stay.nights.toLong()).toString(),
            "adults" to stay.occupancy.adults.toString(),
            "children" to stay.occupancy.children.toString(),
        ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        return URI.create("${config.baseUrl.trimEnd('/')}/b/${supplierId.value}/availability?$query")
    }

    /** `status`로 성공과 오류를 가른다. 오류 코드는 03 문서 8절의 표대로 옮긴다. */
    private fun <T> parseEnvelope(body: String, respondedAt: Instant, onOk: (Parsed) -> AdapterResult<T>): AdapterResult<T> {
        val root = mapper.readTree(body)
        if (root == null || !root.isObject) return malformed("본문이 객체가 아니다")
        return when (root.text("status")) {
            "ok" -> parseData(root.get("data"))?.let(onOk) ?: malformed("data가 깨졌다")
            "error" -> when (val code = root.get("error")?.text("code")) {
                "RATE_LIMIT_EXCEEDED" -> AdapterResult.Blocked(respondedAt.plus(config.blockFor))
                "INVALID_API_KEY" -> AdapterResult.Failed(FailureKind.AUTH, code)
                "INVALID_PARAMETER" -> AdapterResult.Failed(FailureKind.OTHER, code)
                else -> malformed("모르는 오류 코드: $code")
            }
            else -> malformed("status가 없거나 모르는 값이다")
        }
    }

    /** 항목 하나라도 깨졌으면 null이다(A7). */
    private fun parseData(data: JsonNode?): Parsed? {
        val hotels = data?.get("hotels")?.takeIf { it.isArray } ?: return null
        val codes = mutableSetOf<String>()
        val offers = mutableListOf<Offer>()
        for (hotel in hotels) {
            val hotelCode = hotel.text("code") ?: return null
            val rooms = hotel.get("rooms")?.takeIf { it.isArray } ?: return null
            codes += hotelCode
            for (room in rooms) {
                val roomCode = room.text("roomCode") ?: return null
                val rates = room.get("rates")?.takeIf { it.isArray } ?: return null
                for (rate in rates) {
                    val rateCode = rate.text("rateCode") ?: return null
                    val total = totalOf(rate) ?: return null
                    offers += Offer(hotelCode, roomCode, rateCode, total)
                }
            }
        }
        return Parsed(codes, offers)
    }

    /** `amount + tax`를 10진수로 더해 최소 단위로 바꾼다. 통화가 KRW가 아니거나 최소 단위로 떨어지지 않으면 null. */
    private fun totalOf(rate: JsonNode): Long? {
        if (rate.text("currency") != CURRENCY) return null
        val amount = rate.text("amount")?.takeIf(DECIMAL::matches)?.let(::BigDecimal) ?: return null
        val tax = rate.text("tax")?.takeIf(DECIMAL::matches)?.let(::BigDecimal) ?: return null
        return try {
            (amount + tax).longValueExact()
        } catch (e: ArithmeticException) {
            null
        }
    }

    /** 응답에 있는 다른 숙소 가운데 매핑에 없는 것은 숙소마다 하나씩 센다. 매핑은 되지만 요청하지 않은 숙소는 버리기만 한다. */
    private fun countUnmappedOtherHotels(parsed: Parsed, requested: String) {
        val count = parsed.hotelCodes.count { it != requested && mapping.toService(supplierId, it) == null }
        if (count > 0) unmapped.increment(count.toDouble())
    }

    private fun optionOf(offer: Offer, rateType: RateType, requestedAt: Instant): OptionPrice? {
        val mapped = mapping.toServiceOption(supplierId, SupplierOptionRef(offer.hotelCode, offer.roomCode, offer.rateCode))
        if (mapped == null) {
            unmapped.increment()
            return null
        }
        return OptionPrice(mapped.first, mapped.second, rateType, offer.total, CURRENCY, requestedAt.toEpochMilli())
    }

    private fun observation(
        request: RateRequest,
        propertyId: PropertyId,
        state: StockState,
        options: List<OptionPrice>,
        requestedAt: Instant,
    ) = Observation(
        supplierId, propertyId, request.stay, request.rateType, state, options, requestedAt.toEpochMilli(), requestedAt, request.source,
    )

    private fun malformed(detail: String) = AdapterResult.Failed(FailureKind.MALFORMED, detail)

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isString }?.stringValue()

    private companion object {
        /** 2단계는 KRW만(01 문서) */
        const val CURRENCY = "KRW"
        val RATE_TYPE = RateType("A")
        val DECIMAL = Regex("\\d+(\\.\\d+)?")
    }
}
