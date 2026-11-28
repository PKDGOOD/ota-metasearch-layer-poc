package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import java.time.Instant

/** 예산을 확인하고 어댑터를 부른 뒤 결과를 바꿔 돌려준다(04 문서 5절). 공급사 호출은 모두 이것을 거친다. */
interface SupplierGateway {
    fun fetchRates(supplierId: SupplierId, request: RateRequest, budgetClass: BudgetClass): GatewayResult<List<Observation>>

    /** 항상 CHECKOUT 등급 */
    fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck>

    fun capabilities(supplierId: SupplierId): Capabilities
}

sealed interface GatewayResult<out T> {
    data class Ok<T>(val value: T) : GatewayResult<T>

    /** 예산이 없어 공급사를 부르지 않았다. */
    data object NoBudget : GatewayResult<Nothing>

    /** 공급사가 한도 초과나 차단을 알렸다. */
    data class Throttled(val blockedUntil: Instant?) : GatewayResult<Nothing>

    data class Failed(val kind: FailureKind, val detail: String) : GatewayResult<Nothing>
}
