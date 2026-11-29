package io.github.pkdgood.metasearchlayer.core.policy

/** 정책의 입력. demand는 수요 μ(단위 무관), changeRate는 변경 빈도 Δ(초당). 07 문서 7, 8절. */
data class PolicyTarget(val demand: Double, val changeRate: Double)

/**
 * 수집 정책의 갱신 빈도 계산(07 문서 9절). 순수 계산이라 core에 두고, app.sync의 일정 계산과
 * lab의 이론 한계 계산(08 문서)이 같은 구현을 쓴다. 구현은 WP POLICY가 넣는다.
 */
interface SyncPolicy {
    val name: String

    /**
     * 대상마다 초당 갱신 빈도. 반환 배열은 targets와 순서가 같다.
     * 모든 값은 0 이상 maxRate 이하이고, 합은 observationsPerSec 이하다.
     * 상한에 걸리는 대상이 없으면 합이 observationsPerSec와 같다(예산을 정확히 다 씀).
     */
    fun rates(targets: List<PolicyTarget>, observationsPerSec: Double, maxRate: Double): DoubleArray
}
