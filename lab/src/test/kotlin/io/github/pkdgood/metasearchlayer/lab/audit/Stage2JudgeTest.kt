package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.DetailSampleSupplier
import io.github.pkdgood.metasearchlayer.core.event.ListedPrice
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** 2단계 판정 U1, U2, U4, N1과 1단계 판정의 확장(08 문서 6.4) */
class Stage2JudgeTest {
    private val stay = "2027-01-10:2:2-0"
    private val s1 = SupplierLimit(600, 60.0)
    private val s2 = SupplierLimit(10, 1.0)

    private fun metrics(
        stage2: Stage2Metrics = Stage2Metrics(),
        rateLimited: Map<String, Double> = mapOf("S1" to 0.0, "S2" to 0.0),
        publishFailed: Map<String, Double> = emptyMap(),
    ) = CollectedMetrics(
        gatewayCallsOnBrowse = 0.0, rateLimited = rateLimited,
        windowRequestsMax = mapOf("S1" to 590.0, "S2" to 9.0),
        projectorAppliedInRun = 6000.0, supplierRequestsInRun = mapOf("S1" to 3000.0, "S2" to 300.0),
        listRequests = 1200.0, quoteRequests = 60.0, listP95Ms = mapOf("all" to 200.0), quoteP95Ms = 800.0,
        storeMemoryMaxBytes = 1.0e8, auditPublishFailed = publishFailed, stage2 = stage2,
    )

    private fun config(asserts: List<String>, direct: Set<String> = setOf("S2"), theory: TheorySource? = null) = JudgeConfig(
        name = "t", seed = 1, startedAtMs = 0, durationSec = 600.0, asserts = asserts,
        limits = mapOf("S1" to s1, "S2" to s2), shares = mapOf("S1" to 1.0, "S2" to 0.35),
        legacyModel = LegacyModel(2.0, 0.7, callsPerDetail = 1.35), storeMemoryCapMb = 512,
        propertiesPerRegion = 500.0, avgNights = 2.0, outages = 0, directI4Suppliers = direct,
        blockingSuppliers = setOf("S2"), theory = theory,
    )

    private fun quote(screen: String?, sid: String = "S1", result: String = "MATCH", atMs: Long = 20_000, total: Long = 100) = QuoteRecord(
        "q-$screen-$sid-$atMs", atMs, "c1", sid, "p1", "rm", "o", "A", stay, total, result, null, total, null,
        screenId = screen, checkedAtMs = atMs - 100,
    )

    private fun detail(screen: String, atMs: Long = 10_000, total: Long? = 100) = DetailSample(
        "d-$screen", atMs, "c1", screen, "rg001", "p1", stay, ListedPrice("S1", 100, 1_000, 5_000),
        listOf(DetailSampleSupplier("S1", total != null, "NOT_NEEDED", total?.let { "o" }, total?.let { "A" }, total, 1_000)),
    )

