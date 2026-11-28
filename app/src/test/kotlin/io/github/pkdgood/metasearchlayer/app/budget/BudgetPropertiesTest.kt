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
    fun `0은 허용하고 공급사별 값이 기본값을 덮어쓴다`() {
        val properties = BudgetProperties(checkoutFloor = 0, checkoutFloorBySupplier = mapOf("S1" to 3))

        assertThat(properties.checkoutFloorOf(SupplierId("S1"))).isEqualTo(3)
        assertThat(properties.checkoutFloorOf(SupplierId("S2"))).isZero()
    }
}
