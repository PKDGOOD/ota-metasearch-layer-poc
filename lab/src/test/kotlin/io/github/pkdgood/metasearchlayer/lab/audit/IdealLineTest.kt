package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.DetailSampleSupplier
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class IdealLineTest {
    private val stay = "2027-01-10:2:2-0"

    private fun quote(screen: String?, option: String, atMs: Long, result: String = "MATCH", checkedAtMs: Long? = atMs - 100) = QuoteRecord(
        "q-$screen-$atMs", atMs, "c1", "S1", "p1", "rm", option, "A", stay, 100, result, null, 100, null,
        screenId = screen, checkedAtMs = checkedAtMs,
    )

    private fun detail(screen: String, atMs: Long) = DetailSample(
        "d-$screen-$atMs", atMs, "c1", screen, "rg001", "p1", stay, null,
        listOf(DetailSampleSupplier("S1", true, "NOT_NEEDED", "o", "A", 100, atMs)),
    )

    @Test
    fun `M10 들어온 시각과 확인 시각 사이에 정답이 바뀐 건만 이상선 실패로 센다`() {
        val truth = FakeGroundTruth(
            optionHistory = mapOf(
                "changed" to listOf(0L to 100L, 5_000L to 120L),
                "stable" to listOf(0L to 100L),
                "soldOut" to listOf(0L to 100L, 5_000L to null),
            ),
        )
        val quotes = listOf(
            quote("s1", "changed", 10_000), quote("s2", "stable", 10_000), quote("s3", "soldOut", 10_000),
        )
        val details = listOf(detail("s1", 1_000), detail("s2", 1_000), detail("s3", 1_000))

        val ideal = IdealLine.compute(quotes, details, truth)

        assertThat(ideal.targets).isEqualTo(3)
        assertThat(ideal.failures).isEqualTo(2)
        assertThat(ideal.idealFailureRate).isEqualTo(2.0 / 3)
    }

    @Test
    fun `M11 들어온 시각에 팔 수 없던 옵션은 실패로 세지 않고 notSelectable로 센다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("late" to listOf(0L to null, 5_000L to 100L)))

        val ideal = IdealLine.compute(listOf(quote("s1", "late", 10_000)), listOf(detail("s1", 1_000)), truth)

        assertThat(ideal.failures).isZero()
        assertThat(ideal.notSelectable).isEqualTo(1)
        assertThat(ideal.targets).isEqualTo(1)
    }

    @Test
    fun `M12 한 화면의 두 결제 확인 중 첫째만 선택 실패율의 대상이다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)))
        val quotes = listOf(quote("s1", "o", 20_000, "MATCH"), quote("s1", "o", 10_000, "CHANGED"))

        val ideal = IdealLine.compute(quotes, listOf(detail("s1", 1_000)), truth)
        val oneStage = Measures.selectionFailureRate(Measures.quoteCounts(quotes))

        assertThat(ideal.targets).isEqualTo(1)
        assertThat(ideal.selectionFailures).isEqualTo(1)
        assertThat(ideal.firstSelectionFailureRate).isEqualTo(1.0)
        assertThat(oneStage).isEqualTo(0.5)
    }

    @Test
    fun `확정 결과가 아닌 UNVERIFIED는 첫 결제 확인이 아니다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)))
        val quotes = listOf(quote("s1", "o", 5_000, "UNVERIFIED", null), quote("s1", "o", 10_000, "MATCH"))

        val first = IdealLine.firstQuotes(quotes).single()

        assertThat(first.atMs).isEqualTo(10_000)
        assertThat(IdealLine.compute(quotes, listOf(detail("s1", 1_000)), truth).selectionFailures).isZero()
    }

    @Test
    fun `M13 같은 screenId의 DetailSample이 없으면 대상에서 빠지고 unmatched로 센다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)))

        val ideal = IdealLine.compute(listOf(quote("s1", "o", 10_000, "CHANGED")), listOf(detail("other", 1_000)), truth)

        assertThat(ideal.targets).isZero()
        assertThat(ideal.unmatched).isEqualTo(1)
        assertThat(ideal.selectionFailures).isZero()
        assertThat(ideal.idealFailureRate).isNull()
    }

    @Test
    fun `screenId가 없는 1단계 결제 확인은 이상선에 들어가지 않는다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L)))

        val ideal = IdealLine.compute(listOf(quote(null, "o", 10_000)), emptyList(), truth)

        assertThat(ideal.targets).isZero()
        assertThat(ideal.unmatched).isZero()
    }

    @Test
    fun `checkedAtMs가 없으면 기록 시각으로 확인 시각의 정답을 본다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L, 9_000L to 130L)))

        val ideal = IdealLine.compute(listOf(quote("s1", "o", 10_000, checkedAtMs = null)), listOf(detail("s1", 1_000)), truth)

        assertThat(ideal.failures).isEqualTo(1)
    }

    @Test
    fun `참고값은 확인 직전의 마지막 상세 조회 시각을 들어온 시각으로 쓴다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o" to listOf(0L to 100L, 5_000L to 120L)))
        val details = listOf(detail("s1", 1_000), detail("s1", 7_000), detail("s1", 15_000))

        val ideal = IdealLine.compute(listOf(quote("s1", "o", 10_000)), details, truth)

        assertThat(ideal.failures).isEqualTo(1)
        assertThat(ideal.failuresAtLastView).isZero()
        assertThat(ideal.idealFailureRateAtLastView).isEqualTo(0.0)
    }
}