    private val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)), bookable = mapOf("rg001" to stay to setOf("p1")))

    // ---- U1, U2, U4 ----

    private fun ideal(targets: Int, selectionFailures: Int, idealFailures: Int) =
        IdealLine(targets, idealFailures, 0, 0, selectionFailures, 0)

    @Test
    fun `M20 U1은 이상선에 2퍼센트포인트를 더한 값까지 통과하고 넘으면 실패하며 대상이 30개 미만이면 판정 불가다`() {
        assertThat(Judge.u1(ideal(100, 7, 5), 30).pass).isTrue()
        assertThat(Judge.u1(ideal(100, 8, 5), 30).pass).isFalse()
        assertThat(Judge.u1(ideal(29, 0, 0), 30).pass).isNull()
        assertThat(Judge.u1(null, 30).pass).isNull()
    }

    @Test
    fun `M21 U4는 그사이 품절에 2퍼센트포인트를 더한 값까지 통과하고 넘으면 실패한다`() {
        fun honesty(unbookable: Int) = PriceHonesty(100, 100, emptyMap(), 100, unbookable, 1, 0)

        assertThat(Judge.u4(honesty(3), 30).pass).isTrue()
        assertThat(Judge.u4(honesty(4), 30).pass).isFalse()
        assertThat(Judge.u4(PriceHonesty(29, 29, emptyMap(), 29, 0, 0, 0), 30).pass).isNull()
    }

    @Test
    fun `U2는 avoidable이 있으면 실패하고 afterRefresh만 있으면 통과하며 다시 고른 화면이 없으면 판정 불가다`() {
        assertThat(Judge.u2(SecondFailures(1, 0, 3)).pass).isFalse()
        assertThat(Judge.u2(SecondFailures(0, 2, 3)).pass).isTrue()
        assertThat(Judge.u2(SecondFailures(0, 0, 0)).pass).isNull()
        assertThat(Judge.u2(null).pass).isNull()
    }

    @Test
    fun `M32 DETAIL_SAMPLE 발행 실패가 있으면 읽은 기록으로는 U1이 통과해도 판정 불가다`() {
        val screens = (0 until 30).map { "s$it" }
        val log = AuditLog(quotes = screens.map { quote(it) }, detailSamples = screens.map { detail(it) })

        val clean = Judge.judge(config(listOf("U1")), log, metrics(), truth)
        val lost = Judge.judge(config(listOf("U1")), log, metrics(publishFailed = mapOf("DETAIL_SAMPLE" to 1.0)), truth)

        assertThat(clean.verdicts.getValue("U1").pass).isTrue()
        assertThat(lost.verdicts.getValue("U1").pass).isNull()
        assertThat(lost.verdicts.getValue("U1").detail).contains("DETAIL_SAMPLE 1건")
        assertThat(lost.exitCode).isEqualTo(1)
    }

    @Test
    fun `발행 실패는 이미 찾은 U1 실패를 지우지 않는다`() {
        val screens = (0 until 30).map { "s$it" }
        val log = AuditLog(quotes = screens.map { quote(it, result = "CHANGED") }, detailSamples = screens.map { detail(it) })

        val summary = Judge.judge(config(listOf("U1")), log, metrics(publishFailed = mapOf("QUOTE" to 2.0)), truth)

        assertThat(summary.verdicts.getValue("U1").pass).isFalse()
        assertThat(summary.measures.firstSelectionFailureRate).isEqualTo(1.0)
        assertThat(summary.measures.idealFailureRate).isEqualTo(0.0)
    }

    @Test
    fun `summary에 이상선, 가격 일치율, 정직함 측정값이 들어가고 samples에 새 키가 더해진다`() {
        val log = AuditLog(quotes = listOf(quote("s1")), detailSamples = listOf(detail("s1"), detail("s2", total = 120)))

        val m = Judge.judge(config(listOf("U1")), log, metrics(), truth).measures

        assertThat(m.ideal).isEqualTo(IdealSummary(1, 0, 0, 0))
        assertThat(m.priceMatchRate).isEqualTo(0.5)
        assertThat(m.priceMismatch).containsEntry("UNEXPLAINED", 1)
        assertThat(m.samples).containsEntry("detailSample", 2).containsEntry("honestyPairs", 2).containsEntry("honestyPairsUsed", 2)
    }

    @Test
    fun `1단계 기록만 있으면 2단계 측정값은 null이고 samples는 1단계 키만 가진다`() {
        val log = AuditLog(quotes = listOf(quote(null)))

        val m = Judge.judge(config(emptyList()), log, metrics(), truth).measures

        assertThat(m.ideal).isNull()
        assertThat(m.secondFailures).isNull()
        assertThat(m.priceMatchRate).isNull()
        assertThat(m.samples.keys).containsExactlyInAnyOrder("listSample", "coverageSnapshot", "quote")
    }

    // ---- I1, I2 ----

    @Test
    fun `M27 상세 응답 중 상한 안의 수가 전체보다 1 작으면 I1은 실패한다`() {
        fun m(within: Double) = metrics(Stage2Metrics(detailRequests = 100.0, detailAllWithinCap = BucketCount(within, 100.0)))

        assertThat(Judge.i1(m(100.0), outages = 0).pass).isTrue()
        assertThat(Judge.i1(m(99.0), outages = 0).pass).isFalse()
        assertThat(Judge.i1(metrics(Stage2Metrics(detailRequests = 100.0)), outages = 0).pass).isNull()
        assertThat(Judge.i1(metrics(), outages = 0).pass).isTrue()
    }

    @Test
    fun `M25 차단하는 공급사에 blocked가 1건이면 I2는 실패한다`() {
        val m = metrics(Stage2Metrics(blocked = mapOf("S2" to 1.0)))

        val v = Judge.i2(m, mapOf("S1" to s1, "S2" to s2), blocking = setOf("S2"))

        assertThat(v.pass).isFalse()
        assertThat(v.detail).contains("S2").contains("blocked")
    }

    @Test
    fun `M26 한도를 한 번 낮췄으면 차단하는 공급사의 rate_limited는 1건까지 통과하고 2건이면 실패한다`() {
        val limits = mapOf("S1" to s1, "S2" to s2)
        val drops = mapOf("S2" to 1)

        val one = Judge.i2(metrics(rateLimited = mapOf("S2" to 1.0)), limits, drops, setOf("S2"))
        val two = Judge.i2(metrics(rateLimited = mapOf("S2" to 2.0)), limits, drops, setOf("S2"))
        val none = Judge.i2(metrics(rateLimited = mapOf("S2" to 1.0)), limits, emptyMap(), setOf("S2"))

        assertThat(one.pass).isTrue()
        assertThat(two.pass).isFalse()
        assertThat(none.pass).isFalse()
    }

    @Test
    fun `한도를 낮췄는데 차단하지 않는 공급사면 위반이 없어도 판정 불가다`() {
        val v = Judge.i2(metrics(), mapOf("S1" to s1, "S2" to s2), mapOf("S1" to 1), blocking = setOf("S2"))

        assertThat(v.pass).isNull()
        assertThat(v.detail).contains("S1")
    }

    @Test
    fun `increase의 외삽으로 1건이 1점몇으로 읽혀도 정수로 반올림해 허용 건수와 비교한다`() {
        val limits = mapOf("S1" to s1, "S2" to s2)

        val one = Judge.i2(metrics(rateLimited = mapOf("S2" to 1.0333)), limits, mapOf("S2" to 1), setOf("S2"))
        val two = Judge.i2(metrics(rateLimited = mapOf("S2" to 1.96)), limits, mapOf("S2" to 1), setOf("S2"))
        val noise = Judge.i2(metrics(rateLimited = mapOf("S1" to 0.04)), limits)

        assertThat(one.pass).isTrue()
        assertThat(two.pass).isFalse()
        assertThat(noise.pass).isTrue()
    }

    @Test
    fun `한도를 낮췄는데 차단하지 않는 공급사의 429는 수를 비교하지 않지만 차단 호출과 permits 초과는 그대로 실패다`() {
        val limits = mapOf("S1" to s1, "S2" to s2)
        val drops = mapOf("S1" to 1)

        val limited = Judge.i2(metrics(rateLimited = mapOf("S1" to 5.0)), limits, drops, setOf("S2"))
        val blocked = Judge.i2(metrics(Stage2Metrics(blocked = mapOf("S1" to 1.0))), limits, drops, setOf("S2"))
        val over = Judge.i2(metrics().copy(windowRequestsMax = mapOf("S1" to 601.0, "S2" to 9.0)), limits, drops, setOf("S2"))

        assertThat(limited.pass).isNull()
        assertThat(blocked.pass).isFalse()
        assertThat(over.pass).isFalse()
    }

    // ---- N1 ----

    @Test
    fun `N1은 버킷을 읽지 못했는데 요청이 있으면 판정 불가이고 요청이 없으면 건너뛴다`() {
        val ok = BucketCount(10.0, 10.0)

        assertThat(Judge.n1(Stage2Metrics(detailRequests = 5.0, detailRefetchedWithinCap = ok), listRequests = 100.0).pass).isNull()
        assertThat(Judge.n1(Stage2Metrics(detailRequests = 5.0, detailRefetchedWithinCap = ok, detailNotRefetched300ms = ok), listRequests = 100.0).pass).isNull()
        assertThat(Judge.n1(Stage2Metrics(partnerRequests = 3.0, list300ms = ok), listRequests = 1.0).pass).isNull()
        assertThat(Judge.n1(Stage2Metrics(list300ms = ok), listRequests = 1.0).pass).isTrue()
        assertThat(Judge.n1(Stage2Metrics(list300ms = BucketCount(1.0, 10.0), partnerRequests = 3.0), listRequests = 10.0).pass).isFalse()
    }


    @Test
    fun `M28 리스트가 300ms 안에 0점95면 통과하고 0점94면 실패하며 요청이 없는 서버 간 조회는 건너뛴다고 적는다`() {
        val pass = Judge.n1(Stage2Metrics(list300ms = BucketCount(95.0, 100.0), partnerWithinDeadline = BucketCount(0.0, 0.0)))
        val fail = Judge.n1(Stage2Metrics(list300ms = BucketCount(94.0, 100.0)))

        assertThat(pass.pass).isTrue()
        assertThat(pass.detail).contains("서버 간 조회: 요청이 없어 건너뜀")
        assertThat(fail.pass).isFalse()
    }

    @Test
    fun `N1은 상세 다시 물음은 모두 상한 안이어야 하고 서버 간 조회는 0점99 이상이어야 한다`() {
        assertThat(Judge.n1(Stage2Metrics(detailRefetchedWithinCap = BucketCount(10.0, 10.0))).pass).isTrue()
        assertThat(Judge.n1(Stage2Metrics(detailRefetchedWithinCap = BucketCount(9.0, 10.0))).pass).isFalse()
        assertThat(Judge.n1(Stage2Metrics(partnerWithinDeadline = BucketCount(99.0, 100.0))).pass).isTrue()
        assertThat(Judge.n1(Stage2Metrics(partnerWithinDeadline = BucketCount(98.0, 100.0))).pass).isFalse()
        assertThat(Judge.n1(Stage2Metrics(detailNotRefetched300ms = BucketCount(94.0, 100.0))).pass).isFalse()
    }

    @Test
    fun `요청이 하나도 없으면 N1은 판정 불가다`() {
        assertThat(Judge.n1(Stage2Metrics()).pass).isNull()
    }

    // ---- I4 (방언 A와 B가 섞임) ----

    private class RecordingTruth(private val d: GroundTruth) : GroundTruth by d {
        val priceCheckSuppliers = mutableListOf<String>()

        override fun priceChecks(supplierId: String, fromMs: Long, toMs: Long): List<PriceCheckRecord> {
            priceCheckSuppliers += supplierId
            return d.priceChecks(supplierId, fromMs, toMs)
        }
    }

    @Test
    fun `M23 방언 A 공급사는 가격 확인 기록과, 방언 B 공급사는 정답과 대조하고 B의 가격 확인 기록은 부르지 않는다`() {
        val check = PriceCheckRecord(19_900, "p1", "o", "A", stay, true, 100)
        val recording = RecordingTruth(FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)), checks = listOf(check)))
        val log = AuditLog(quotes = listOf(quote(null, sid = "S1"), quote(null, sid = "S2")))

        val summary = Judge.judge(config(listOf("I4")), log, metrics(), recording)

        assertThat(summary.verdicts.getValue("I4").pass).isTrue()
        assertThat(recording.priceCheckSuppliers).containsOnly("S1")
        assertThat(summary.measures.i4).isEqualTo(mapOf("S2" to I4Summary(1, 0, 0, 0)))
    }

    @Test
    fun `방언 B의 기록이 정답과 맞지 않으면 I4는 실패한다`() {
        val log = AuditLog(quotes = listOf(quote(null, sid = "S2", total = 777)))

        val summary = Judge.judge(config(listOf("I4")), log, metrics(), truth)

        assertThat(summary.verdicts.getValue("I4").pass).isFalse()
        assertThat(summary.measures.i4?.getValue("S2")?.violations).isEqualTo(1)
    }

    // ---- 이론 한계 ----

    @Test
    fun `M31 seen stays를 읽지 못해도 이론 한계만 null이고 이유가 남으며 다른 판정은 그대로다`() {
        val summary = Judge.judge(
            config(listOf("I2", "Q3"), theory = TheorySource.Unavailable("seen:stays를 읽지 못함: boom")),
            AuditLog(), metrics(), truth,
        )

        val limit = summary.measures.theoreticalLimit!!
        assertThat(limit.binaryOptimal).isNull()
        assertThat(limit.running).isNull()
        assertThat(limit.note).contains("seen:stays")
        assertThat(summary.measures.theoreticalFreshness).isNull()
        assertThat(summary.verdicts.getValue("I2").pass).isTrue()
        assertThat(summary.verdicts.getValue("Q3").pass).isTrue()
    }

    @Test
    fun `정책과 대상이 있으면 summary에 이론 한계와 대상 수가 들어간다`() {
        val targets = listOf(
            io.github.pkdgood.metasearchlayer.core.policy.PolicyTarget(4.0, 1.0),
            io.github.pkdgood.metasearchlayer.core.policy.PolicyTarget(1.0, 1.0),
        )
        val policy = object : io.github.pkdgood.metasearchlayer.core.policy.SyncPolicy {
            override val name = "fixed"
            override fun rates(targets: List<io.github.pkdgood.metasearchlayer.core.policy.PolicyTarget>, observationsPerSec: Double, maxRate: Double) =
                DoubleArray(targets.size) { 1.0 }
        }
        val theory = TheorySource.Inputs(mapOf("S1" to SupplierTargets(targets, 2.0, gaugeTargets = 3.0)), { policy }, "uniform", 10.0)

        val limit = Judge.judge(config(emptyList(), theory = theory), AuditLog(), metrics(), truth).measures.theoreticalLimit!!

        // (4 × 1/2 + 1 × 1/2) ÷ 5 = 0.5
        assertThat(limit.running).isEqualTo(0.5)
        assertThat(limit.targets.getValue("S1")).isEqualTo(TargetCounts(2, 3.0))
        assertThat(limit.observationsPerSec).containsEntry("S1", 2.0)
        assertThat(limit.note).isNull()
    }

    // ---- 계산선 ----

    @Test
    fun `M38 리스트, 상세, 서버 간 조회, 결제 확인 요청 수로 계산선이 손 계산과 일치한다`() {
        // 600초. 리스트 1200건(2/초), 상세 600건(1/초), 서버 간 조회 300건(0.5/초), 결제 확인 60건(0.1/초)
        // callsPerDetail auto = 1.0 + 0.35. (2 × 2 + 1 × 1.35 + 0.5 × 1) × 0.3 + 0.1 = 1.755 + 0.1
        val model = LegacyModel(2.0, 0.7, callsPerDetail = 1.35, callsPerPartnerRequest = 1.0)

        val legacy = Theory.legacyCallsPerSec(1200, 60, 600.0, model, detailRequests = 600, partnerRequests = 300)

        assertThat(legacy).isEqualTo(1.855, org.assertj.core.data.Offset.offset(1e-9))
        assertThat(Theory.demandToBudget(legacy, listOf(s1, s2))).isEqualTo(1.855 / 20, org.assertj.core.data.Offset.offset(1e-9))
    }

    @Test
    fun `M40 상세와 서버 간 조회가 0이면 계산선과 listRps는 1단계 식과 같다`() {
        val model = LegacyModel(2.0, 0.7, callsPerDetail = 1.35)

        val legacy = Theory.legacyCallsPerSec(1200, 60, 600.0, model)
        val rps = Theory.listRpsFor(0.5, listOf(SupplierLimit(600, 60.0)), 3.0, 0.01, model)

        assertThat(legacy).isEqualTo(2.0 * 2.0 * 0.3 + 0.1, org.assertj.core.data.Offset.offset(1e-9))
        assertThat(rps).isEqualTo(5.0 / 1.81, org.assertj.core.data.Offset.offset(1e-9))
    }
}
