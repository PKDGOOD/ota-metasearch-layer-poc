package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.core.event.OptionPayload
import io.github.pkdgood.metasearchlayer.core.event.PriceObservedEvent
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.exp

class RateMathTest {
    private val math = RateMath(initialPerHour = 1.0, priorIntervals = 5.0)

    @Test
    fun `Y21 손 계산 예제의 est와 대상 빈도가 스펙의 값과 같다`() {
        val n = 10.0
        val c = 4.0
        val t = 36_000_000.0
        val deltaS = 1.0 / 3600

        val est = math.est(n, c, t)
        val rt = math.shrunk(n, c, t, deltaS)
        val target = math.target(2, n, c, t, deltaS)

        assertThat(est).isCloseTo(1.3321e-4, within(1e-8))
        assertThat(rt).isCloseTo(1.8140e-4, within(1e-8))
        assertThat(target).isCloseTo(3.6280e-4, within(1e-8))
        assertThat(est * 3600).isCloseTo(0.4796, within(1e-4))
        assertThat(rt * 3600).isCloseTo(0.6530, within(1e-4))
        assertThat(target * 3600).isCloseTo(1.3061, within(1e-4))
    }

    @Test
    fun `Y22 통계가 없으면 대상은 공급사 평균, 공급사도 없으면 initial-per-hour다`() {
        val supplier = RateMath(initialPerHour = 2.0, priorIntervals = 5.0).supplier(0.0, 0.0, 0.0)

        assertThat(supplier * 3600).isCloseTo(2.0, within(1e-12))
        assertThat(math.shrunk(0.0, 0.0, 0.0, 0.25)).isEqualTo(0.25)
        assertThat(math.target(3, 0.0, 0.0, 0.0, 0.25)).isEqualTo(0.75)
    }

    @Test
    fun `Y23 모든 간격이 바뀌어도 유한하고 같은 n에서 일부만 바뀐 것보다 크다`() {
        val allChanged = math.est(10.0, 10.0, 36_000_000.0)
        val someChanged = math.est(10.0, 9.0, 36_000_000.0)

        assertThat(allChanged).isFinite().isGreaterThan(someChanged)
    }

    @Test
    fun `Y24 시간당 2인 포아송 변경을 15분 간격으로 2000번 관측하면 추정은 2의 10퍼센트 안이다`() {
        val random = Random(42)
        val pChanged = 1 - exp(-2.0 * 0.25)
        val n = 2000
        val c = (1..n).count { random.nextDouble() < pChanged }

        val perHour = math.est(n.toDouble(), c.toDouble(), n * 900_000.0) * 3600

        assertThat(perHour).isBetween(1.8, 2.2)
    }

    @Test
    fun `P5 지문은 버전만 다른 이벤트에서 같다`() {
        val a = event(version = 1, optionVersion = 1, at = 1, source = "SYNC", eventId = "e1")
        val b = event(version = 9, optionVersion = 9, at = 99, source = "DETAIL", eventId = "e2")

        assertThat(Fingerprint.of(a)).isEqualTo(Fingerprint.of(b))
    }

    @Test
    fun `P6 옵션 금액이 하나 다르면 지문이 다르다`() {
        assertThat(Fingerprint.of(event(totals = listOf(100, 200))))
            .isNotEqualTo(Fingerprint.of(event(totals = listOf(100, 201))))
    }

    @Test
    fun `P7 AVAILABLE과 SOLD_OUT은 지문이 다르다`() {
        assertThat(Fingerprint.of(event()))
            .isNotEqualTo(Fingerprint.of(event(state = "SOLD_OUT", totals = emptyList())))
    }

    @Test
    fun `P8 옵션 순서만 다르면 지문이 같다`() {
        val forward = event(totals = listOf(100, 200))
        val reversed = forward.copy(options = forward.options.reversed())

        assertThat(Fingerprint.of(forward)).isEqualTo(Fingerprint.of(reversed))
    }

    @Test
    fun `지문은 16진수 8자다`() {
        assertThat(Fingerprint.of(event())).matches("[0-9a-f]{8}")
    }

    private fun event(
        state: String = "AVAILABLE",
        totals: List<Long> = listOf(100, 200),
        version: Long = 1,
        optionVersion: Long = 1,
        at: Long = 1,
        source: String = "SYNC",
        eventId: String = "e",
    ) = PriceObservedEvent(
        eventId, "S1", "p1", "2027-01-10:2:2-0", "A", state,
        totals.mapIndexed { i, total -> OptionPayload("r1", "o$i", total, "KRW", optionVersion) },
        version, at, source,
    )
}
