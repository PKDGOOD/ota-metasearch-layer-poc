package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.PriceEngine
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.SalesWindow
import io.github.pkdgood.metasearchlayer.mocksupplier.MockMetrics
import io.github.pkdgood.metasearchlayer.mocksupplier.SupplierRuntime
import io.github.pkdgood.metasearchlayer.mocksupplier.SupplierRuntimes
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.SupplierProfile
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.LocalDate
import java.util.random.RandomGenerator

@RestController
class DialectAController(
    private val runtimes: SupplierRuntimes,
    private val catalog: SeedCatalog,
    private val engine: PriceEngine,
    private val window: SalesWindow,
    private val clock: Clock,
    private val mapper: JsonMapper,
    private val random: RandomGenerator,
    private val signatures: SignatureVerifier,
    private val metrics: MockMetrics,
) {
    @PostMapping("/a/{sid}/rates", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun rates(@PathVariable sid: String, request: HttpServletRequest, @RequestBody(required = false) body: String?): ResponseEntity<Any> =
        serve(sid, "rates", request, body, ::parseRates) { profile, (hotelIds, stay, rateType) ->
            val supplierId = SupplierId(profile.id)
            val now = clock.millis()
            val results = hotelIds.distinct().flatMap { hotelId ->
                val propertyId = catalog.toService(supplierId, hotelId) ?: return@flatMap emptyList()
                if (window.position(stay.checkin, now) == SalesWindow.Position.BEYOND) {
                    return@flatMap listOf(RateItem(hotelId, available = false, version = 0))
                }
                val quote = engine.propertyQuote(supplierId, propertyId, rateType, stay, now)
                if (quote.sellable.isEmpty()) {
                    listOf(RateItem(hotelId, available = false, version = quote.version))
                } else {
                    quote.sellable.map { q ->
                        val ref = catalog.toSupplierOption(supplierId, q.option.optionId)!!
                        RateItem(hotelId, ref.roomId, ref.rateId, q.total, "KRW", true, quote.version)
                    }
                }
            }
            json(HttpStatus.OK, RatesResponse(results))
        }

    @PostMapping("/a/{sid}/price-check", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun priceCheck(@PathVariable sid: String, request: HttpServletRequest, @RequestBody(required = false) body: String?): ResponseEntity<Any> =
        serve(sid, "price_check", request, body, ::parsePriceCheck) { profile, query ->
            val runtime = runtimeOf(sid)!!
            val now = clock.millis()
            val key = "${query.hotelId}|${query.roomId}|${query.rateId}|${query.rateType.value}|${query.stay.key}"
            val record = runtime.priceChecks.pinOrIssue(key, now) {
                val supplierId = SupplierId(profile.id)
                // 판매 기간 밖은 엔진에 묻지 않고 판매 불가로 답한다
                val beyond = window.position(query.stay.checkin, now) == SalesWindow.Position.BEYOND
                val quote = if (beyond) null else engine.optionQuote(supplierId, catalog.option(query.optionId)!!, query.rateType, query.stay, now)
                PriceCheckRecord(
                    atMs = now, propertyId = query.propertyId.value, optionId = query.optionId.value,
                    rateType = query.rateType.value, stayKey = query.stay.key, available = quote?.available ?: false,
                    total = quote?.total, version = quote?.version ?: 0, validUntil = now + profile.priceCheckValidityMs,
                )
            }
            json(HttpStatus.OK, PriceCheckResponse(record.available, record.total, record.total?.let { "KRW" }, record.version, record.validUntil))
        }

    /**
     * 요청 하나의 처리 순서: 공급사 확인(404) -> 한도(429) -> 인증(401) -> 본문 검사(400, 지난 체크인 포함) -> 오류율(503) -> 지연 -> 응답.
     * 한도에서는 거부한 요청도 차감한다.
     */
    private fun <T : Any> serve(
        sid: String,
        endpoint: String,
        request: HttpServletRequest,
        body: String?,
        parse: (SupplierProfile, String?) -> T?,
        respond: (SupplierProfile, T) -> ResponseEntity<Any>,
    ): ResponseEntity<Any> {
        val start = System.nanoTime()
        val response = process(sid, request, body, parse, respond)
        if (runtimeOf(sid) != null) metrics.record(sid, endpoint, response.statusCode.value(), System.nanoTime() - start)
        return response
    }

    private fun <T : Any> process(
        sid: String,
        request: HttpServletRequest,
        body: String?,
        parse: (SupplierProfile, String?) -> T?,
        respond: (SupplierProfile, T) -> ResponseEntity<Any>,
    ): ResponseEntity<Any> {
        val runtime = runtimeOf(sid) ?: return json(HttpStatus.NOT_FOUND, ErrorResponse("NOT_FOUND"))
        val profile = runtime.profile
        // 거부한 요청도 한도에서 차감하므로 인증과 본문 검사보다 먼저 센다
        if (!runtime.limiter.hit(clock.millis(), runtime.chaos.limitPermits, profile.limit.perMs)) {
            return json(HttpStatus.TOO_MANY_REQUESTS, ErrorResponse("RATE_LIMITED"))
        }
        if (!signatures.verify(profile.authSecret, request)) return json(HttpStatus.UNAUTHORIZED, ErrorResponse("UNAUTHORIZED"))
        val parsed = parse(profile, body) ?: return badRequest()
        val chaos = runtime.chaos
        if (random.nextDouble() < chaos.errorRate) return json(HttpStatus.SERVICE_UNAVAILABLE, ErrorResponse("UNAVAILABLE"))
        delay(runtime)
        return respond(profile, parsed)
    }

    /** 방언 B의 공급사는 `/a` 경로로 부를 수 없다. */
    private fun runtimeOf(sid: String): SupplierRuntime? = runtimes[sid]?.takeIf { it.profile.dialect != SupplierProfile.DIALECT_B }

    private fun delay(runtime: SupplierRuntime) {
        val ms = runtime.latency.sampleMs(random, runtime.chaos.latencyMultiplier)
        if (ms > 0) Thread.sleep(ms)
    }

    private data class RatesQuery(val hotelIds: List<String>, val stay: StayQuery, val rateType: RateType)

    private fun parseRates(profile: SupplierProfile, body: String?): RatesQuery? {
        val request = parse(body, RatesRequest::class.java) ?: return null
        val hotelIds = request.hotelIds
        if (hotelIds.isNullOrEmpty() || hotelIds.size > profile.batchSize) return null
        val stay = stayOf(request.checkIn, request.nights, request.adults, request.children) ?: return null
        if (window.position(stay.checkin, clock.millis()) == SalesWindow.Position.PAST) return null
        val rateType = request.rateType?.takeIf { it in profile.rateTypes } ?: return null
        return RatesQuery(hotelIds, stay, RateType(rateType))
    }

    private data class PriceCheckQuery(
        val hotelId: String,
        val roomId: String,
        val rateId: String,
        val propertyId: PropertyId,
        val optionId: OptionId,
        val stay: StayQuery,
        val rateType: RateType,
    )

    private fun parsePriceCheck(profile: SupplierProfile, body: String?): PriceCheckQuery? {
        val request = parse(body, PriceCheckRequest::class.java) ?: return null
        val supplierId = SupplierId(profile.id)
        val hotelId = request.hotelId ?: return null
        val ref = SupplierOptionRef(hotelId, request.roomId ?: return null, request.rateId ?: return null)
        val (_, optionId) = catalog.toServiceOption(supplierId, ref) ?: return null
        val stay = stayOf(request.checkIn, request.nights, request.adults, request.children) ?: return null
        if (window.position(stay.checkin, clock.millis()) == SalesWindow.Position.PAST) return null
        val rateType = request.rateType?.takeIf { it in profile.rateTypes } ?: return null
        return PriceCheckQuery(hotelId, ref.roomId, ref.rateId, catalog.toService(supplierId, hotelId)!!, optionId, stay, RateType(rateType))
    }

    private fun stayOf(checkIn: String?, nights: Int?, adults: Int?, children: Int?): StayQuery? {
        if (checkIn == null || nights == null || adults == null || children == null) return null
        return try {
            StayQuery(LocalDate.parse(checkIn), nights, Occupancy(adults, children))
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun <T> parse(body: String?, type: Class<T>): T? {
        if (body.isNullOrBlank()) return null
        return try {
            mapper.readValue(body, type)
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun badRequest() = json(HttpStatus.BAD_REQUEST, ErrorResponse("BAD_REQUEST"))

    private fun json(status: HttpStatus, body: Any): ResponseEntity<Any> = ResponseEntity.status(status).body(body)
}
