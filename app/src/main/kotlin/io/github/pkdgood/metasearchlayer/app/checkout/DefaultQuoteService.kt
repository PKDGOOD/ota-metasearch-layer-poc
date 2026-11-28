package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

/**
 * 결제 확인. 공급사가 내준 값으로만 MATCH, CHANGED, SOLD_OUT을 답한다.
 * 저장소의 값으로 대신 답하는 경로가 없고, 그래서 이 클래스는 PriceStore를 알지 못한다.
 */
@Service
class DefaultQuoteService(
    private val gateway: SupplierGateway,
    private val catalog: Catalog,
    private val audit: AuditRecorder,
    private val properties: CheckoutProperties,
    private val meters: MeterRegistry,
    private val clock: Clock,
) : QuoteService {
    private val log = LoggerFactory.getLogger(DefaultQuoteService::class.java)

    override fun quote(input: QuoteInput, context: RequestContext): QuoteOutcome {
        val property = catalog.property(input.propertyId)
            ?: throw QuoteTargetNotFound("모르는 숙소: ${input.propertyId.value}")
        if (input.supplierId !in property.suppliers) {
            throw QuoteTargetNotFound("숙소 ${input.propertyId.value}를 팔지 않는 공급사: ${input.supplierId.value}")
        }

        val sid = input.supplierId.value
        val timer = Timer.builder("metasearchlayer_quote_seconds").tag("sid", sid)
            .publishPercentileHistogram().register(meters)
        val outcome = timer.recordCallable {
            val result = gateway.priceCheck(input.supplierId, priceCheckRequest(input))
            toOutcome(result, input)
        }!!

        count(sid, outcome)
        recordAudit(input, context, outcome)
        return outcome
    }

    private fun priceCheckRequest(input: QuoteInput) = PriceCheckRequest(
        propertyId = input.propertyId,
        roomTypeId = input.roomTypeId,
        optionId = input.optionId,
        rateType = input.rateType,
        stay = input.stay,
        timeout = Duration.ofMillis(properties.timeoutMs),
    )

    private fun toOutcome(result: GatewayResult<PriceCheck>, input: QuoteInput): QuoteOutcome = when (result) {
        is GatewayResult.Ok -> verified(result.value, input)
        GatewayResult.NoBudget -> unverified("NO_BUDGET")
        is GatewayResult.Throttled -> unverified("SUPPLIER_THROTTLED")
        is GatewayResult.Failed ->
            if (result.kind == FailureKind.TIMEOUT) unverified("TIMEOUT") else unverified("SUPPLIER_FAILED")
    }

    private fun verified(check: PriceCheck, input: QuoteInput): QuoteOutcome {
        val checkedAtMs = check.requestedAt.toEpochMilli()
        val validUntilMs = check.validUntil?.toEpochMilli()
        if (check.state == StockState.SOLD_OUT) {
            return QuoteOutcome.Verified(QuoteResponse("SOLD_OUT", null, check.currency, checkedAtMs, validUntilMs))
        }
        val total = checkNotNull(check.totalMinor) { "AVAILABLE인데 금액이 없음" }
        val result = if (total == input.displayedTotalMinor) "MATCH" else "CHANGED"
        return QuoteOutcome.Verified(QuoteResponse(result, total, check.currency, checkedAtMs, validUntilMs))
    }

    private fun unverified(reason: String) = QuoteOutcome.Unverified(reason, RETRY_AFTER_MS)

    private fun count(sid: String, outcome: QuoteOutcome) {
        val (result, reason) = when (outcome) {
            is QuoteOutcome.Verified -> outcome.response.result to "none"
            is QuoteOutcome.Unverified -> "UNVERIFIED" to outcome.reason
        }
        meters.counter("metasearchlayer_quote_total", "sid", sid, "result", result, "reason", reason).increment()
    }

    private fun recordAudit(input: QuoteInput, context: RequestContext, outcome: QuoteOutcome) {
        val record = QuoteRecord(
            requestId = context.requestId,
            atMs = clock.millis(),
            clientId = context.clientId,
            supplierId = input.supplierId.value,
            propertyId = input.propertyId.value,
            roomTypeId = input.roomTypeId.value,
            optionId = input.optionId.value,
            rateType = input.rateType.value,
            stayKey = input.stay.key,
            displayedTotalMinor = input.displayedTotalMinor,
            result = when (outcome) {
                is QuoteOutcome.Verified -> outcome.response.result
                is QuoteOutcome.Unverified -> "UNVERIFIED"
            },
            reason = (outcome as? QuoteOutcome.Unverified)?.reason,
            totalMinor = (outcome as? QuoteOutcome.Verified)?.response?.totalMinor,
            validUntilMs = (outcome as? QuoteOutcome.Verified)?.response?.validUntilMs,
        )
        try {
            audit.quote(record)
        } catch (e: Exception) {
            log.warn("[checkout] 대조용 기록 발행 실패: requestId={} error={}", context.requestId, e.toString())
        }
    }

    private companion object {
        const val RETRY_AFTER_MS = 1000L
    }
}
