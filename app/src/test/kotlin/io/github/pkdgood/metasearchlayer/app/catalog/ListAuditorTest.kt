package io.github.pkdgood.metasearchlayer.app.catalog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ListAuditorTest {
    private fun fixture(listRate: Double, coverageRate: Double): ListFixture {
        val f = ListFixture((0 until 3).map { property(it) }, listRate, coverageRate)
        f.store.put(pid(0), available(S1, option(pid(0), 100_000)))
        f.store.put(pid(1), soldOut(S1))
        f.store.put(pid(2), available(S1, option(pid(2), 120_000)))
        return f
    }

    @Test
    fun `표본율 1이면 응답에 실린 항목을 ListSample로 남긴다`() {
        val f = fixture(listRate = 1.0, coverageRate = 0.0)

        f.list(ListFixture.VALID_QUERY, "X-Request-Id" to "req-1", "X-Client-Id" to "u7")

        val sample = f.recorder.listSamples.single()
        assertThat(sample.requestId).isEqualTo("req-1")
        assertThat(sample.clientId).isEqualTo("u7")
        assertThat(sample.regionId).isEqualTo("rg001")
        assertThat(sample.stayKey).isEqualTo("2026-12-10:2:2-0")
        assertThat(sample.atMs).isEqualTo(f.clock.millis())
        assertThat(sample.items.map { it.propertyId }).containsExactly("p000000", "p000002")
        assertThat(sample.items[0].totalMinor).isEqualTo(100_000)
        assertThat(sample.items[0].confirmedAtMs).isEqualTo(CONFIRMED_AT.toEpochMilli())
    }

    @Test
    fun `X-Client-Id가 없으면 anonymous로 남기고 requestId는 만든다`() {
        val f = fixture(listRate = 1.0, coverageRate = 0.0)

        f.list()

        val sample = f.recorder.listSamples.single()
        assertThat(sample.clientId).isEqualTo("anonymous")
        assertThat(sample.requestId).isNotBlank()
    }

    @Test
    fun `표본율 0이면 아무것도 남기지 않는다`() {
        val f = fixture(listRate = 0.0, coverageRate = 0.0)

        repeat(50) { f.list(ListFixture.VALID_QUERY, "X-Request-Id" to "req-$it") }

        assertThat(f.recorder.listSamples).isEmpty()
        assertThat(f.recorder.coverageSnapshots).isEmpty()
    }

    @Test
    fun `같은 requestId는 항상 같은 쪽으로 뽑힌다`() {
        val f = fixture(listRate = 0.5, coverageRate = 0.0)

        repeat(20) { f.list(ListFixture.VALID_QUERY, "X-Request-Id" to "same") }

        assertThat(f.recorder.listSamples.size).isIn(0, 20)
    }

    @Test
    fun `표본율이 0과 1 사이면 대략 그 비율만 남긴다`() {
        val f = fixture(listRate = 0.5, coverageRate = 0.0)

        repeat(400) { f.list(ListFixture.VALID_QUERY, "X-Request-Id" to "req-$it") }

        assertThat(f.recorder.listSamples.size).isBetween(140, 260)
    }

    @Test
    fun `커버리지 표본은 지역에서 실릴 수 있는 숙소 전부를 담는다`() {
        val f = fixture(listRate = 0.0, coverageRate = 1.0)

        f.list(ListFixture.VALID_QUERY, "X-Request-Id" to "req-1")

        val snapshot = f.recorder.coverageSnapshots.single()
        assertThat(snapshot.listablePropertyIds).containsExactly("p000000", "p000002")
        assertThat(snapshot.regionId).isEqualTo("rg001")
        assertThat(snapshot.stayKey).isEqualTo("2026-12-10:2:2-0")
    }
}
