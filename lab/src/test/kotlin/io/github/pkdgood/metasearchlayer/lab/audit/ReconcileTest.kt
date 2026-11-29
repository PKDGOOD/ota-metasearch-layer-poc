package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.DetailSampleSupplier
import io.github.pkdgood.metasearchlayer.core.event.ListedPrice
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** 2단계 사후 대조: U3 가격 일치율, U4 리스트의 정직함, U2 연속 실패, 방언 B의 I4 (08 문서 6.3, 6.4) */
class ReconcileTest {
    private val stay = "2027-01-10:2:2-0"

    private fun supplier(sid: String = "S1", total: Long? = 100, refetch: String = "NOT_NEEDED", confirmedAtMs: Long = 1_000) =
        DetailSampleSupplier(sid, total != null, refetch, total?.let { "o" }, total?.let { "A" }, total, confirmedAtMs)

    private fun detail(
        screen: String, atMs: Long = 10_000, suppliers: List<DetailSampleSupplier>,
        listed: ListedPrice? = ListedPrice("S1", 100, 1_000, 5_000), property: String = "p1",
    ) = DetailSample("d-$screen-$atMs", atMs, "c1", screen, "rg001", property, stay, listed, suppliers)

    private fun quote(
        screen: String, atMs: Long, result: String, option: String = "o", validUntilMs: Long? = null,
        checkedAtMs: Long? = atMs - 100, sid: String = "S1", total: Long = 100,
    ) = QuoteRecord(
        "q-$screen-$atMs", atMs, "c1", sid, "p1", "rm", option, "A", stay, total, result, null, total, validUntilMs,
        screenId = screen, checkedAtMs = checkedAtMs,
    )

    // ---- U3, U4 ----

    @Test
    fun `M17 가격 쌍은 일치, REFETCHED, CHANGED_BETWEEN, UNEXPLAINED, MISSING으로 나뉜다`() {
        val details = listOf(
            detail("same", suppliers = listOf(supplier(total = 100))),
            detail("refetched", suppliers = listOf(supplier(total = 120, refetch = "REFRESHED", confirmedAtMs = 9_000))),
            detail("timedOut", suppliers = listOf(supplier(total = 120, refetch = "TIMED_OUT", confirmedAtMs = 9_000))),
            detail("between", suppliers = listOf(supplier(total = 120, refetch = "NOT_NEEDED", confirmedAtMs = 9_000))),
            detail("unexplained", suppliers = listOf(supplier(total = 120, refetch = "NOT_NEEDED", confirmedAtMs = 1_000))),
            detail("missing", suppliers = listOf(supplier(sid = "S2"))),
        )

        val honesty = PriceHonesty.compute(details, FakeGroundTruth())

        assertThat(honesty.pairs).isEqualTo(6)
        assertThat(honesty.matched).isEqualTo(1)
        assertThat(honesty.mismatch).containsExactlyInAnyOrderEntriesOf(
            mapOf("MISSING" to 1, "REFETCHED" to 2, "CHANGED_BETWEEN" to 1, "UNEXPLAINED" to 1),
        )
        assertThat(honesty.priceMatchRate).isEqualTo(1.0 / 6)
    }

    @Test
    fun `쌍은 화면마다 listed가 있는 가장 이른 상세 기록 하나이고 listed가 없는 주기 재호출은 쌍이 아니다`() {
        val details = listOf(
            detail("s1", atMs = 20_000, suppliers = listOf(supplier(total = 999)), listed = null),
            detail("s1", atMs = 10_000, suppliers = listOf(supplier(total = 100))),
            detail("s2", atMs = 10_000, suppliers = listOf(supplier(total = 100)), listed = null),
        )

        val honesty = PriceHonesty.compute(details, FakeGroundTruth())

        assertThat(honesty.pairs).isEqualTo(1)
        assertThat(honesty.matched).isEqualTo(1)
    }

    @Test
    fun `M18 상세에서 모든 공급사가 예약 불가이고 정답은 리스트를 본 시각에 팔 수 있다가 상세를 연 시각에 없으면 그사이 품절이다`() {
        val truth = FakeGroundTruth(bookableAt = { _, _, at -> if (at <= 5_000) setOf("p1") else emptySet() })

        val honesty = PriceHonesty.compute(listOf(detail("s1", suppliers = listOf(supplier(total = null)))), truth)

        assertThat(honesty.unbookableInDetail).isEqualTo(1)
        assertThat(honesty.soldOutMeanwhile).isEqualTo(1)
        assertThat(honesty.unbookableButBookable).isZero()
        assertThat(honesty.unbookableInDetailRate).isEqualTo(1.0)
    }

    @Test
    fun `M19 상세에서 예약 불가인데 정답은 상세를 연 시각에 팔 수 있으면 그사이 품절이 아니라 unbookableButBookable이다`() {
        val truth = FakeGroundTruth(bookable = mapOf("rg001" to stay to setOf("p1")))

        val honesty = PriceHonesty.compute(listOf(detail("s1", suppliers = emptyList())), truth)

        assertThat(honesty.unbookableInDetail).isEqualTo(1)
        assertThat(honesty.soldOutMeanwhile).isZero()
        assertThat(honesty.unbookableButBookable).isEqualTo(1)
    }

