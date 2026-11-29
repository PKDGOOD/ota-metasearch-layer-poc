package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 등급별 칸의 크기(04 문서 1절). */
data class BudgetCaps(val checkout: Double, val detail: Double, val listWait: Double, val background: Double) {
    val total: Double get() = checkout + detail + listWait + background
}

/** 실효 한도의 하향과 회복 설정(04 문서 3.3절). */
data class AdaptParams(
    /** 실효 한도의 바닥 비율 */
    val minRatio: Double = 0.05,
    /** 회복 한 번에 올리는 비율 */
    val recoverStepRatio: Double = 0.05,
    val recoverIntervalMs: Long = 10_000,
    /** 이 시간 안의 두 번째 보고는 한도를 다시 낮추지 않는다. 비우면 lease-ttl-ms(BudgetParamsResolver가 채운다) */
    val cooldownMs: Long? = null,
    /** BLOCKED인데 풀리는 시각을 모를 때 쓰는 차단 시간 */
    val defaultBlockMs: Long = 60_000,
) {
    init {
        require(minRatio > 0 && minRatio <= 1) { "min-ratio는 0 초과 1 이하여야 한다: $minRatio" }
        require(recoverStepRatio > 0 && recoverStepRatio <= 1) { "recover-step-ratio는 0 초과 1 이하여야 한다: $recoverStepRatio" }
        require(recoverIntervalMs > 0) { "recover-interval-ms는 0보다 커야 한다: $recoverIntervalMs" }
        require((cooldownMs ?: 0) >= 0) { "cooldown-ms는 0 이상이어야 한다: $cooldownMs" }
        require(defaultBlockMs > 0) { "default-block-ms는 0보다 커야 한다: $defaultBlockMs" }
    }
}

/**
 * 토큰 버킷 설정값(04 문서 1절). `permits`, `perMs`는 능력 선언의 상한이고,
 * burst, ratePerSec, 칸 크기는 실효 한도 `p`로 계산한다(기본은 상한). Lua 스크립트와 같은 식이다.
 */
data class BudgetParams(
    val permits: Int,
    val perMs: Long,
    val windowAligned: Boolean,
    val checkoutFloor: Int,
    val detailShare: Double = DEFAULT_DETAIL_SHARE,
    val listWaitShare: Double = DEFAULT_LIST_WAIT_SHARE,
    val adapt: AdaptParams = AdaptParams(),
    /** 그 공급사의 요금 유형 수 T(능력 선언의 rateTypes 크기). DETAIL, LIST_WAIT 칸의 최소 크기(04 문서 1절) */
    val rateTypes: Int = 1,
) {
    init {
        require(permits >= 1) { "permits는 1 이상이어야 한다: $permits" }
        require(!windowAligned || permits >= 2) { "windowAligned 한도의 permits는 2 이상이어야 한다: $permits" }
        require(perMs > 0) { "per는 0보다 길어야 한다: ${perMs}ms" }
        require(rateTypes >= 1) { "rateTypes는 1 이상이어야 한다: $rateTypes" }
        require(checkoutFloor >= 0) { "checkoutFloor는 0 이상이어야 한다: $checkoutFloor" }
        require(detailShare >= 0 && listWaitShare >= 0 && detailShare + listWaitShare < 1) {
            "몫(detail=$detailShare, listWait=$listWaitShare)은 0 이상이고 합이 1 미만이어야 한다"
        }
    }

    val backgroundShare: Double get() = 1 - detailShare - listWaitShare

    /** windowAligned 한도의 구간 길이(밀리초). 아니면 null. 임대를 구간 경계에서 자르는 데 쓴다(04 문서 4절). */
    val alignedWindowMs: Long? get() = if (windowAligned) perMs else null

    private val perSec: Double get() = perMs / 1000.0

    fun burst(p: Int = permits): Int =
        if (windowAligned) max(1, min(floorEps(p / perSec), ceilEps(p / 4.0))) else max(1, min(floorEps(p / perSec), p))

    fun ratePerSec(p: Int = permits): Double =
        if (windowAligned) (p - burst(p)) / perSec else p / perSec

    fun caps(p: Int = permits): BudgetCaps {
        val burst = burst(p)
        val room = (burst - 1).toDouble()
        val capC = min(checkoutFloor.toDouble(), room)
        val capD = if (detailShare > 0) min(max(rateTypes.toDouble(), detailShare * burst), room - capC) else 0.0
        val capL = if (listWaitShare > 0) min(max(rateTypes.toDouble(), listWaitShare * burst), room - capC - capD) else 0.0
        return BudgetCaps(capC, capD, capL, burst - capC - capD - capL)
    }

    /** 실효 한도의 바닥(04 문서 3.3절) */
    fun minPermits(): Int = max(if (windowAligned) 2 else 1, ceilEps(permits * adapt.minRatio))

    /** 몫(또는 결제 최소치)이 0보다 큰데 칸이 0인 등급(04 문서 1절). */
    fun classesWithoutCap(): List<BudgetClass> {
        val caps = caps()
        return buildList {
            if (checkoutFloor > 0 && caps.checkout == 0.0) add(BudgetClass.CHECKOUT)
            if (detailShare > 0 && caps.detail == 0.0) add(BudgetClass.DETAIL)
            if (listWaitShare > 0 && caps.listWait == 0.0) add(BudgetClass.LIST_WAIT)
        }
    }

    companion object {
        const val DEFAULT_DETAIL_SHARE = 0.1
        const val DEFAULT_LIST_WAIT_SHARE = 0.15
        private const val EPS = 1e-9

        private fun floorEps(x: Double): Int = floor(x + EPS).toInt()

        private fun ceilEps(x: Double): Int = ceil(x - EPS).toInt()

        fun from(
            limit: LimitSpec.Rate,
            checkoutFloor: Int,
            detailShare: Double = DEFAULT_DETAIL_SHARE,
            listWaitShare: Double = DEFAULT_LIST_WAIT_SHARE,
            adapt: AdaptParams = AdaptParams(),
            rateTypes: Int = 1,
        ): BudgetParams = BudgetParams(
            permits = limit.permits,
            perMs = limit.per.toMillis(),
            windowAligned = limit.windowAligned,
            checkoutFloor = checkoutFloor,
            detailShare = detailShare,
            listWaitShare = listWaitShare,
            adapt = adapt,
            rateTypes = rateTypes,
        )
    }
}
