package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import java.time.Duration

class BudgetParamsTest {
    @Test
    fun `windowAligned가 아니면 permits를 per초로 나눈 값이 ratePerSec이다`() {
        val limit = LimitSpec.Rate(permits = 600, per = Duration.ofSeconds(60), windowAligned = false)

        val params = BudgetParams.from(limit, checkoutFloor = 2)

        assertThat(params.burst).isEqualTo(10)
        assertThat(params.ratePerSec).isEqualTo(10.0)
        assertThat(params.alignedWindowMs).isNull()
        assertThat(params.checkoutFloor).isEqualTo(2)
    }

    @Test
    fun `windowAligned면 burst를 뺀 만큼으로 ratePerSec을 계산한다`() {
        val limit = LimitSpec.Rate(permits = 600, per = Duration.ofSeconds(60), windowAligned = true)

        val params = BudgetParams.from(limit, checkoutFloor = 2)

        assertThat(params.burst).isEqualTo(10)
        assertThat(params.ratePerSec).isCloseTo(9.83, within(0.01))
        assertThat(params.alignedWindowMs).isEqualTo(60_000L)
    }

    @Test
    fun `초당 1 미만인 한도에서도 burst는 최소 1이다`() {
        val limit = LimitSpec.Rate(permits = 30, per = Duration.ofSeconds(60), windowAligned = false)

        val params = BudgetParams.from(limit, checkoutFloor = 0)

        assertThat(params.burst).isEqualTo(1)
        assertThat(params.ratePerSec).isEqualTo(0.5)
    }
}
