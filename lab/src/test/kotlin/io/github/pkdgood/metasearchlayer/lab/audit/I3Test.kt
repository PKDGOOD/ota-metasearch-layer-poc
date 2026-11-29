package io.github.pkdgood.metasearchlayer.lab.audit

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** I3 판정(08 문서 6.6). 값은 가짜 지표로 준다. */
class I3Test {
    private val plan = I3Plan(listOf("S1"), listOf("S2"), SecRange(30, 240), SecRange(270, 480))

    private fun w(calls: Double? = 1000.0, q: Double? = 400.0, n: Double? = 100.0) = I3Window(calls, q, n)

    private fun verdict(before: I3Window, during: I3Window, p: I3Plan = plan) =
        I3.verdict(p, I3Metrics(mapOf("S2" to before), mapOf("S2" to during)))

    private fun fault(at: Long, sid: String, vararg set: Pair<String, Any>) = FaultEntry(at * 1000, sid, mapOf(*set))

    @Test
    fun `I3-1 F1 모양의 faults에서 장애 공급사와 다른 공급사와 구간을 구한다`() {
        val f1 = listOf(fault(240, "S1", "outage" to true), fault(480, "S1", "outage" to false))

        val p = I3Plan.build(f1, listOf("S1", "S2"), 600, mapOf("S1" to 0.005, "S2" to 0.0))

        assertThat(p).isEqualTo(plan)
    }

    @Test
    fun `I3-1 F2 모양의 faults는 마지막 되돌림까지를 장애 구간으로 본다`() {
        val f2 = listOf(
            fault(240, "S1", "latencyMultiplier" to 2.5), fault(300, "S1", "latencyMultiplier" to 5),
            fault(360, "S1", "latencyMultiplier" to 7.5), fault(420, "S1", "latencyMultiplier" to 10),
            fault(540, "S1", "latencyMultiplier" to 1),
        )

        val p = I3Plan.build(f2, listOf("S1", "S2"), 660, emptyMap())

        assertThat(p.faulted).containsExactly("S1")
        assertThat(p.others).containsExactly("S2")
        assertThat(p.baseline).isEqualTo(SecRange(30, 240))
        assertThat(p.fault).isEqualTo(SecRange(270, 540))
    }

    @Test
    fun `I3-1 되돌림이 없으면 장애 구간은 부하 끝까지이고 마지막 장애보다 앞선 되돌림은 세지 않는다`() {
        val none = I3Plan.build(listOf(fault(240, "S1", "outage" to true)), listOf("S1", "S2"), 600, emptyMap())
        val early = I3Plan.build(
            listOf(fault(100, "S1", "outage" to true), fault(150, "S1", "outage" to false), fault(240, "S1", "outage" to true)),
            listOf("S1", "S2"), 600, emptyMap(),
        )

        assertThat(none.fault).isEqualTo(SecRange(270, 600))
        assertThat(early.baseline).isEqualTo(SecRange(30, 100))
        assertThat(early.fault).isEqualTo(SecRange(130, 600))
    }

    @Test
    fun `I3-1 장애 공급사가 둘이면 되돌림이 가장 늦은 쪽까지다`() {
        val faults = listOf(
            fault(240, "S1", "outage" to true), fault(300, "S1", "outage" to false),
            fault(250, "S2", "latencyMultiplier" to 3), fault(420, "S2", "latencyMultiplier" to 1),
        )

        val p = I3Plan.build(faults, listOf("S1", "S2", "S3"), 600, emptyMap())

        assertThat(p.faulted).containsExactly("S1", "S2")
        assertThat(p.others).containsExactly("S3")
        assertThat(p.fault).isEqualTo(SecRange(270, 420))
    }

    @Test
    fun `I3-2 한도만 바꾸거나 변경 빈도만 바꾸는 faults는 장애가 아니다`() {
        val l5 = listOf(fault(240, "S2", "limitPermits" to 5), fault(540, "S2", "limitPermits" to 10))
        val a1 = listOf(fault(240, "S1", "changeRateMultiplier" to 5))

        assertThat(I3Plan.faultedSuppliers(l5, emptyMap())).isEmpty()
        assertThat(I3Plan.faultedSuppliers(a1, emptyMap())).isEmpty()
    }

    @Test
    fun `I3-2 errorRate는 프로필 값보다 클 때만 장애다`() {
        val rates = mapOf("S1" to 0.005)

        assertThat(I3Plan.faultedSuppliers(listOf(fault(10, "S1", "errorRate" to 0.3)), rates)).containsExactly("S1")
        assertThat(I3Plan.faultedSuppliers(listOf(fault(10, "S1", "errorRate" to 0.005)), rates)).isEmpty()
    }

