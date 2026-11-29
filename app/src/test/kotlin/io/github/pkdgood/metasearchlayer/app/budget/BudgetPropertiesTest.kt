package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class BudgetPropertiesTest {
    @Test
    fun `기본 checkout-floor가 음수면 거부한다`() {
        assertThatThrownBy { BudgetProperties(checkoutFloor = -1) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `공급사별 checkout-floor가 음수면 거부한다`() {
        assertThatThrownBy { BudgetProperties(checkoutFloorBySupplier = mapOf("S1" to -1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `P5 share의 합이 1 이상이거나 음수면 거부한다`() {
        assertThatThrownBy { BudgetProperties(share = BudgetProperties.Share(detail = 0.5, listWait = 0.5)) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { BudgetProperties(share = BudgetProperties.Share(detail = -0.1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `share 기본값은 detail 0_1, list-wait 0_15이다`() {
        val share = BudgetProperties().share

        assertThat(share.detail).isEqualTo(0.1)
        assertThat(share.listWait).isEqualTo(0.15)
    }

    @Test
    fun `adapt 기본값은 문서와 같고 cooldown은 lease-ttl-ms를 따른다`() {
        val adapt = BudgetProperties().adapt

        assertThat(BudgetProperties().adaptParams()).isEqualTo(AdaptParams(0.05, 0.05, 10_000, 2000, 60_000))
        assertThat(adapt.cooldownMs).isNull()
        assertThat(BudgetProperties(leaseTtlMs = 500).adaptParams().cooldownMs).isEqualTo(500)
        val others = BudgetProperties(leaseTtlMs = 500, adapt = AdaptParams(recoverIntervalMs = 1000)).adaptParams()
        assertThat(others.cooldownMs).isEqualTo(500)
        assertThat(BudgetProperties(adapt = AdaptParams(cooldownMs = 7)).adaptParams().cooldownMs).isEqualTo(7)
    }

    @Test
    fun `adapt의 비율이나 시간이 범위를 벗어나면 거부한다`() {
        assertThatThrownBy { AdaptParams(minRatio = 0.0) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { AdaptParams(recoverIntervalMs = 0) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `0은 허용하고 공급사별 값이 기본값을 덮어쓴다`() {
        val properties = BudgetProperties(checkoutFloor = 0, checkoutFloorBySupplier = mapOf("S1" to 3))

        assertThat(properties.checkoutFloorOf(SupplierId("S1"))).isEqualTo(3)
        assertThat(properties.checkoutFloorOf(SupplierId("S2"))).isZero()
    }
}
