package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.PriceEngine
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
    private val clock: Clock,
    private val mapper: JsonMapper,
    private val random: RandomGenerator,
    private val signatures: SignatureVerifier,
) {
    @PostMapping("/a/{sid}/rates", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun rates(@PathVariable sid: String, request: HttpServletRequest, @RequestBody(required = false) body: String?): ResponseEntity<Any> =
        serve(sid, request, body, ::parseRates) { profile, (hotelIds, stay, rateType) ->
            val supplierId = SupplierId(profile.id)
            val now = clock.millis()
            val results = hotelIds.distinct().flatMap { hotelId ->
                val propertyId = catalog.toService(supplierId, hotelId) ?: return@flatMap emptyList()
                val quote = engine.propertyQuote(supplierId, propertyId, rateType, stay, now)
                if (quote.sellable.isEmpty()) {
                    listOf(RateItem(hotelId, available = false, version = quote.version))
                } else {
                    quote.sellable.map { q ->
                        val ref = catalog.toSupplierOption(supplierId, q.option.optionId)!!
                        RateItem(hotelId, ref.roomId, ref.rateId, q.total, "KRW", true, q.version)
                    }
                }
            }
            json(HttpStatus.OK, RatesResponse(results))
        }

    /**
     * 요청 하나의 처리 순서: 공급사 확인(404) -> 한도(429) -> 인증(401) -> 본문 검사(400) -> 오류율(503) -> 지연 -> 응답.
     * 한도에서는 거부한 요청도 차감한다.
     */
    private fun <T : Any> serve(
        sid: String,
        request: HttpServletRequest,
        body: String?,
        parse: (SupplierProfile, String?) -> T?,
        respond: (SupplierProfile, T) -> ResponseEntity<Any>,
    ): ResponseEntity<Any> {
        val runtime = runtimes[sid] ?: return json(HttpStatus.NOT_FOUND, ErrorResponse("NOT_FOUND"))
        val profile = runtime.profile
        // 거부한 요청도 한도에서 차감하므로 인증과 본문 검사보다 먼저 센다
        if (!runtime.limiter.hit(clock.millis(), runtime.chaos.limitPermits, profile.limit.perMs)) {
            return json(HttpStatus.TOO_MANY_REQUESTS, ErrorResponse("RATE_LIMITED"))
        }
        if (!signatures.verify(profile.auth.secret, request)) return json(HttpStatus.UNAUTHORIZED, ErrorResponse("UNAUTHORIZED"))
        val parsed = parse(profile, body) ?: return badRequest()
        val chaos = runtime.chaos
        if (random.nextDouble() < chaos.errorRate) return json(HttpStatus.SERVICE_UNAVAILABLE, ErrorResponse("UNAVAILABLE"))
        delay(runtime)
        return respond(profile, parsed)
    }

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
        val rateType = request.rateType?.takeIf { it in profile.rateTypes } ?: return null
        return RatesQuery(hotelIds, stay, RateType(rateType))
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
