package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.app.budget.BudgetClient
import io.github.pkdgood.metasearchlayer.app.budget.LimitSignal
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory

/**
 * 04 문서 5절. 예산을 확인하고, 어댑터를 부르고, 결과를 바꿔 지표와 함께 돌려준다.
 * 공급사가 한도 초과나 차단을 알리면 예산에 보고한다(한도 적응은 예산이 한다). 격벽은 하지 않는다(3단계).
 */
class DefaultSupplierGateway(
    private val adapterOf: (SupplierId) -> SupplierAdapter,
    private val budget: BudgetClient,
    private val meters: MeterRegistry,
) : SupplierGateway {
    override fun fetchRates(
        supplierId: SupplierId,
        request: RateRequest,
        budgetClass: BudgetClass,
    ): GatewayResult<List<Observation>> =
        call(supplierId, "rates", budgetClass) { adapterOf(supplierId).fetchRates(request) }

    override fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck> =
        call(supplierId, "price_check", BudgetClass.CHECKOUT) { adapterOf(supplierId).priceCheck(request) }

    override fun capabilities(supplierId: SupplierId): Capabilities = adapterOf(supplierId).capabilities

    private fun <T> call(
        supplierId: SupplierId,
        op: String,
        budgetClass: BudgetClass,
        invoke: () -> AdapterResult<T>,
    ): GatewayResult<T> {
        BrowseMarker.current()?.let {
            meters.counter("metasearchlayer_gateway_calls_on_browse_total", "endpoint", it).increment()
        }
        val result = if (budget.tryAcquire(supplierId, budgetClass)) convert(supplierId, invoke()) else GatewayResult.NoBudget
        meters.counter(
            "metasearchlayer_gateway_calls_total",
            "sid", supplierId.value, "op", op, "class", budgetClass.name, "outcome", outcomeOf(result),
        ).increment()
        return result
    }

    private fun <T> convert(supplierId: SupplierId, result: AdapterResult<T>): GatewayResult<T> =
        when (result) {
            is AdapterResult.Ok -> GatewayResult.Ok(result.value)
            is AdapterResult.Throttled -> {
                log.warn("[gateway] 공급사가 한도 초과를 알림: sid={}", supplierId.value)
                budget.report(supplierId, LimitSignal.Throttled)
                GatewayResult.Throttled(null)
            }
            is AdapterResult.Blocked -> {
                log.warn("[gateway] 공급사가 차단을 알림: sid={} until={}", supplierId.value, result.until)
                budget.report(supplierId, LimitSignal.Blocked(result.until))
                GatewayResult.Throttled(result.until)
            }
            is AdapterResult.Failed -> GatewayResult.Failed(result.kind, result.detail)
        }

    private fun outcomeOf(result: GatewayResult<*>): String =
        when (result) {
            is GatewayResult.Ok -> "ok"
            GatewayResult.NoBudget -> "no_budget"
            is GatewayResult.Throttled -> "throttled"
            is GatewayResult.Failed -> "failed"
        }

    private companion object {
        val log = LoggerFactory.getLogger(DefaultSupplierGateway::class.java)
    }
}
