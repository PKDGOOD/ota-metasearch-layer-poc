package io.github.pkdgood.metasearchlayer.app.sync

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** 마감 계산의 경계(07 문서 10절). ρ가 아주 작거나 이상한 값이어도 마감이 음수로 넘치지 않는다. */
class DeadlineTest {
    private val confirmed = Instant.parse("2027-01-01T00:00:00Z")
    private val base = confirmed.toEpochMilli()

    @Test
    fun `값이 없으면 지금이다`() {
        assertThat(UniformScheduler.deadlineOf(null, 0.0, 123)).isEqualTo(123)
    }

    @Test
    fun `보통의 ρ는 confirmedAt에 1 나누기 ρ를 더한다`() {
        assertThat(UniformScheduler.deadlineOf(confirmed, 0.1, 0)).isEqualTo(base + 10_000)
    }

    @Test
    fun `ρ가 아주 작아 1 나누기 ρ가 Long 범위를 넘으면 오지 않는 마감이다`() {
        assertThat(UniformScheduler.deadlineOf(confirmed, 2.7e-20, 0)).isEqualTo(SyncQueue.NEVER)
        assertThat(UniformScheduler.deadlineOf(confirmed, Double.MIN_VALUE, 0)).isEqualTo(SyncQueue.NEVER)
    }

    @Test
    fun `더하면 넘치는 경계에서 오지 않는 마감이고 바로 안쪽은 그대로 더한다`() {
        val room = (Long.MAX_VALUE - base).toDouble()

        assertThat(UniformScheduler.deadlineOf(confirmed, 1000.0 / room, 0)).isEqualTo(SyncQueue.NEVER)
        assertThat(UniformScheduler.deadlineOf(confirmed, 1000.0 / (room / 4), 0)).isGreaterThan(base)
    }

    @Test
    fun `ρ가 NaN, 무한대, 0, 음수면 오지 않는 마감이다`() {
        for (rho in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -1.0)) {
            assertThat(UniformScheduler.deadlineOf(confirmed, rho, 0)).`as`("rho=$rho").isEqualTo(SyncQueue.NEVER)
        }
    }
}
