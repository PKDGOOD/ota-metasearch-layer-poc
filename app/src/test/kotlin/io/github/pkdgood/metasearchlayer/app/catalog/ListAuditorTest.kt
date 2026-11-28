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
    fun `커서 없이 부른 요청은 firstPage true, 커서를 단 요청은 false로 남긴다`() {
        val f = ListFixture((0 until 50).map { property(it) }, listSampleRate = 1.0)
        (0 until 50).forEach { f.store.put(pid(it), available(S1, option(pid(it), 100_000L + it))) }

        f.list(ListFixture.VALID_QUERY, "X-Request-Id" to "req-first")
        f.list(ListFixture.VALID_QUERY + "&cursor=" + nextCursor(f), "X-Request-Id" to "req-next")

        assertThat(f.recorder.listSamples.associate { it.requestId to it.firstPage })
            .containsEntry("req-first", true).containsEntry("req-next", false)
    }

    private fun nextCursor(f: ListFixture): String {
        val body = f.list().andReturn().response.contentAsString
        return Regex("\"nextCursor\":\"([^\"]*)\"").find(body)?.groupValues?.get(1)
            ?: error("다음 커서가 없다: $body")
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

    @Test
    fun `기록기가 던져도 리스트 응답은 200이다`() {
        val f = fixture(listRate = 1.0, coverageRate = 1.0)
        f.recorder.failure = IllegalStateException("kafka down")

        f.list().andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk)
    }

    @Test
    fun `커버리지 표본의 시각은 큐에 넣은 시각이 아니라 실행기가 읽는 시각이다`() {
        val f = fixture(listRate = 0.0, coverageRate = 0.0)
        val now = java.util.concurrent.atomic.AtomicLong(1_000)
        val clock = object : java.time.Clock() {
            override fun getZone() = java.time.ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId) = this
            override fun instant() = java.time.Instant.ofEpochMilli(now.get())
        }
        val queued = mutableListOf<Runnable>()
        val service = ListService(FakeCatalog((0 until 3).map { property(it) }), f.store)
        val auditor = ListAuditor(f.recorder, service, clock, java.util.concurrent.Executor { queued += it }, 0.0, 1.0)
        val stay = io.github.pkdgood.metasearchlayer.core.model.StayQuery.parse("2026-12-10:2:2-0")

        auditor.record("r1", "c", REGION, stay, true, ListPage(emptyList(), null, 0))
        now.set(5_000)
        queued.single().run()

        assertThat(f.recorder.coverageSnapshots.single().atMs).isEqualTo(5_000)
    }

    @Test
    fun `커버리지 표본 실행 중 기록기가 던져도 예외가 새지 않는다`() {
        val f = fixture(listRate = 0.0, coverageRate = 1.0)
        f.recorder.failure = IllegalStateException("kafka down")

        f.list()

        assertThat(f.recorder.coverageSnapshots).isEmpty()
    }
}
