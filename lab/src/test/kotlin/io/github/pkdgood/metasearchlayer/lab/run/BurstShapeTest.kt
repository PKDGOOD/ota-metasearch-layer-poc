package io.github.pkdgood.metasearchlayer.lab.run

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BurstShapeTest {
    @Test
    fun `유지 구간은 pre와 도달 초 뒤에서 시작해 유지 초 동안 이어진다`() {
        // duration 600초면 pre = 30. 유지 구간은 30 + 10 = 40초부터 340초까지
        assertThat(BurstShape.holdRangeSec("burst:100:10:300", 600)).isEqualTo(40L..340L)
    }

    @Test
    fun `짧은 실행에서는 pre가 전체의 4분의 1이다`() {
        // duration 60초면 pre = 15
        assertThat(BurstShape.holdRangeSec("burst:10:5:20", 60)).isEqualTo(20L..40L)
    }

    @Test
    fun `constant나 모르는 모양은 구간이 없다`() {
        assertThat(BurstShape.holdRangeSec("constant", 600)).isNull()
        assertThat(BurstShape.holdRangeSec("burst:x", 600)).isNull()
    }
}
