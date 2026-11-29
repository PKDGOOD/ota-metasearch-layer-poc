package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

@RestController
class QuoteController(private val quoteService: QuoteService) {
    @PostMapping("/api/checkout/quote")
    fun quote(
        @RequestBody request: QuoteRequest,
        @RequestHeader("X-Request-Id", required = false) requestId: String?,
        @RequestHeader("X-Client-Id", required = false) clientId: String?,
        @RequestHeader("X-Debug-Screen", required = false) screenId: String?,
    ): ResponseEntity<Any> {
        val input = toInput(request)
        val context = RequestContext(
            requestId = requestId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            clientId = clientId?.takeIf { it.isNotBlank() } ?: "anonymous",
            screenId = screenId?.takeIf { it.isNotBlank() },
        )
        return when (val outcome = quoteService.quote(input, context)) {
            is QuoteOutcome.Verified -> ResponseEntity.ok(outcome.response)
            is QuoteOutcome.Unverified ->
                ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(UnverifiedResponse(reason = outcome.reason, retryAfterMs = outcome.retryAfterMs))
        }
    }

    @ExceptionHandler(HttpMessageNotReadableException::class, InvalidQuoteRequest::class)
    fun badRequest(e: Exception): ResponseEntity<ErrorResponse> =
        ResponseEntity.badRequest().body(ErrorResponse("BAD_REQUEST", e.message ?: "요청 본문이 틀림"))

    @ExceptionHandler(QuoteTargetNotFound::class)
    fun notFound(e: QuoteTargetNotFound): ResponseEntity<ErrorResponse> =
        ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse("NOT_FOUND", e.message ?: "대상을 모름"))

    private fun toInput(r: QuoteRequest): QuoteInput {
        fun nonBlank(name: String, value: String): String {
            if (value.isBlank()) throw InvalidQuoteRequest("$name 이(가) 비었음")
            return value
        }
        if (r.displayedTotalMinor < 0) throw InvalidQuoteRequest("displayedTotalMinor가 음수임")
        val stay = try {
            StayQuery(LocalDate.parse(r.checkin), r.nights, Occupancy(r.adults, r.children))
        } catch (e: DateTimeParseException) {
            throw InvalidQuoteRequest("checkin 형식이 틀림: ${r.checkin}")
        } catch (e: IllegalArgumentException) {
            throw InvalidQuoteRequest(e.message ?: "조합 값이 틀림")
        }
        return QuoteInput(
            supplierId = SupplierId(nonBlank("supplierId", r.supplierId)),
            propertyId = PropertyId(nonBlank("propertyId", r.propertyId)),
            roomTypeId = RoomTypeId(nonBlank("roomTypeId", r.roomTypeId)),
            optionId = OptionId(nonBlank("optionId", r.optionId)),
            rateType = RateType(nonBlank("rateType", r.rateType)),
            stay = stay,
            displayedTotalMinor = r.displayedTotalMinor,
        )
    }
}

class InvalidQuoteRequest(message: String) : RuntimeException(message)