    @Test
    fun `쌍이 2000개를 넘으면 screenId 해시 순의 앞 2000개만 U4에 쓰고 같은 입력이면 같은 쌍이다`() {
        val details = (0 until 2_100).map { detail("s$it", suppliers = listOf(supplier(total = 100))) }

        val a = PriceHonesty.compute(details, FakeGroundTruth())
        val b = PriceHonesty.compute(details.reversed(), FakeGroundTruth())

        assertThat(a.pairs).isEqualTo(2_100)
        assertThat(a.pairsUsed).isEqualTo(2_000)
        assertThat(b).isEqualTo(a)
    }

    // ---- U2 ----

    private val truthStable = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)))

    @Test
    fun `M14 둘째 실패의 정답이 첫 실패 시각과 확인 시각에서 같으면 avoidable이고 다르면 afterRefresh다`() {
        val quotes = listOf(
            quote("s1", 10_000, "CHANGED", validUntilMs = 70_000),
            quote("s1", 20_000, "SOLD_OUT", checkedAtMs = 19_900),
        )
        val changedAfter = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L, 15_000L to 130L)))

        val avoidable = SecondFailures.compute(quotes, truthStable)
        val afterRefresh = SecondFailures.compute(quotes, changedAfter)

        assertThat(avoidable).isEqualTo(SecondFailures(avoidable = 1, afterRefresh = 0, reselectedScreens = 1))
        assertThat(afterRefresh).isEqualTo(SecondFailures(avoidable = 0, afterRefresh = 1, reselectedScreens = 1))
    }

    @Test
    fun `M15 첫 실패 뒤 유효 시간이 지나서 온 둘째 실패는 세지 않는다`() {
        val quotes = listOf(
            quote("s1", 10_000, "CHANGED", validUntilMs = 70_000),
            quote("s1", 70_001, "CHANGED"),
        )

        assertThat(SecondFailures.compute(quotes, truthStable)).isEqualTo(SecondFailures(0, 0, 0))
    }

    @Test
    fun `M16 유효 시간이 없는 첫 실패는 60초 창이라 50초 뒤의 둘째 실패를 센다`() {
        val quotes = listOf(
            quote("s1", 10_000, "CHANGED", sid = "S2", validUntilMs = null),
            quote("s1", 60_000, "CHANGED", sid = "S2"),
        )
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)))

        assertThat(SecondFailures.compute(quotes, truth).avoidable).isEqualTo(1)
    }

    @Test
    fun `M16a 창은 validUntilMs까지라서 확인과 재조회에 걸린 시간만큼 길어지지 않는다`() {
        // checkedAtMs = t, validUntilMs = t + 60초, 기록 시각 = t + 3초(재조회에 3초). 둘째 실패가 t + 61초
        val t = 100_000L
        val quotes = listOf(
            quote("s1", t + 3_000, "CHANGED", checkedAtMs = t, validUntilMs = t + 60_000),
            quote("s1", t + 61_000, "CHANGED"),
        )

        assertThat(SecondFailures.compute(quotes, truthStable)).isEqualTo(SecondFailures(0, 0, 0))
    }

    @Test
    fun `첫 실패가 없거나 두 번째 결제가 성공이면 다시 고른 화면으로만 센다`() {
        val quotes = listOf(
            quote("s1", 10_000, "CHANGED", validUntilMs = 70_000), quote("s1", 20_000, "MATCH"),
            quote("s2", 10_000, "MATCH"), quote("s2", 20_000, "MATCH"),
            quote(screen = "s3", atMs = 10_000, result = "CHANGED", validUntilMs = 70_000).copy(screenId = null),
        )

        assertThat(SecondFailures.compute(quotes, truthStable)).isEqualTo(SecondFailures(0, 0, 1))
    }

    // ---- 방언 B의 I4 ----

    @Test
    fun `M22 방언 B의 MATCH는 확인 시각의 정답과 같으면 통과하고 앞 끝만 다르면 응답 시각으로 통과하며 둘 다 다르면 위반이고 확인 시각이 없으면 판정 불가다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L, 9_950L to 130L)))
        fun q(atMs: Long, total: Long, checkedAtMs: Long?) = quote("s", atMs, "MATCH", sid = "S2", total = total, checkedAtMs = checkedAtMs)

        val same = QuoteAudit.verifyDirect(listOf(q(10_000, 100, 9_900)), truth)
        val atEnd = QuoteAudit.verifyDirect(listOf(q(10_000, 130, 9_900)), truth)
        val neither = QuoteAudit.verifyDirect(listOf(q(10_000, 777, 9_900)), truth)
        val unknown = QuoteAudit.verifyDirect(listOf(q(10_000, 100, null)), truth)

        assertThat(same).isEqualTo(QuoteAudit.DirectResult(1, 0, 0, 0))
        assertThat(atEnd).isEqualTo(QuoteAudit.DirectResult(1, 0, 1, 0))
        assertThat(neither.violations).isEqualTo(1)
        assertThat(unknown.unverifiable).isEqualTo(1)
        assertThat(QuoteAudit.directVerdict(mapOf("S2" to same)).pass).isTrue()
        assertThat(QuoteAudit.directVerdict(mapOf("S2" to atEnd)).pass).isTrue()
        assertThat(QuoteAudit.directVerdict(mapOf("S2" to neither)).pass).isFalse()
        assertThat(QuoteAudit.directVerdict(mapOf("S2" to unknown)).pass).isNull()
        assertThat(QuoteAudit.directVerdict(mapOf("S2" to neither, "S3" to unknown)).pass).isFalse()
    }
}
