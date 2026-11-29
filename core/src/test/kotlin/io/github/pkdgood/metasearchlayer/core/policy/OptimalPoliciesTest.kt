package io.github.pkdgood.metasearchlayer.core.policy

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.assertj.core.data.Percentage
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.pow
import kotlin.math.sqrt

/** 07 문서 9절의 손 계산 예 E2. R = 시간당 6. */
private val E2 = listOf(
    PolicyTarget(2.0, 1.0),
    PolicyTarget(4.0, 2.0),
    PolicyTarget(6.0, 1.0),
    PolicyTarget(1.25, 4.0),
)

class OptimalPoliciesTest {
    private val unbounded = Double.MAX_VALUE

    @Test
    fun `Y32 E1의 binary-optimal은 D를 포기하고 3, 1, 8, 0을 준다`() {
        val rates = BinaryOptimalPolicy.rates(E1, 12.0, unbounded)

        assertRates(rates, 3.0, 1.0, 8.0, 0.0)
        assertThat(rates.sum()).isCloseTo(12.0, Offset.offset(1e-9))
    }

    @Test
    fun `Y32 binary-optimal의 목적함수 값은 E1의 참고 값이다`() {
        val rates = BinaryOptimalPolicy.rates(E1, 12.0, unbounded)

        val objective = E1.indices.sumOf { E1[it].demand * rates[it] / (rates[it] + E1[it].changeRate) } / E1.sumOf { it.demand }

        assertThat(objective).isCloseTo(0.6333, Offset.offset(1e-4))
    }

    @Test
    fun `Y33 E1에서 상한 6이면 C를 6에 고정하고 남은 예산으로 다시 푼다`() {
        val rates = BinaryOptimalPolicy.rates(E1, 12.0, 6.0)

        assertRates(rates, 13.0 / 3, 5.0 / 3, 6.0, 0.0)
        assertThat(rates.sum()).isCloseTo(12.0, Offset.offset(1e-9))
    }

    @Test
    fun `Y34 E2의 harmonic-optimal은 모든 대상에 0보다 큰 빈도를 주고 1, 2, 2, 1이다`() {
        val rates = HarmonicOptimalPolicy.rates(E2, 6.0, unbounded)

        assertRates(rates, 1.0, 2.0, 2.0, 1.0)
        assertThat(rates.toList()).allMatch { it > 0.0 }
        assertThat(rates.sum()).isCloseTo(6.0, Offset.offset(1e-6))
    }

    @Test
    fun `Y35 E2의 binary-optimal은 D를 포기하고 나머지에 나눈다`() {
        val rates = BinaryOptimalPolicy.rates(E2, 6.0, unbounded)

        val lambda = (24 + 12 * sqrt(3.0)) / 100
        assertThat(lambda).isCloseTo(0.44785, Offset.offset(1e-5))
        // 스펙의 값은 소수점 넷째 자리까지 적힌 것이라 그 자리까지 본다
        listOf(1.1132, 2.2265, 2.6603, 0.0).forEachIndexed { i, e -> assertThat(rates[i]).isCloseTo(e, Offset.offset(5e-5)) }
        assertThat(rates.sum()).isCloseTo(6.0, Offset.offset(1e-9))
        // 활성 집합의 식 ρ = √(μΔ/λ) − Δ와도 맞는다
        assertThat(rates[0]).isCloseTo(sqrt(2.0 * 1.0 / lambda) - 1.0, Offset.offset(1e-9))
    }

    @Test
    fun `Y36 무작위 대상 1000개에서도 두 최적 정책의 합이 R이고 모든 값이 0 이상이다`() {
        val random = Random(20261129)
        val targets = List(1000) { PolicyTarget(random.nextDouble() * 10 + 1e-3, 10.0.pow(random.nextDouble() * 3 - 2)) }

        for (policy in listOf(BinaryOptimalPolicy, HarmonicOptimalPolicy)) {
            val rates = policy.rates(targets, 50.0, unbounded)

            assertThat(rates.sum()).`as`(policy.name).isCloseTo(50.0, Percentage.withPercentage(1e-6))
            assertThat(rates.toList()).allMatch { it >= 0.0 }
        }
    }

