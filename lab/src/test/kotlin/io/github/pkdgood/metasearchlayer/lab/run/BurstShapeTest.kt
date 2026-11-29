package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.Judge
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BurstShapeTest {
    @Test
    fun `평상시는 0부터 pre까지, 유지는 pre와 도달 초 뒤부터 유지 초 동안이다`() {
        // duration 600초면 pre = 30
        val w = BurstShape.windowsSec("burst:100:10:300", 600)!!

        assertThat(w.baseline).isEqualTo(0L..30L)
        assertThat(w.hold).isEqualTo(40L..340L)
    }

    @Test
    fun `짧은 실행에서는 pre가 전체의 4분의 1이다`() {
        val w = BurstShape.windowsSec("burst:10:5:20", 60)!!

        assertThat(w.baseline).isEqualTo(0L..15L)
        assertThat(w.hold).isEqualTo(20L..40L)
    }

    @Test
    fun `constant나 모르는 모양은 구간이 없다`() {
        assertThat(BurstShape.windowsSec("constant", 600)).isNull()
        assertThat(BurstShape.windowsSec("burst:x", 600)).isNull()
    }

    @Test
    fun `t1-burst 설정은 평상시 30초가 하한을 넘어 G1을 판정할 수 있다`() {
        val s = Scenario.parse(java.nio.file.Files.readString(java.nio.file.Path.of("../scenarios/t1-burst.yaml")))
        val windows = BurstShape.windowsSec(s.traffic.shape, s.durationMs / 1000)!!
        val api = object : PrometheusApi {
            override fun query(promql: String, atMs: Long) =
                // 평상시 30초에 300건(10/s), 유지 300초에 3000건(10/s)
                listOf(Sample(emptyMap(), if (promql.contains("[30s]")) 300.0 else 3000.0))
        }

        val m = MetricsCollector(api).collect(0, 600_000, emptyList(), burst = BurstWindows(windows.baseline.first * 1000..windows.baseline.last * 1000, windows.hold.first * 1000..windows.hold.last * 1000))

        assertThat(Judge.g1(m.burstCalls).pass).isTrue()
    }
}
