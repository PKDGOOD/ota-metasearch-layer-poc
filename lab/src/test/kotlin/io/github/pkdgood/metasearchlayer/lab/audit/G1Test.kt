package io.github.pkdgood.metasearchlayer.lab.audit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class G1Test {
    // 유지 구간 100초. 직전 구간 호출 1000건이면 10/s
    private fun burst(before: Double?, during: Double) = BurstCalls(100.0, before, during)

    @Test
    fun `호출률 변화가 4퍼센트면 통과한다`() {
        assertThat(Judge.g1(burst(1000.0, 1040.0)).pass).isTrue()
        assertThat(Judge.g1(burst(1000.0, 960.0)).pass).isTrue()
    }

    @Test
    fun `호출률 변화가 6퍼센트면 실패한다`() {
        assertThat(Judge.g1(burst(1000.0, 1060.0)).pass).isFalse()
        assertThat(Judge.g1(burst(1000.0, 940.0)).pass).isFalse()
    }

    @Test
    fun `직전 구간이 부하 앞으로 넘어가면 판정 불가다`() {
        val v = Judge.g1(burst(null, 1000.0))

        assertThat(v.pass).isNull()
        assertThat(v.detail).contains("온전히")
    }

    @Test
    fun `shape이 burst가 아니면 판정 불가다`() {
        assertThat(Judge.g1(null).pass).isNull()
    }

    @Test
    fun `직전 호출이 0이면 유지도 0일 때만 통과한다`() {
        assertThat(Judge.g1(burst(0.0, 0.0)).pass).isTrue()
        assertThat(Judge.g1(burst(0.0, 5.0)).pass).isFalse()
    }
}
