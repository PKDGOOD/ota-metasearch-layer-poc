package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.detail.DetailService
import io.github.pkdgood.metasearchlayer.app.detail.toResponse
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * 결제 확인. 공급사가 내준 값으로만 MATCH, CHANGED, SOLD_OUT을 답한다.
 * 저장소의 값으로 대신 답하는 경로가 없고, 그래서 이 클래스는 PriceStore를 알지 못한다.
 */
@Service
class DefaultQuoteService(
    private val gateway: SupplierGateway,
    private val catalog: Catalog,
    private val audit: AuditRecorder,
    private val publisher: ObservationPublisher,
    private val properties: CheckoutProperties,
    private val meters: MeterRegistry,
    private val clock: Clock,
    private val detail: DetailService,
) : QuoteService {
    private val log = LoggerFactory.getLogger(DefaultQuoteService::class.java)

    /** 이 인스턴스에서 진행 중인 공급사 확인. 같은 대상의 요청은 첫 요청의 결과를 함께 기다린다. */
    private val inFlight = ConcurrentHashMap<CheckKey, CompletableFuture<GatewayResult<PriceCheck>>>()

    /** 금액(displayedTotalMinor)은 공급사 호출과 무관하므로 키에 넣지 않는다. 판정은 요청마다 따로 한다. */
    private data class CheckKey(
        val supplierId: String,
        val propertyId: String,
        val roomTypeId: String,
        val optionId: String,
        val rateType: String,
        val stayKey: String,
    )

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
            withRefreshed(toOutcome(checkOnce(input), input), input)
        }!!

        count(sid, outcome)
        recordAudit(input, context, outcome)
        return outcome
    }

    private fun checkOnce(input: QuoteInput): GatewayResult<PriceCheck> {
        val key = CheckKey(
            input.supplierId.value, input.propertyId.value, input.roomTypeId.value,
            input.optionId.value, input.rateType.value, input.stay.key,
        )
        val mine = CompletableFuture<GatewayResult<PriceCheck>>()
        inFlight.putIfAbsent(key, mine)?.let { return it.join() }

        val result = try {
            gateway.priceCheck(input.supplierId, priceCheckRequest(input))
        } catch (e: Exception) {
            log.warn("[checkout] 게이트웨이 예외: sid={} error={}", key.supplierId, e.toString())
            GatewayResult.Failed(FailureKind.OTHER, e.toString())
        }
        mine.complete(result)
        inFlight.remove(key)
        publishSoldOut(input, result)
        return result
    }

    /** 1단계에서는 품절만 발행한다(06 문서 2절 4항). 금액이 바뀐 것은 다음 수집에 맡긴다. 실패해도 응답은 그대로다. */
    private fun publishSoldOut(input: QuoteInput, result: GatewayResult<PriceCheck>) {
        if (result !is GatewayResult.Ok || result.value.state != StockState.SOLD_OUT) return
        val check = result.value
        val observation = Observation(
            supplierId = input.supplierId,
            propertyId = input.propertyId,
            stay = input.stay,
            rateType = input.rateType,
            state = StockState.SOLD_OUT,
            options = emptyList(),
            version = check.version,
            requestedAt = check.requestedAt,
            source = ObservationSource.CHECKOUT,
        )
        val published = try {
            publisher.publish(listOf(observation))
        } catch (e: Exception) {
            log.warn("[checkout] 관측 발행 예외: sid={} error={}", input.supplierId.value, e.toString())
            return
        }
        if (!published) log.warn("[checkout] 관측 발행 실패: sid={} property={}", input.supplierId.value, input.propertyId.value)
    }

    /**
     * CHANGED, SOLD_OUT이면 숙소를 파는 모든 공급사를 다시 조회해 싣는다(06 문서 2.1). 판정은 이미 정해졌고 재조회 결과로 바꾸지 않는다.
     * 재조회가 예외로 끝나면(모르는 숙소, 저장소 장애) 판정은 그대로 두고 refreshed만 null로 둔다.
     */
    private fun withRefreshed(outcome: QuoteOutcome, input: QuoteInput): QuoteOutcome {
        if (outcome !is QuoteOutcome.Verified || outcome.response.result == "MATCH") return outcome
        val refreshed = try {
            detail.refreshAll(input.propertyId, input.stay).toResponse()
        } catch (e: Exception) {
            log.warn("[checkout] 전체 재조회 실패: property={} error={}", input.propertyId.value, e.toString())
            return outcome
        }
        return QuoteOutcome.Verified(outcome.response.copy(refreshed = refreshed))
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
            screenId = context.screenId,
            checkedAtMs = (outcome as? QuoteOutcome.Verified)?.response?.checkedAtMs,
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
