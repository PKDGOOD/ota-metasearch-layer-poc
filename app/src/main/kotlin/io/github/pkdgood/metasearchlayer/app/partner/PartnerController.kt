package io.github.pkdgood.metasearchlayer.app.partner

import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit

/** `POST /api/partner/availability` (06 문서 5절) */
@RestController
class PartnerController(
    private val service: PartnerService,
    private val demandSignals: DemandSignals,
    private val clock: Clock,
    props: PartnerProperties,
    meters: MeterRegistry,
) {
    // 버킷 경계 deadline-ms ÷ 1000초(08 문서 2.2). 판정 N1이 이 경계의 버킷 수를 쓴다.
    private val timer = Timer.builder("metasearchlayer.partner")
        .publishPercentileHistogram()
        .serviceLevelObjectives(Duration.ofMillis(props.deadlineMs))
        .register(meters)

    @PostMapping("/api/partner/availability")
    fun availability(
        @RequestBody request: PartnerRequest,
        @RequestHeader("X-Client-Id", required = false) clientIdHeader: String?,
    ): PartnerResponse {
        val started = System.nanoTime()
        try {
            val ids = parseIds(request.propertyIds)
            val stay = parseStay(request)
            val clientId = clientIdHeader?.takeIf { it.isNotBlank() } ?: "anonymous"
            demandSignals.record(clientId, DemandChannel.PARTNER, stay, null, ids)
            return PartnerResponse(service.availability(ids, stay))
        } finally {
            timer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS)
        }
    }

    @ExceptionHandler(PartnerApiException::class)
    fun onApiException(e: PartnerApiException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(e.status).body(mapOf("error" to e.code, "message" to (e.message ?: e.code)))

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun onUnreadable(e: HttpMessageNotReadableException): ResponseEntity<Map<String, String>> =
        ResponseEntity.badRequest().body(mapOf("error" to "BAD_REQUEST", "message" to "요청 본문을 읽을 수 없다"))

    private fun parseIds(raw: List<String>?): List<PropertyId> {
        if (raw == null || raw.size !in 1..MAX_PROPERTIES) throw badRequest("propertyIds는 1..${MAX_PROPERTIES}개")
        if (raw.any { it.isBlank() }) throw badRequest("propertyIds에 빈 값이 있다")
        if (raw.toSet().size != raw.size) throw badRequest("propertyIds에 중복이 있다")
        return raw.map(::PropertyId)
    }

    private fun parseStay(r: PartnerRequest): StayQuery {
        val checkin = r.checkin?.takeIf { it.isNotBlank() } ?: throw badRequest("checkin 값이 필요하다")
        val date = try {
            LocalDate.parse(checkin)
        } catch (e: DateTimeParseException) {
            throw badRequest("checkin 형식이 yyyy-MM-dd가 아님")
        }
        val today = LocalDate.now(clock)
        if (date.isBefore(today) || date.isAfter(today.plusDays(MAX_CHECKIN_DAYS))) {
            throw badRequest("checkin은 오늘부터 ${MAX_CHECKIN_DAYS}일 이내여야 한다")
        }
        val nights = r.nights?.takeIf { it in 1..7 } ?: throw badRequest("nights는 1..7")
        val adults = r.adults?.takeIf { it in 1..8 } ?: throw badRequest("adults는 1..8")
        val children = (r.children ?: 0).takeIf { it in 0..6 } ?: throw badRequest("children은 0..6")
        return StayQuery(date, nights, Occupancy(adults, children))
    }

    private fun badRequest(message: String) = PartnerApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", message)

    companion object {
        private const val MAX_PROPERTIES = 20
        private const val MAX_CHECKIN_DAYS = 180L
    }
}
