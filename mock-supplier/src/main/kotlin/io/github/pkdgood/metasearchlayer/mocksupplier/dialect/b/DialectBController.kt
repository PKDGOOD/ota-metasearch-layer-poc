package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.b

import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.mocksupplier.MockMetrics
import io.github.pkdgood.metasearchlayer.mocksupplier.SupplierRuntime
import io.github.pkdgood.metasearchlayer.mocksupplier.SupplierRuntimes
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.PriceEngine
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.SalesWindow
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.SupplierProfile
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.random.RandomGenerator

private const val ENDPOINT = "availability"

/**
 * 방언 B의 요금 조회(03 문서 8절). 숙소 하나씩 `GET`으로 묻고 중첩 응답을 주며, 오류도 200으로 답한다.
 */
@RestController
class DialectBController(
    private val runtimes: SupplierRuntimes,
    private val catalog: SeedCatalog,
    private val engine: PriceEngine,
    private val window: SalesWindow,
    private val clock: Clock,
    private val random: RandomGenerator,
    private val metrics: MockMetrics,
) {
    private class Reply(val response: ResponseEntity<Any>, val outcome: String)

    @GetMapping("/b/{sid}/availability")
    fun availability(@PathVariable sid: String, request: HttpServletRequest): ResponseEntity<Any> {
        val start = System.nanoTime()
        val runtime = runtimeOf(sid) ?: return json(HttpStatus.NOT_FOUND, error("NOT_FOUND", "Unknown supplier."))
        val reply = process(runtime, request)
        metrics.record(sid, ENDPOINT, reply.outcome, System.nanoTime() - start)
        return reply.response
    }

    /**
     * 처리 순서: 차단 중인지 -> 제한기 -> 인증 -> 파라미터(지난 체크인 포함) -> 오류율(503) -> 값 계산 -> 지연 -> 응답.
     * 값은 요청을 받은 시각의 값이고 지연은 그 뒤에 흉내 낸다.
     */
    private fun process(runtime: SupplierRuntime, request: HttpServletRequest): Reply {
        val profile = runtime.profile
        val admission = runtime.blockGate.admit(runtime.limiter, clock.millis(), runtime.chaos.limitPermits, profile.limit.perMs, profile.blockForMs)
        when (admission) {
            Admission.BLOCKED -> return limited("blocked")
            Admission.EXCEEDED -> return limited("rate_limited")
            Admission.ADMITTED -> Unit
        }
        if (request.getHeader(API_KEY) != profile.auth.key) {
            return Reply(ok(error("INVALID_API_KEY", "The API key is missing or invalid.")), "unauthorized")
        }
        val query = parse(request) ?: return Reply(ok(error("INVALID_PARAMETER", "A parameter is missing or invalid.")), "bad_request")
        if (random.nextDouble() < runtime.chaos.errorRate) {
            val response = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.TEXT_PLAIN).body<Any>("Service Unavailable")
            return Reply(response, "unavailable")
        }
        val offers = offersOf(profile, query)
        delay(runtime)
        return Reply(ok(AvailabilityResponse(AvailabilityData(offers))), "ok")
    }

    private fun limited(outcome: String) =
        Reply(ok(error("RATE_LIMIT_EXCEEDED", "Too many requests. Access is suspended.")), outcome)

    private data class Query(val hotel: String, val stay: StayQuery)

    private fun parse(request: HttpServletRequest): Query? {
        val hotel = request.getParameterValues("hotel")?.singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val arrival = LocalDate.parse(request.getParameter("arrival"))
            val departure = LocalDate.parse(request.getParameter("departure"))
            val nights = ChronoUnit.DAYS.between(arrival, departure).toInt()
            val occupancy = Occupancy(request.getParameter("adults").toInt(), request.getParameter("children").toInt())
            Query(hotel, StayQuery(arrival, nights, occupancy)).takeIf { window.position(arrival, clock.millis()) != SalesWindow.Position.PAST }
        } catch (e: RuntimeException) {
            null
        }
    }

    /** 팔 수 있는 요금만 싣는다. 모르는 숙소와 품절은 같은 빈 목록이다. */
    private fun offersOf(profile: SupplierProfile, query: Query): List<HotelOffer> {
        val supplierId = SupplierId(profile.id)
        val propertyId = catalog.toService(supplierId, query.hotel) ?: return emptyList()
        if (window.position(query.stay.checkin, clock.millis()) == SalesWindow.Position.BEYOND) return emptyList()
        val quote = engine.propertyQuote(supplierId, propertyId, RateType("A"), query.stay, clock.millis())
        val rooms = quote.sellable
            .map { q -> catalog.toSupplierOption(supplierId, q.option.optionId)!! to q.total!! }
            .groupBy({ (ref, _) -> ref.roomId }, { (ref, total) -> rateOffer(ref.rateId, total) })
            .map { (roomCode, rates) -> RoomOffer(roomCode, rates) }
        return if (rooms.isEmpty()) emptyList() else listOf(HotelOffer(query.hotel, rooms))
    }

    /** `tax = 총액 - round(총액 / 1.1)`, `amount = 총액 - tax`. KRW는 소수 자리가 없어 소수부는 늘 `.00`이다. */
    private fun rateOffer(rateCode: String, total: Long): RateOffer {
        val tax = total - (20 * total + 11) / 22
        return RateOffer(rateCode, "${total - tax}.00", "$tax.00", "KRW")
    }

    private fun delay(runtime: SupplierRuntime) {
        val ms = runtime.latency.sampleMs(random, runtime.chaos.latencyMultiplier)
        if (ms > 0) Thread.sleep(ms)
    }

    /** 방언 A의 공급사는 `/b` 경로로 부를 수 없다. */
    private fun runtimeOf(sid: String): SupplierRuntime? = runtimes[sid]?.takeIf { it.profile.dialect == SupplierProfile.DIALECT_B }

    private fun error(code: String, message: String) = ErrorResponseB(ErrorDetail(code, message))

    private fun ok(body: Any): ResponseEntity<Any> = json(HttpStatus.OK, body)

    private fun json(status: HttpStatus, body: Any): ResponseEntity<Any> =
        ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body)

    private companion object {
        const val API_KEY = "X-Api-Key"
    }
}