    @Test
    fun `Y36 무작위 대상에서 상한을 걸어도 상한을 넘지 않고 합이 R이다`() {
        val random = Random(7)
        val targets = List(300) { PolicyTarget(random.nextDouble() * 10 + 1e-3, 10.0.pow(random.nextDouble() * 3 - 2)) }

        for (policy in listOf(BinaryOptimalPolicy, HarmonicOptimalPolicy)) {
            val rates = policy.rates(targets, 50.0, 0.5)

            assertThat(rates.max()).`as`(policy.name).isLessThanOrEqualTo(0.5)
            assertThat(rates.sum()).`as`(policy.name).isCloseTo(50.0, Percentage.withPercentage(1e-6))
        }
    }

    @Test
    fun `Y37 모든 수요가 0이면 두 최적 정책도 uniform과 같다`() {
        val targets = E1.map { it.copy(demand = 0.0) }

        for (policy in listOf(BinaryOptimalPolicy, HarmonicOptimalPolicy)) {
            assertRates(policy.rates(targets, 12.0, unbounded), 3.0, 3.0, 3.0, 3.0)
        }
    }

    @Test
    fun `Y38 상한의 합이 R보다 작으면 두 최적 정책도 모두 상한이다`() {
        val targets = E2.take(3)

        for (policy in listOf(BinaryOptimalPolicy, HarmonicOptimalPolicy)) {
            val rates = policy.rates(targets, 12.0, 2.0)

            assertRates(rates, 2.0, 2.0, 2.0)
        }
    }

    @Test
    fun `Y48 수요 1, 0, 변경 빈도 1, 1, R 2, 상한 1이면 두 최적 정책 모두 1, 0이다`() {
        val targets = listOf(PolicyTarget(1.0, 1.0), PolicyTarget(0.0, 1.0))

        for (policy in listOf(BinaryOptimalPolicy, HarmonicOptimalPolicy)) {
            val rates = policy.rates(targets, 2.0, 1.0)

            assertRates(rates, 1.0, 0.0)
            assertThat(rates.sum()).isEqualTo(1.0)
        }
    }

    @Test
    fun `Y49 harmonic-optimal은 수요가 2의 -66제곱이어도 0이 아닌 값을 낸다`() {
        val demand = 2.0.pow(-66)

        val rho = HarmonicOptimalPolicy.rhoOf(demand, 1.0, 0.5)

        // 유리화 전의 꼴 (−Δ + √(Δ² + 4μΔ/λ)) ÷ 2은 Double에서 0이 된다
        val naive = (-1.0 + sqrt(1.0 + 4 * demand / 0.5)) / 2
        assertThat(naive).isEqualTo(0.0)
        assertThat(rho).isCloseTo(2.0.pow(-65), Percentage.withPercentage(1e-4))
        assertThat(rho).isCloseTo(2.71e-20, Percentage.withPercentage(0.5))
    }

    @Test
    fun `수요가 아주 작은 대상이 섞여도 harmonic-optimal은 그 대상에 0보다 큰 빈도를 준다`() {
        val targets = E2 + PolicyTarget(2.0.pow(-66), 1.0)

        val rates = HarmonicOptimalPolicy.rates(targets, 6.0, unbounded)

        assertThat(rates.last()).isGreaterThan(0.0)
        assertThat(rates.sum()).isCloseTo(6.0, Percentage.withPercentage(1e-6))
    }

    @Test
    fun `극단 입력에서도 harmonic-optimal의 값에 NaN이 없고 합이 R이다`() {
        val targets = listOf(
            PolicyTarget(1e-300, 1e-300),
            PolicyTarget(1e300, 1e300),
            PolicyTarget(2.0.pow(-66), 1e10),
            PolicyTarget(1.0, 1.0),
        )

        for (budget in listOf(1e-12, 1.0, 1e12)) {
            val rates = HarmonicOptimalPolicy.rates(targets, budget, unbounded)

            assertThat(rates.toList()).allMatch { !it.isNaN() && it >= 0.0 }
            assertThat(rates.sum()).isCloseTo(budget, Percentage.withPercentage(1e-3))
        }
        assertThat(HarmonicOptimalPolicy.rhoOf(1.0, 1.0, 0.0)).isEqualTo(0.0)
    }

    @Test
    fun `Y39 다섯 정책이 모두 이름으로 골라진다`() {
        assertThat(SyncPolicies.names)
            .containsExactly("uniform", "change-proportional", "demand-only", "binary-optimal", "harmonic-optimal")
        assertThat(SyncPolicies.byName("harmonic-optimal")).isSameAs(HarmonicOptimalPolicy)
    }
}
