package io.github.pkdgood.metasearchlayer.core.policy

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.data.Offset
import org.assertj.core.data.Percentage
import org.junit.jupiter.api.Test

/** 07 문서 9절의 손 계산 예 E1. 시간당 단위로 적는다. */
internal val E1 = listOf(
    PolicyTarget(4.0, 1.0),
    PolicyTarget(1.0, 1.0),
    PolicyTarget(9.0, 4.0),
    PolicyTarget(1.0, 9.0),
)

/** 상대 오차 1e-6 안(07 문서 12절)에서 맞는지 본다. 기대가 0이면 정확히 0이어야 한다. */
internal fun assertRates(actual: DoubleArray, vararg expected: Double) {
    assertThat(actual).hasSize(expected.size)
    expected.forEachIndexed { i, e ->
        if (e == 0.0) assertThat(actual[i]).`as`("대상 $i").isEqualTo(0.0)
        else assertThat(actual[i]).`as`("대상 $i").isCloseTo(e, Percentage.withPercentage(1e-4))
    }
}

class SimplePoliciesTest {
    private val unbounded = Double.MAX_VALUE

    @Test
    fun `Y29 uniform은 모든 대상에 R을 N으로 나눈 값을 준다`() {
        val rates = UniformPolicy.rates(E1, 12.0, unbounded)

        assertRates(rates, 3.0, 3.0, 3.0, 3.0)
    }

    @Test
    fun `Y29 uniform에 상한을 걸면 1단계의 min-period 하한과 같다`() {
        // R/N = 3/s인데 상한(min-period 1초)이 1/s면 모두 상한이고 남는 예산은 쓰지 않는다
        val rates = UniformPolicy.rates(E1, 12.0, 1.0)

        assertRates(rates, 1.0, 1.0, 1.0, 1.0)
    }

    @Test
    fun `Y30 change-proportional은 변경 빈도에 비례한다`() {
        val rates = ChangeProportionalPolicy.rates(E1, 12.0, unbounded)

        assertRates(rates, 0.8, 0.8, 3.2, 7.2)
    }

    @Test
    fun `Y31 demand-only는 수요에 비례한다`() {
        val rates = DemandOnlyPolicy.rates(E1, 12.0, unbounded)

        assertRates(rates, 3.2, 0.8, 7.2, 0.8)
    }

    @Test
    fun `Y31 demand-only에서 수요가 0인 대상은 0이고 나머지가 예산을 나눠 가진다`() {
        val targets = listOf(PolicyTarget(0.0, 1.0)) + E1.drop(1)

        val rates = DemandOnlyPolicy.rates(targets, 12.0, unbounded)

        assertThat(rates[0]).isEqualTo(0.0)
        assertThat(rates.sum()).isCloseTo(12.0, Offset.offset(1e-9))
        assertRates(rates, 0.0, 12.0 / 11, 108.0 / 11, 12.0 / 11)
    }

    @Test
    fun `Y37 모든 수요가 0이면 demand-only도 uniform과 같다`() {
        val targets = E1.map { it.copy(demand = 0.0) }

        assertRates(DemandOnlyPolicy.rates(targets, 12.0, unbounded), 3.0, 3.0, 3.0, 3.0)
    }

    @Test
    fun `Y38 상한의 합이 R보다 작으면 모두 상한이고 합이 R보다 작다`() {
        val targets = E1.take(3)

        for (policy in listOf(UniformPolicy, ChangeProportionalPolicy, DemandOnlyPolicy)) {
            val rates = policy.rates(targets, 12.0, 2.0)

            assertRates(rates, 2.0, 2.0, 2.0)
            assertThat(rates.sum()).isLessThan(12.0)
        }
    }

    @Test
    fun `상한에 걸린 대상의 몫은 남은 대상이 나눠 가진다`() {
        // change-proportional, 상한 6: D(7.2)가 6에 고정되고 남은 6을 A, B, C가 1:1:4로 나눈다
        val rates = ChangeProportionalPolicy.rates(E1, 12.0, 6.0)

        assertRates(rates, 1.0, 1.0, 4.0, 6.0)
    }

    @Test
    fun `Y48 demand-only는 수요가 0인 대상에 남은 예산을 나누지 않는다`() {
        val targets = listOf(PolicyTarget(1.0, 1.0), PolicyTarget(0.0, 1.0))

        val rates = DemandOnlyPolicy.rates(targets, 2.0, 1.0)

        assertRates(rates, 1.0, 0.0)
        assertThat(rates.sum()).isEqualTo(1.0)
    }

    @Test
    fun `대상이 없거나 예산이 없으면 빈 배열이나 0이다`() {
        assertThat(UniformPolicy.rates(emptyList(), 1.0, 1.0)).isEmpty()
        assertRates(UniformPolicy.rates(E1, 0.0, 1.0), 0.0, 0.0, 0.0, 0.0)
    }

    @Test
    fun `Y39 이름으로 정책을 고르고 모르는 이름이면 실패한다`() {
        assertThat(SyncPolicies.byName("uniform")).isSameAs(UniformPolicy)
        assertThat(SyncPolicies.byName("demand-only").name).isEqualTo("demand-only")
        assertThatThrownBy { SyncPolicies.byName("unknown") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
