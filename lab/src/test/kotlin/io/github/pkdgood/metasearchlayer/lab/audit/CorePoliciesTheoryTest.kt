package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.policy.PolicyTarget
import io.github.pkdgood.metasearchlayer.lab.corePolicies
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test

/** 실행기가 연결하는 실제 `core.policy` 구현으로 08 문서 M29의 값이 나오는지 확인한다. */
class CorePoliciesTheoryTest {
    /** 07 문서 E1: (μ, Δ) = A(4, 1), B(1, 1), C(9, 4), D(1, 9). 시간 단위 */
    private val e1 = listOf(PolicyTarget(4.0, 1.0), PolicyTarget(1.0, 1.0), PolicyTarget(9.0, 4.0), PolicyTarget(1.0, 9.0))

    @Test
    fun `M29 실제 binary-optimal과 uniform 구현으로도 E1은 0점6333과 0점5238이다`() {
        val limit = TheoreticalLimit.compute(mapOf("S1" to SupplierTargets(e1, 12.0)), corePolicies, "uniform", maxRate = 1_000.0)

        assertThat(limit.binaryOptimal).isCloseTo(0.6333, Offset.offset(0.0001))
        assertThat(limit.running).isCloseTo(0.5238, Offset.offset(0.0001))
        assertThat(limit.note).isNull()
    }

    @Test
    fun `정책 이름 다섯 개를 모두 찾고 모르는 이름은 오류다`() {
        listOf("uniform", "change-proportional", "demand-only", "binary-optimal", "harmonic-optimal")
            .forEach { assertThat(corePolicies.byName(it).name).isEqualTo(it) }
        assertThatThrownBy { corePolicies.byName("nope") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
