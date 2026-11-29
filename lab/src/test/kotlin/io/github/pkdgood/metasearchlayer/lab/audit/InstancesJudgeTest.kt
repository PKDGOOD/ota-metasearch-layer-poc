package io.github.pkdgood.metasearchlayer.lab.audit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** 앱 여러 대의 측정값과 I2의 근거(08 문서 6.6) */
class InstancesJudgeTest {
    private val s1 = SupplierLimit(600, 60.0)
    private val s2 = SupplierLimit(10, 1.0)

    private fun metrics(stage2: Stage2Metrics = Stage2Metrics(), stage3: Stage3Metrics = Stage3Metrics()) = CollectedMetrics(
        gatewayCallsOnBrowse = 0.0, rateLimited = mapOf("S1" to 0.0, "S2" to 0.0),
        windowRequestsMax = mapOf("S1" to 590.0, "S2" to 9.0),
        projectorAppliedInRun = 6000.0, supplierRequestsInRun = mapOf("S1" to 3000.0, "S2" to 300.0),
        listRequests = 1200.0, quoteRequests = 60.0, listP95Ms = mapOf("all" to 200.0), quoteP95Ms = 800.0,
        storeMemoryMaxBytes = 1.0e8, stage2 = stage2, stage3 = stage3,
    )

    private fun config(replicas: Int) = JudgeConfig(
        name = "t", seed = 1, startedAtMs = 0, durationSec = 600.0, asserts = listOf("I2"),
        limits = mapOf("S1" to s1, "S2" to s2), shares = mapOf("S1" to 1.0, "S2" to 0.35),
        legacyModel = LegacyModel(2.0, 0.7), storeMemoryCapMb = 512,
        propertiesPerRegion = 500.0, avgNights = 2.0, outages = 0, replicas = replicas,
    )

    private fun stage3(observed: Double?, vararg max: Double) = Stage3Metrics(
        replicasObserved = observed,
        scorerHolders = listOf("S1", "S2").zip(max.toList()).associate { (sid, m) -> sid to ScorerHolders(m, 1.0) },
    )

    private fun i2(m: CollectedMetrics, replicas: Int) = Judge.judge(config(replicas), AuditLog(), m, FakeGroundTruth()).verdicts.getValue("I2")

    @Test
    fun `RP9 담당이 겹친 실행은 I2가 통과 조건을 채워도 판정 불가이고 이유를 적는다`() {
        val v = i2(metrics(stage3 = stage3(3.0, 2.0, 1.0)), replicas = 3)

        assertThat(v.pass).isNull()
        assertThat(v.detail).contains("S1 담당이 겹침").contains("scorerHolders.max 2")
    }

    @Test
    fun `RP9 관측한 앱 대수가 설정과 다르면 판정 불가이고 이유를 적는다`() {
        val v = i2(metrics(stage3 = stage3(2.0, 1.0, 1.0)), replicas = 3)

        assertThat(v.pass).isNull()
        assertThat(v.detail).contains("replicasObserved 2 != replicas 3")
    }

    @Test
    fun `앱이 여러 대인데 대수나 담당 게이지를 읽지 못했으면 판정 불가다`() {
        assertThat(i2(metrics(stage3 = stage3(null, 1.0, 1.0)), replicas = 3).detail).contains("앱 대수를 재지 못함")
        assertThat(i2(metrics(), replicas = 3).pass).isNull()
    }

    @Test
    fun `대수와 담당이 설정과 맞으면 I2는 한도 판정 그대로 통과하고 근거를 detail에 적는다`() {
        val v = i2(metrics(stage3 = stage3(3.0, 1.0, 1.0)), replicas = 3)

        assertThat(v.pass).isTrue()
        assertThat(v.detail).contains("앱 3대(설정 3)")
    }

    @Test
    fun `한도를 어긴 실행은 근거가 모자라도 실패 그대로다`() {
        val bad = metrics(stage3 = stage3(2.0, 1.0, 1.0)).copy(rateLimited = mapOf("S1" to 1.0, "S2" to 0.0))

        assertThat(i2(bad, replicas = 3).pass).isFalse()
    }

    @Test
    fun `앱 한 대이고 대수와 담당 게이지 지표가 없는 예전 방식의 실행은 I2가 그대로 통과한다`() {
        val v = i2(metrics(), replicas = 1)

        assertThat(v.pass).isTrue()
        assertThat(v.detail).doesNotContain("앱 ")
    }

    @Test
    fun `RP10 예산 이용률은 받은 토큰 합을 초당 한도와 부하 초로 나눈 값이다`() {
        // S1: 초당 10 × 600초 = 6000 중 5400을 받음(등급 합), S2: 초당 10 × 600초 = 6000 중 3000
        val granted = mapOf("S1" to mapOf("BACKGROUND" to 5000.0, "CHECKOUT" to 400.0), "S2" to mapOf("BACKGROUND" to 3000.0))
        val summary = Judge.judge(config(3), AuditLog(), metrics(Stage2Metrics(budgetGranted = granted), stage3(3.0, 1.0, 1.0)), FakeGroundTruth())

        assertThat(summary.measures.budgetUtilization).containsEntry("S1", 0.9).containsEntry("S2", 0.5)
        assertThat(summary.measures.replicas).isEqualTo(3)
        assertThat(summary.measures.replicasObserved).isEqualTo(3)
        assertThat(summary.measures.scorerHolders).containsEntry("S1", ScorerHoldersSummary(1, 1))
    }

    @Test
    fun `받은 토큰 지표가 없으면 예산 이용률은 null이다`() {
        assertThat(Judge.judge(config(1), AuditLog(), metrics(), FakeGroundTruth()).measures.budgetUtilization).isNull()
    }
}
