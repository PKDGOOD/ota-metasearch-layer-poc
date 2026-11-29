package io.github.pkdgood.metasearchlayer.lab.audit

import kotlin.math.exp

/** 공급사 한도. 초당 허용 수는 `permits ÷ perSec`다. */
data class SupplierLimit(val permits: Int, val perSec: Double) {
    val perSecond: Double get() = permits / perSec
}

/** 기존 방식(요청마다 공급사를 부르는 방식)의 호출 모델. 설정의 `legacyModel`. */
data class LegacyModel(
    val callsPerListPage: Double,
    val cacheHit: Double,
    /** 2단계. 상세 한 번이 일으키는 호출 수(`auto`면 공급사 `share`의 합으로 풀어 넣는다). 상세 요청이 없으면 쓰이지 않는다 */
    val callsPerDetail: Double = 0.0,
    /** 2단계. 서버 간 조회 한 번이 일으키는 호출 수 */
    val callsPerPartnerRequest: Double = 1.0,
)

/** 계산선과 이론 한계(08 문서 4절과 6절). */
object Theory {
    /**
     * 계산선: 실제 들어온 요청 수를 4절의 식에 넣은 값(2단계에서 상세와 서버 간 조회가 더해졌다. 둘이 0이면 1단계 식과 같다).
     * (리스트/초 × callsPerListPage + 상세/초 × callsPerDetail + 서버 간 조회/초 × callsPerPartnerRequest) × (1 − cacheHit) + 결제 확인/초
     */
    fun legacyCallsPerSec(
        listRequests: Long, quoteRequests: Long, durationSec: Double, model: LegacyModel,
        detailRequests: Long = 0, partnerRequests: Long = 0,
    ): Double {
        require(durationSec > 0) { "실행 시간은 0보다 커야 한다" }
        val listPerSec = listRequests / durationSec
        val quotePerSec = quoteRequests / durationSec
        val detailPerSec = detailRequests / durationSec
        val partnerPerSec = partnerRequests / durationSec
        val legacyCalls = listPerSec * model.callsPerListPage + detailPerSec * model.callsPerDetail + partnerPerSec * model.callsPerPartnerRequest
        return legacyCalls * (1 - model.cacheHit) + quotePerSec
    }

    fun budgetPerSec(limits: Collection<SupplierLimit>): Double = limits.sumOf { it.perSecond }

    fun demandToBudget(callsPerSec: Double, limits: Collection<SupplierLimit>): Double = callsPerSec / budgetPerSec(limits)

    /**
     * `demandToBudget`에서 첫 페이지 기준 리스트 도착 수(`listRps`)를 거꾸로 구한다(08 문서 4.1의 식).
     * 상세와 서버 간 조회가 0이면 1단계 식과 같다. `detailOnly`의 요청은 들어가지 않는다(따로 주는 양이다).
     */
    fun listRpsFor(
        demandToBudget: Double, limits: Collection<SupplierLimit>, scrollMean: Double, checkoutRatio: Double, model: LegacyModel,
        detailRatio: Double = 0.0, dwellMeanSec: Double = 0.0, repollSec: Double = 1.0, partnerRatio: Double = 0.0,
    ): Double {
        val detailPerUser = detailRatio * (1 + dwellMeanSec / repollSec)
        val partnerPerUser = scrollMean * partnerRatio / (1 - partnerRatio)
        val legacyPerUser = scrollMean * model.callsPerListPage + detailPerUser * model.callsPerDetail + partnerPerUser * model.callsPerPartnerRequest
        val callsPerListRps = legacyPerUser * (1 - model.cacheHit) + checkoutRatio
        return demandToBudget * budgetPerSec(limits) / callsPerListRps
    }

    /** 대상 하나의 변경 빈도(초당). 변경 수 ÷ 단위 수 ÷ 구간 초 × 대상 하나가 걸치는 단위 수. */
    fun changeFrequency(changes: Long, units: Long, durationSec: Double, unitsPerTarget: Double): Double {
        require(units > 0 && durationSec > 0) { "단위 수와 구간은 0보다 커야 한다" }
        return changes.toDouble() / units / durationSec * unitsPerTarget
    }

    /**
     * `uniform` 정책의 이론 한계. 대상 수 `n`, 초당 관측 수 `r`, 대상 하나의 변경 빈도 `delta`(초당)일 때
     * `T = n ÷ r`, `(1 − exp(−Δ·T)) ÷ (Δ·T)`. 변경이 없으면(Δ = 0) 1이다.
     */
    fun theoreticalFreshness(n: Double, r: Double, delta: Double): Double {
        require(n > 0 && r > 0 && delta >= 0) { "n, r는 0보다 크고 delta는 0 이상이어야 한다" }
        val x = delta * (n / r)
        return if (x == 0.0) 1.0 else (1 - exp(-x)) / x
    }
}
