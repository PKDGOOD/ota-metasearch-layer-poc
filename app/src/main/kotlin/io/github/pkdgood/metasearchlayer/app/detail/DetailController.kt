package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.audit.RequestIdentity
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import org.slf4j.MDC
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** `GET /api/properties/{propertyId}` (06 문서 4절) */
@RestController
class DetailController(
    private val service: DetailService,
    private val auditor: DetailAuditor,
    private val clock: Clock,
) {

    @GetMapping("/api/properties/{propertyId}")
    fun detail(
        @PathVariable propertyId: String,
        @RequestParam(required = false) checkin: String?,
        @RequestParam(required = false) nights: String?,
        @RequestParam(required = false) adults: String?,
        @RequestParam(required = false) children: String?,
        @RequestHeader("X-Request-Id", required = false) requestIdHeader: String?,
        @RequestHeader("X-Client-Id", required = false) clientIdHeader: String?,
        @RequestHeader("X-Debug-Screen", required = false) screenId: String?,
        @RequestHeader("X-Debug-Listed", required = false) listed: String?,
    ): DetailResponse {
        val atMs = clock.millis()
        val stay = parseStay(checkin, nights, adults, children)
        val clientId = RequestIdentity.clientId(clientIdHeader)

        val requestId = RequestIdentity.requestId(requestIdHeader)

        // 상한 초과 로그(09 문서 3절)가 요청 ID를 찍도록 서비스 호출 동안만 MDC에 둔다
        val view = MDC.putCloseable(DefaultDetailService.REQUEST_ID_KEY, requestId).use {
            service.detail(PropertyId(propertyId), stay, clientId)
        }
        val response = view.toResponse()

        auditor.record(requestId, atMs, clientId, screenId, listed, stay.key, view)
        return response
    }

    @ExceptionHandler(DetailApiException::class)
    fun onBadRequest(e: DetailApiException) = error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", e.message)

    @ExceptionHandler(UnknownProperty::class)
    fun onUnknownProperty(e: UnknownProperty) = error(HttpStatus.NOT_FOUND, "UNKNOWN_PROPERTY", e.message)

    @ExceptionHandler(StoreUnavailable::class)
    fun onStoreUnavailable(e: StoreUnavailable) = error(HttpStatus.SERVICE_UNAVAILABLE, "STORE_UNAVAILABLE", e.message)

    private fun error(status: HttpStatus, code: String, message: String?): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(status).body(mapOf("error" to code, "message" to (message ?: code)))

    private fun parseStay(checkin: String?, nights: String?, adults: String?, children: String?): StayQuery {
        val date = try {
            LocalDate.parse(checkin.orBadRequest("checkin"))
        } catch (e: DateTimeParseException) {
            throw DetailApiException("checkin 형식이 yyyy-MM-dd가 아님")
        }
        val today = LocalDate.now(clock)
        if (date.isBefore(today) || date.isAfter(today.plusDays(MAX_CHECKIN_DAYS))) {
            throw DetailApiException("checkin은 오늘부터 ${MAX_CHECKIN_DAYS}일 이내여야 한다")
        }
        val n = nights.orBadRequest("nights").toIntOrNull()?.takeIf { it in 1..7 } ?: throw DetailApiException("nights는 1..7")
        val a = adults.orBadRequest("adults").toIntOrNull()?.takeIf { it in 1..8 } ?: throw DetailApiException("adults는 1..8")
        val c = (children ?: "0").toIntOrNull()?.takeIf { it in 0..6 } ?: throw DetailApiException("children은 0..6")
        return StayQuery(date, n, Occupancy(a, c))
    }

    private fun String?.orBadRequest(name: String): String =
        this?.takeIf { it.isNotBlank() } ?: throw DetailApiException("$name 값이 필요하다")

    companion object {
        private const val MAX_CHECKIN_DAYS = 180L
    }
}

class DetailApiException(message: String) : RuntimeException(message)
