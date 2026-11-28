package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import kotlin.math.max

/** 토큰 버킷 설정값(04 문서 1절). */
data class BudgetParams(
    val ratePerSec: Double,
    val burst: Int,
    val checkoutFloor: Int,
) {
    companion object {
        /**
         * 능력 선언의 한도에서 계산한다. burst는 1초 분량이고,
         * windowAligned면 가득 찬 버킷으로 구간이 시작되어도 구간 합이 permits를 넘지 않게 burst만큼 뺀다.
         */
        fun from(limit: LimitSpec.Rate, checkoutFloor: Int): BudgetParams {
            val perSec = limit.per.toMillis() / 1000.0
            val burst = max(1, (limit.permits / perSec).toInt())
            val effectivePermits = if (limit.windowAligned) limit.permits - burst else limit.permits
            return BudgetParams(effectivePermits / perSec, burst, checkoutFloor)
        }
    }
}
