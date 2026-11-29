package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.time.Duration

sealed interface FetchOutcome {
    /** 모든 요금 유형을 받아 발행했다. 숙소를 되돌리지 않는다. */
    data object Done : FetchOutcome

    /** 숙소를 되돌려야 한다. 워커는 [pauseMs]만큼 쉰다. */
    data class Retry(val pauseMs: Long) : FetchOutcome
}

/**
 * 셀 하나(조합 하나, 숙소 묶음)를 요금 유형마다 BACKGROUND로 조회해 관측을 발행한다(07 문서 4절).
 * 값은 저장소에 직접 쓰지 않는다. 반영은 발행된 이벤트를 받는 반영기의 일이다.
 */
class CellFetcher(
    private val gateway: SupplierGateway,
    private val publisher: ObservationPublisher,
    private val meters: MeterRegistry,
    private val timeout: Duration,
    private val latency: LatencyRecorder = LatencyRecorder { _, _ -> },
) {
    private val log = LoggerFactory.getLogger(CellFetcher::class.java)

    fun fetch(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>): FetchOutcome {
        for (rateType in gateway.capabilities(supplierId).rateTypes) {
            val request = RateRequest(stay, propertyIds, rateType, ObservationSource.SYNC, timeout)
            val startedAt = System.nanoTime()
            val result = gateway.fetchRates(supplierId, request, BudgetClass.BACKGROUND)
            // 예산이 없어 공급사를 부르지 않은 시도는 호출 시간에 넣지 않는다(07 문서 11절).
            if (result != GatewayResult.NoBudget) latency.record(supplierId, (System.nanoTime() - startedAt) / 1_000_000.0)
            record(supplierId, result, propertyIds.size)
            when (result) {
                is GatewayResult.Ok ->
                    if (!publisher.publish(result.value)) {
                        log.warn("[sync] 관측 발행 실패: sid={} stay={} rateType={}", supplierId.value, stay.key, rateType.value)
                        return FetchOutcome.Retry(0)
                    }

                GatewayResult.NoBudget -> return FetchOutcome.Retry(NO_BUDGET_PAUSE_MS)
                is GatewayResult.Throttled -> return FetchOutcome.Retry(THROTTLED_PAUSE_MS)
                is GatewayResult.Failed -> {
                    log.warn(
                        "[sync] 수집 호출 실패: sid={} stay={} rateType={} kind={}",
                        supplierId.value, stay.key, rateType.value, result.kind,
                    )
                    return FetchOutcome.Retry(0)
                }
            }
        }
        return FetchOutcome.Done
    }

    private fun record(supplierId: SupplierId, result: GatewayResult<*>, items: Int) {
        val outcome = when (result) {
            is GatewayResult.Ok -> "ok"
            GatewayResult.NoBudget -> "no_budget"
            is GatewayResult.Throttled -> "throttled"
            is GatewayResult.Failed -> "failed"
        }
        meters.counter("metasearchlayer_sync_calls_total", "sid", supplierId.value, "outcome", outcome).increment()
        // 예산이 없어 공급사를 부르지 않은 시도는 호출로 세지 않는다.
        if (result != GatewayResult.NoBudget) {
            meters.summary("metasearchlayer_sync_items_per_call", "sid", supplierId.value).record(items.toDouble())
        }
    }

    companion object {
        const val NO_BUDGET_PAUSE_MS = 500L
        const val THROTTLED_PAUSE_MS = 2000L
    }
}
