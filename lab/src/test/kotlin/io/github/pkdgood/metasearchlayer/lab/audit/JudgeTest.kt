package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.ListSampleItem
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class JudgeTest {
    private val stay = "2027-01-10:2:2-0"
    private val limit = SupplierLimit(600, 60.0)

    private fun metrics(
        browse: Double = 0.0,
        rateLimited: Double = 0.0,
        windowMax: Double? = 598.0,
        memory: Double? = 1.0e8,
        listP95: Map<String, Double?> = mapOf("all" to 200.0),
    ) = CollectedMetrics(
        gatewayCallsOnBrowse = browse,
        rateLimited = mapOf("S1" to rateLimited),
        windowRequestsMax = if (windowMax == null) emptyMap() else mapOf("S1" to windowMax),
        projectorAppliedInRun = 6000.0,
        supplierRequestsInRun = mapOf("S1" to 3000.0),
        listRequests = 1200.0,
        quoteRequests = 60.0,
        listP95Ms = listP95,
        quoteP95Ms = 800.0,
        storeMemoryMaxBytes = memory,
    )

    private fun config(asserts: List<String> = listOf("I1", "I2", "I4", "Q1", "Q2", "Q3"), outages: Int = 0) = JudgeConfig(
        name = "t", seed = 1, startedAtMs = 0, durationSec = 600.0, asserts = asserts,
        limits = mapOf("S1" to limit), shares = mapOf("S1" to 1.0), legacyModel = LegacyModel(2.0, 0.7),
        storeMemoryCapMb = 512, propertiesPerRegion = 500.0, avgNights = 2.0, outages = outages,
    )

    @Test
    fun `M5 rate_limited가 1건이면 I2는 실패한다`() {
        val verdict = Judge.i2(metrics(rateLimited = 1.0), mapOf("S1" to limit))

        assertThat(verdict.pass).isFalse()
        assertThat(verdict.detail).contains("rate_limited 1건")
    }

    @Test
    fun `구간 최대 요청 수가 permits를 넘으면 I2는 실패하고 지표가 없으면 판단하지 않는다`() {
        assertThat(Judge.i2(metrics(windowMax = 601.0), mapOf("S1" to limit)).pass).isFalse()
        assertThat(Judge.i2(metrics(windowMax = 600.0), mapOf("S1" to limit)).pass).isTrue()
        assertThat(Judge.i2(metrics(windowMax = null), mapOf("S1" to limit)).pass).isNull()
    }

    @Test
    fun `M6 탐색 스레드에서 게이트웨이 호출이 1건이면 I1은 실패한다`() {
        assertThat(Judge.i1(metrics(browse = 1.0), outages = 0).pass).isFalse()
        assertThat(Judge.i1(metrics(browse = 0.0), outages = 0).pass).isTrue()
    }

    @Test
    fun `중단이 있으면 중단 구간의 리스트 p95가 그 전의 110퍼센트 이하여야 한다`() {
        fun m(before: Double?, during: Double?) = metrics(listP95 = mapOf("all" to 1.0, "beforeOutage0" to before, "duringOutage0" to during))

        assertThat(Judge.i1(m(100.0, 110.0), outages = 1).pass).isTrue()
        assertThat(Judge.i1(m(100.0, 111.0), outages = 1).pass).isFalse()
        assertThat(Judge.i1(m(100.0, null), outages = 1).pass).isNull()
    }

    @Test
    fun `중단이 여럿이면 모든 구간을 보고 하나라도 넘으면 실패한다`() {
        fun m(d1: Double) = metrics(
            listP95 = mapOf("all" to 1.0, "beforeOutage0" to 100.0, "duringOutage0" to 100.0, "beforeOutage1" to 100.0, "duringOutage1" to d1),
        )

        assertThat(Judge.i1(m(105.0), outages = 2).pass).isTrue()
        assertThat(Judge.i1(m(150.0), outages = 2).pass).isFalse()
    }

    @Test
    fun `기록 발행이 실패한 종류에 기대는 통과는 판정 불가로 바꾸고 이미 찾은 실패는 그대로 둔다`() {
        val failed = mapOf("QUOTE" to 3.0)

        val i4 = Judge.gate("I4", Verdict(true, "ok"), failed)
        assertThat(i4.pass).isNull()
        assertThat(i4.detail).contains("QUOTE 3건").contains("ok")
        assertThat(Judge.gate("Q2", Verdict(true, "ok"), failed).pass).isNull()
        assertThat(Judge.gate("Q2", Verdict(false, "x"), failed).pass).isFalse()
        assertThat(Judge.gate("Q1", Verdict(true, "ok"), failed).pass).isTrue()
        assertThat(Judge.gate("Q1", Verdict(true, "ok"), mapOf("COVERAGE_SNAPSHOT" to 1.0)).pass).isNull()
        assertThat(Judge.gate("I1", Verdict(true, "ok"), failed).pass).isTrue()
    }

    @Test
    fun `전체 판정에서 발행 실패는 pass를 null로 만든다`() {
        val m = metrics().copy(auditPublishFailed = mapOf("QUOTE" to 1.0))

        val s = Judge.judge(config(listOf("I4", "Q2")), AuditLog(), m, FakeGroundTruth())

        assertThat(s.verdicts.getValue("I4").pass).isNull()
        assertThat(s.pass).isNull()
        assertThat(s.exitCode).isEqualTo(1)
    }

    @Test
    fun `기준 구간이 온전하지 않은 중단은 판정 불가이고 실패한 중단이 있으면 실패다`() {
        val m = metrics(listP95 = mapOf("all" to 1.0, "duringOutage0" to 100.0, "beforeOutage1" to 100.0, "duringOutage1" to 100.0))
            .copy(outageBaselineIncomplete = setOf(0))

        val verdict = Judge.i1(m, outages = 2)

        assertThat(verdict.pass).isNull()
        assertThat(verdict.detail).contains("기준 구간")
        val bad = m.copy(listP95Ms = m.listP95Ms + ("duringOutage1" to 200.0))
        assertThat(Judge.i1(bad, outages = 2).pass).isFalse()
    }

    @Test
    fun `Q2는 NO_BUDGET 사유가 하나라도 있으면 실패하고 Q3는 메모리 상한을 본다`() {
        assertThat(Judge.q2(QuoteCounts(1, 0, 0, mapOf("NO_BUDGET" to 1))).pass).isFalse()
        assertThat(Judge.q2(QuoteCounts(1, 0, 0, mapOf("TIMEOUT" to 4))).pass).isTrue()
        assertThat(Judge.q3(metrics(memory = 512.0 * 1024 * 1024), 512).pass).isTrue()
        assertThat(Judge.q3(metrics(memory = 512.0 * 1024 * 1024 + 1), 512).pass).isFalse()
        assertThat(Judge.q3(metrics(memory = null), 512).pass).isNull()
    }

    private fun measured(top80: Double?, empty: Int, snapshots: Int) = Measured(
        null, null, top80, empty, null, QuoteCounts(0, 0, 0, emptyMap()), emptyMap(), null, null, null, 0.0, 0.0, null, null,
        mapOf("listSample" to 0, "coverageSnapshot" to snapshots, "quote" to 0),
    )

    @Test
    fun `Q1은 상위 80퍼센트 포함률 0점95 이상과 빈 리스트 0건이 모두 맞아야 통과한다`() {
        assertThat(Judge.q1(measured(0.95, 0, 30), 30).pass).isTrue()
        assertThat(Judge.q1(measured(0.94, 0, 30), 30).pass).isFalse()
        assertThat(Judge.q1(measured(0.99, 1, 30), 30).pass).isFalse()
    }

    @Test
    fun `firstPage가 없는 예전 기록이 있으면 Q1 detail에 개수를 남긴다`() {
        val verdict = Judge.q1(measured(1.0, 0, 30), 30, listSamplesWithoutFirstPage = 3)

        assertThat(verdict.pass).isTrue()
        assertThat(verdict.detail).contains("firstPage가 없어").contains("3건")
    }

    @Test
    fun `표본이 모자라면 Q1은 통과도 실패도 아닌 null이다`() {
        val verdict = Judge.q1(measured(1.0, 0, 29), 30)

        assertThat(verdict.pass).isNull()
        assertThat(verdict.detail).contains("29")
    }

    @Test
    fun `전체 판정은 실패가 있으면 false, 실패 없이 null이 있으면 null이며 종료 코드는 1이다`() {
        val truth = FakeGroundTruth()
        val log = AuditLog()

        val withNull = Judge.judge(config(listOf("I1", "Q1")), log, metrics(), truth)
        val failed = Judge.judge(config(listOf("I1", "Q1")), log, metrics(browse = 3.0), truth)
        val passed = Judge.judge(config(listOf("I1", "I2", "I4", "Q2", "Q3")), log, metrics(), truth)

        assertThat(withNull.pass).isNull()
        assertThat(withNull.exitCode).isEqualTo(1)
        assertThat(failed.pass).isFalse()
        assertThat(failed.exitCode).isEqualTo(1)
        assertThat(passed.pass).isTrue()
        assertThat(passed.exitCode).isEqualTo(0)
        assertThat(passed.verdicts.keys).containsExactly("I1", "I2", "I4", "Q2", "Q3")
    }

    @Test
    fun `측정값은 지표와 대조 결과를 한 곳에 모은다`() {
        val truth = FakeGroundTruth(
            optionHistory = mapOf("o1" to listOf(0L to 100L)),
            bookable = mapOf(("r01" to stay) to setOf("p1", "p2")),
            changes = TruthChanges(units = 100, changes = 600),
        )
        val log = AuditLog(
            listSamples = listOf(ListSample("a", 1_000, "c", "r01", stay, true, listOf(ListSampleItem("p1", "S1", "rm", "o1", "A", 100, 0)))),
            coverageSnapshots = listOf(CoverageSnapshot("b", 1_000, "r01", stay, listOf("p1"))),
            quotes = listOf(QuoteRecord("q", 2_000, "c", "S1", "p1", "rm", "o1", "A", stay, 100, "SOLD_OUT", null, null, null)),
        )

        val s = Judge.judge(config(listOf("Q2")), log, metrics(), truth)

        assertThat(s.measures.realtimeMatchRate).isEqualTo(1.0)
        assertThat(s.measures.listInclusionRate).isEqualTo(0.5)
        assertThat(s.measures.selectionFailureRate).isEqualTo(1.0)
        assertThat(s.measures.supplierCallsPerSec).isEqualTo(mapOf("S1" to 5.0))
        assertThat(s.measures.pricesPerCall).isEqualTo(2.0)
        // 1200/600 × 2 × 0.3 + 60/600 = 1.3
        assertThat(s.measures.legacyCallsPerSec).isEqualTo(1.3, org.assertj.core.data.Offset.offset(1e-9))
        assertThat(s.measures.theoreticalFreshness).isBetween(0.0, 1.0)
        assertThat(s.measures.samples).isEqualTo(mapOf("listSample" to 1, "coverageSnapshot" to 1, "quote" to 1))
    }
}
