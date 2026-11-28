package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.ListSampleItem
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MeasuresTest {
    private val stay = "2027-01-10:2:2-0"

    private fun item(option: String, total: Long) = ListSampleItem("p1", "S1", "rm", option, "A", total, 0)

    private fun sample(atMs: Long, vararg items: ListSampleItem, region: String = "r01", stayKey: String = stay, firstPage: Boolean = true) =
        ListSample("req-$atMs", atMs, "c", region, stayKey, firstPage, items.toList())

    private fun snapshot(atMs: Long, vararg listable: String, region: String = "r01", stayKey: String = stay) =
        CoverageSnapshot("req-$atMs", atMs, region, stayKey, listable.toList())

    @Test
    fun `M1 정답과 금액이 다른 항목은 실시간 일치율에서 불일치로 센다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o1" to listOf(0L to 100L), "o2" to listOf(0L to 200L, 500L to 250L)))
        val samples = listOf(sample(1_000, item("o1", 100), item("o2", 200)))

        val ratio = Measures.realtimeMatch(samples, truth)

        assertThat(ratio).isEqualTo(Ratio(1, 2))
        assertThat(ratio.rate).isEqualTo(0.5)
    }

    @Test
    fun `정답이 품절이면 금액이 같아도 불일치다`() {
        val truth = FakeGroundTruth(optionHistory = mapOf("o1" to listOf(0L to 100L, 500L to null)))

        val ratio = Measures.realtimeMatch(listOf(sample(1_000, item("o1", 100))), truth)

        assertThat(ratio.rate).isEqualTo(0.0)
    }

    @Test
    fun `M2 팔 수 있는데 리스트에 실리지 않는 숙소만큼 포함률이 낮다`() {
        val truth = FakeGroundTruth(bookable = mapOf(("r01" to stay) to setOf("p1", "p2", "p3", "p4")))
        val cells = Measures.coverageCells(listOf(snapshot(1_000, "p1", "p2", "p3", "pX")), truth)

        val ratio = Measures.listInclusion(cells)

        assertThat(ratio.rate).isEqualTo(0.75)
    }

    @Test
    fun `팔 수 있는 숙소가 없는 스냅샷은 포함률 계산에서 뺀다`() {
        val truth = FakeGroundTruth(bookable = mapOf(("r01" to stay) to setOf("p1")))
        val cells = Measures.coverageCells(
            listOf(snapshot(1_000, "p1"), snapshot(2_000, "p9", region = "r02")),
            truth,
        )

        assertThat(cells).hasSize(1)
        assertThat(Measures.listInclusion(cells).rate).isEqualTo(1.0)
    }

    @Test
    fun `상위 80퍼센트 조건에 속한 스냅샷만으로 포함률을 계산한다`() {
        val hot = "2027-01-10:1:2-0"
        val cold = "2027-01-11:1:2-0"
        val samples = (1..9).map { sample(it.toLong(), item("o", 1), stayKey = hot) } + sample(10, item("o", 1), stayKey = cold)
        val truth = FakeGroundTruth(
            bookable = mapOf(("r01" to hot) to setOf("p1", "p2"), ("r01" to cold) to setOf("p1", "p2")),
        )
        val cells = Measures.coverageCells(listOf(snapshot(1, "p1", "p2", stayKey = hot), snapshot(2, region = "r01", stayKey = cold)), truth)

        assertThat(Measures.listInclusion(cells).rate).isEqualTo(0.5)
        assertThat(Measures.listInclusionTop80(samples, cells).rate).isEqualTo(1.0)
    }

    @Test
    fun `항목이 빈 리스트인데 그 시각 팔 수 있는 숙소가 있으면 센다`() {
        val truth = FakeGroundTruth(bookable = mapOf(("r01" to stay) to setOf("p1"), ("r02" to stay) to emptySet()))
        val samples = listOf(
            sample(1, region = "r01"),
            sample(2, region = "r02"),
            sample(3, item("o1", 1), region = "r01"),
        )

        assertThat(Measures.emptyListWithBookable(samples, truth)).isEqualTo(1)
    }

    @Test
    fun `뒤쪽 페이지의 빈 응답은 팔 수 있는 숙소가 있어도 세지 않는다`() {
        val truth = FakeGroundTruth(bookable = mapOf(("r01" to stay) to setOf("p1")))
        val samples = listOf(
            sample(1, region = "r01", firstPage = false),
            sample(2, region = "r01", firstPage = true),
        )

        assertThat(Measures.emptyListWithBookable(samples, truth)).isEqualTo(1)
    }

    @Test
    fun `결제 결과별, 사유별로 세고 선택 실패율을 구한다`() {
        fun q(result: String, reason: String? = null) = QuoteRecord("r", 1, "c", "S1", "p", "rm", "o", "A", stay, 1, result, reason, null, null)
        val counts = Measures.quoteCounts(
            listOf(q("MATCH"), q("MATCH"), q("CHANGED"), q("SOLD_OUT"), q("UNVERIFIED", "NO_BUDGET"), q("UNVERIFIED", "TIMEOUT"), q("UNVERIFIED", "NO_BUDGET")),
        )

        assertThat(counts).isEqualTo(QuoteCounts(2, 1, 1, mapOf("NO_BUDGET" to 2, "TIMEOUT" to 1)))
        assertThat(Measures.selectionFailureRate(counts)).isEqualTo(0.5)
        assertThat(Measures.selectionFailureRate(QuoteCounts(0, 0, 0, emptyMap()))).isNull()
    }
}
