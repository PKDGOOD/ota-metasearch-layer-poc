package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.boot.context.properties.ConfigurationProperties

/** 설정 접두사 `metasearchlayer.budget`(04 문서 1절, 4절). */
@ConfigurationProperties("metasearchlayer.budget")
data class BudgetProperties(
    /** BACKGROUND 임대가 유효한 시간(밀리초) */
    val leaseTtlMs: Long = 2000,
    /** 결제 확인을 위해 남겨 두는 토큰 수의 기본값 */
    val checkoutFloor: Int = 2,
    /** 공급사 ID별로 기본값을 덮어쓴다 */
    val checkoutFloorBySupplier: Map<String, Int> = emptyMap(),
    /** 채워지는 토큰 중 DETAIL, LIST_WAIT의 몫 */
    val share: Share = Share(),
    /** 한도 적응(04 문서 3.3절). `metasearchlayer.budget.adapt.*` */
    val adapt: AdaptParams = AdaptParams(),
) {
    data class Share(
        val detail: Double = BudgetParams.DEFAULT_DETAIL_SHARE,
        val listWait: Double = BudgetParams.DEFAULT_LIST_WAIT_SHARE,
    ) {
        init {
            require(detail >= 0 && listWait >= 0 && detail + listWait < 1) {
                "metasearchlayer.budget.share(detail=$detail, list-wait=$listWait)는 0 이상이고 합이 1 미만이어야 한다"
            }
        }
    }

    init {
        require(checkoutFloor >= 0) { "metasearchlayer.budget.checkout-floor는 0 이상이어야 한다: $checkoutFloor" }
        checkoutFloorBySupplier.forEach { (sid, floor) ->
            require(floor >= 0) { "metasearchlayer.budget.checkout-floor-by-supplier.${sid}는 0 이상이어야 한다: $floor" }
        }
    }

    /** cooldown을 비워 두면 lease-ttl-ms를 쓴다(04 문서 3.3절) */
    fun adaptParams(): AdaptParams = adapt.copy(cooldownMs = adapt.cooldownMs ?: leaseTtlMs)

    fun checkoutFloorOf(supplierId: SupplierId): Int = checkoutFloorBySupplier[supplierId.value] ?: checkoutFloor
}