    @Test
    fun `I3-3 장애 공급사가 없거나 모든 공급사가 장애면 설정 오류다`() {
        assertThatThrownBy { I3Plan.build(emptyList(), listOf("S1", "S2"), 600, emptyMap()) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("장애 공급사")
        assertThatThrownBy { I3Plan.build(listOf(fault(240, "S1", "outage" to true), fault(240, "S2", "outage" to true)), listOf("S1", "S2"), 600, emptyMap()) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("다른 공급사")
    }

    @Test
    fun `I3-4 수집 처리량은 10퍼센트까지 줄어도 통과하고 그보다 줄면 실패한다`() {
        assertThat(verdict(w(calls = 1000.0), w(calls = 900.0)).pass).isTrue()
        assertThat(verdict(w(calls = 1000.0), w(calls = 899.0)).pass).isFalse()
    }

    @Test
    fun `I3-4 구간 길이가 다르면 초당 처리량으로 견준다`() {
        val longer = plan.copy(fault = SecRange(270, 690))

        assertThat(verdict(w(calls = 1000.0), w(calls = 1800.0), longer).pass).isTrue()
        assertThat(verdict(w(calls = 1000.0), w(calls = 1798.0), longer).pass).isFalse()
    }

    @Test
    fun `I3-5 결제 확인 p95는 10퍼센트와 50ms까지 늘어도 통과하고 넘으면 실패한다`() {
        assertThat(verdict(w(q = 400.0), w(q = 490.0)).pass).isTrue()
        assertThat(verdict(w(q = 400.0), w(q = 500.0)).pass).isFalse()
    }

    @Test
    fun `I3-6 결제 확인이 구간마다 30건 미만이면 판정 불가다`() {
        assertThat(verdict(w(n = 100.0), w(n = 29.0)).pass).isNull()
        assertThat(verdict(w(n = 29.0), w(n = 100.0)).pass).isNull()
        assertThat(verdict(w(n = 30.0), w(n = 30.0)).pass).isTrue()
    }

    @Test
    fun `I3-7 평상시 수집이 0건이거나 구간이 59초이거나 값을 읽지 못하면 판정 불가다`() {
        assertThat(verdict(w(calls = 0.0), w()).pass).isNull()
        assertThat(verdict(w(), w(), plan.copy(baseline = SecRange(30, 89))).pass).isNull()
        assertThat(verdict(w(), w(), plan.copy(fault = SecRange(270, 329))).pass).isNull()
        assertThat(verdict(w(), w(calls = null)).pass).isNull()
        assertThat(verdict(w(q = null), w()).pass).isNull()
        assertThat(I3.verdict(plan, I3Metrics()).pass).isNull()
        assertThat(I3.verdict(plan, null).pass).isNull()
    }

    @Test
    fun `I3-7 구간이 60초면 판정한다`() {
        assertThat(verdict(w(), w(), plan.copy(baseline = SecRange(30, 90), fault = SecRange(270, 330))).pass).isTrue()
    }

    @Test
    fun `I3-7 실패한 항목이 있으면 읽지 못한 항목이 있어도 실패가 먼저다`() {
        assertThat(verdict(w(calls = 1000.0, q = null), w(calls = 100.0, q = null)).pass).isFalse()
    }

    @Test
    fun `I3-9 다른 공급사의 수집이 늘고 결제 지연이 줄면 통과한다`() {
        assertThat(verdict(w(calls = 1000.0, q = 400.0), w(calls = 1500.0, q = 200.0)).pass).isTrue()
    }

    @Test
    fun `다른 공급사가 둘이면 모두 통과해야 하고 하나라도 실패하면 실패다`() {
        val two = plan.copy(others = listOf("S2", "S3"))
        val m = I3Metrics(
            mapOf("S2" to w(), "S3" to w()),
            mapOf("S2" to w(), "S3" to w(calls = 500.0)),
        )

        val v = I3.verdict(two, m)

        assertThat(v.pass).isFalse()
        assertThat(v.detail).contains("S3").doesNotContain("S2 수집")
    }

    @Test
    fun `I3-10 faultEvidence는 장애 공급사의 두 구간 값을 채우고 판정에는 쓰지 않는다`() {
        val metrics = I3Metrics(
            mapOf("S1" to I3Window(syncOkCalls = 2100.0, mockP99Ms = 3000.0), "S2" to w()),
            mapOf("S1" to I3Window(syncOkCalls = 0.0, mockP99Ms = null), "S2" to w()),
        )

        val summary = I3.summary(plan, metrics)

        assertThat(summary.faultEvidence.getValue("S1").syncOkPerSec).isEqualTo(PerWindow(10.0, 0.0))
        assertThat(summary.faultEvidence.getValue("S1").mockResponseP99Ms).isEqualTo(PerWindow(3000.0, null))
        assertThat(summary.others.getValue("S2").syncOkPerSec).isEqualTo(PerWindow(1000.0 / 210, 1000.0 / 210))
        assertThat(summary.others.getValue("S2").quotes).isEqualTo(PerWindow(100L, 100L))
        assertThat(I3.verdict(plan, metrics).pass).isTrue()
        assertThat(I3.verdict(plan, metrics.copy(baseline = metrics.baseline - "S1")).pass).isTrue()
    }

    @Test
    fun `I3-10 summary의 measures i3에 구간과 값이 들어간다`() {
        val limit = SupplierLimit(600, 60.0)
        val config = JudgeConfig(
            name = "t", seed = 1, startedAtMs = 0, durationSec = 600.0, asserts = listOf("I3"),
            limits = mapOf("S1" to limit, "S2" to limit), shares = mapOf("S1" to 1.0, "S2" to 0.35),
            legacyModel = LegacyModel(2.0, 0.7), storeMemoryCapMb = 512, propertiesPerRegion = 500.0, avgNights = 2.0, outages = 0, i3 = plan,
        )
        val metrics = CollectedMetrics(
            0.0, emptyMap(), emptyMap(), 0.0, emptyMap(), 0.0, 0.0, emptyMap(), null, null,
            stage3 = Stage3Metrics(i3 = I3Metrics(mapOf("S2" to w()), mapOf("S2" to w()))),
        )

        val summary = Judge.judge(config, AuditLog(), metrics, FakeGroundTruth())

        assertThat(summary.verdicts.getValue("I3").pass).isTrue()
        assertThat(summary.measures.i3?.faulted).containsExactly("S1")
        assertThat(summary.measures.i3?.baseline).isEqualTo(SecRange(30, 240))
        assertThat(summary.measures.i3?.fault).isEqualTo(SecRange(270, 480))
    }
}
