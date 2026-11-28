package io.github.pkdgood.metasearchlayer.lab.audit

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test
import kotlin.math.exp

class TheoryTest {
    private val model = LegacyModel(callsPerListPage = 2.0, cacheHit = 0.7)
    private val limits = listOf(SupplierLimit(permits = 600, perSec = 60.0))

    @Test
    fun `M8 계산선은 요청 수와 모델로 손 계산한 값과 같다`() {
        // 600초 동안 리스트 1200건(2/초), 결제 확인 60건(0.1/초)
        // 2 × 2 × (1 − 0.7) + 0.1 = 1.3, 한도는 600 ÷ 60 = 10/초
        val calls = Theory.legacyCallsPerSec(listRequests = 1200, quoteRequests = 60, durationSec = 600.0, model = model)

        assertThat(calls).isCloseTo(1.3, Offset.offset(1e-9))
        assertThat(Theory.demandToBudget(calls, limits)).isCloseTo(0.13, Offset.offset(1e-9))
    }

    @Test
    fun `한도는 공급사마다 permits를 per초로 나눠 더한다`() {
        val two = limits + SupplierLimit(permits = 30, perSec = 1.0)

        assertThat(Theory.budgetPerSec(two)).isCloseTo(40.0, Offset.offset(1e-9))
    }

    @Test
    fun `demandToBudget에서 구한 listRps를 4절의 식에 되넣으면 같은 비율이 나온다`() {
        val listRps = Theory.listRpsFor(0.5, limits, scrollMean = 3.0, checkoutRatio = 0.01, model = model)

        // 3 × 2 × 0.3 + 0.01 = 1.81 호출/초 per listRps, 예산 10/초의 절반이 5
        assertThat(listRps).isCloseTo(5.0 / 1.81, Offset.offset(1e-9))
        val calls = listRps * 3.0 * 2.0 * 0.3 + listRps * 0.01
        assertThat(Theory.demandToBudget(calls, limits)).isCloseTo(0.5, Offset.offset(1e-9))
    }

    @Test
    fun `M9 이론 한계는 N, R, Δ로 손 계산한 값과 같다`() {
        // N = 1000, R = 5/초 → T = 200초. Δ = 0.005/초 → ΔT = 1 → (1 − e^-1) ÷ 1
        val f = Theory.theoreticalFreshness(n = 1000.0, r = 5.0, delta = 0.005)

        assertThat(f).isCloseTo(1 - exp(-1.0), Offset.offset(1e-12))
        assertThat(f).isCloseTo(0.6321205588, Offset.offset(1e-9))
    }

    @Test
    fun `변경이 없으면 이론 한계는 1이고 관측이 많을수록 높다`() {
        assertThat(Theory.theoreticalFreshness(100.0, 1.0, 0.0)).isEqualTo(1.0)
        assertThat(Theory.theoreticalFreshness(100.0, 10.0, 0.01)).isGreaterThan(Theory.theoreticalFreshness(100.0, 1.0, 0.01))
    }

    @Test
    fun `변경 빈도는 변경 수를 단위 수와 구간으로 나누고 대상이 걸치는 단위 수를 곱한다`() {
        // 변경 3600건, 단위 100개, 3600초 → 단위당 0.01/초. 대상 하나가 단위 4개에 걸치면 0.04
        assertThat(Theory.changeFrequency(3600, 100, 3600.0, 4.0)).isCloseTo(0.04, Offset.offset(1e-12))
    }
}
