package io.github.pkdgood.metasearchlayer.lab.audit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class G1Test {
    // 평상시 30초에 300건(10/s), 유지 300초. 유지 호출 수로 유지 호출률을 정한다
    private fun burst(baseline: Double?, hold: Double) = BurstCalls(30.0, baseline, 300.0, hold)

    @Test
    fun `호출률 변화가 4퍼센트면 통과한다`() {
        assertThat(Judge.g1(burst(300.0, 3120.0)).pass).isTrue()
        assertThat(Judge.g1(burst(300.0, 2880.0)).pass).isTrue()
    }

    @Test
    fun `호출률 변화가 6퍼센트면 실패한다`() {
        assertThat(Judge.g1(burst(300.0, 3180.0)).pass).isFalse()
        assertThat(Judge.g1(burst(300.0, 2820.0)).pass).isFalse()
    }

    @Test
    fun `평상시 구간이 짧아 쓰지 않으면 판정 불가다`() {
        val v = Judge.g1(burst(null, 3000.0))

        assertThat(v.pass).isNull()
        assertThat(v.detail).contains("20초")
    }

    @Test
    fun `shape이 burst가 아니면 판정 불가다`() {
        assertThat(Judge.g1(null).pass).isNull()
    }

    @Test
    fun `평상시 호출이 0이면 유지도 0일 때만 통과한다`() {
        assertThat(Judge.g1(burst(0.0, 0.0)).pass).isTrue()
        assertThat(Judge.g1(burst(0.0, 5.0)).pass).isFalse()
    }
}
