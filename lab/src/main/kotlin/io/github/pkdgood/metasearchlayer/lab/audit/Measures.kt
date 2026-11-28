package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord

/** 비율의 분자와 분모. 표본이 없으면 [rate]는 null이다. */
data class Ratio(val hit: Long, val total: Long) {
    val rate: Double? get() = if (total == 0L) null else hit.toDouble() / total
}

data class QuoteCounts(
    val match: Int,
    val changed: Int,
    val soldOut: Int,
    /** reason별 */
    val unverified: Map<String, Int>,
)

/** 리스트 응답 표본과 커버리지 스냅샷을 응답 시각의 정답과 대조한 측정값(08 문서 6절). */
object Measures {
    /** `ListSample`의 항목마다 그 시각의 정답과 비교한다. 팔 수 있고 금액이 같으면 일치. */
    fun realtimeMatch(samples: List<ListSample>, truth: GroundTruth): Ratio {
        var hit = 0L
        var total = 0L
        samples.forEach { s ->
            s.items.forEach { item ->
                val t = truth.option(item.supplierId, item.propertyId, item.roomTypeId, item.optionId, item.rateType, s.stayKey, s.atMs)
                total++
                if (t.available && t.total == item.totalMinor) hit++
            }
        }
        return Ratio(hit, total)
    }

    /** 스냅샷 하나의 대조 결과. `bookable`이 빈 스냅샷은 만들지 않는다. */
    data class CoverageCell(val regionId: String, val stayKey: String, val listed: Int, val bookable: Int)

    fun coverageCells(snapshots: List<CoverageSnapshot>, truth: GroundTruth): List<CoverageCell> =
        snapshots.mapNotNull { s ->
            val bookable = truth.bookable(s.regionId, s.stayKey, s.atMs)
            if (bookable.isEmpty()) null
            else CoverageCell(s.regionId, s.stayKey, s.listablePropertyIds.toSet().count { it in bookable }, bookable.size)
        }

    /** `|listable ∩ bookable| ÷ |bookable|`. 기록 전체의 합으로 계산한다. */
    fun listInclusion(cells: List<CoverageCell>): Ratio = Ratio(cells.sumOf { it.listed.toLong() }, cells.sumOf { it.bookable.toLong() })

    /**
     * (지역, 조합)을 `ListSample`에 나온 횟수 순으로 늘어놓고 누적 80%까지의 조건에 속한 스냅샷만으로 계산한 포함률.
     * 80%를 처음 넘기는 조건까지 넣는다.
     */
    fun listInclusionTop80(samples: List<ListSample>, cells: List<CoverageCell>): Ratio {
        val counts = samples.groupingBy { it.regionId to it.stayKey }.eachCount().entries.sortedByDescending { it.value }
        val threshold = counts.sumOf { it.value } * 0.8
        val top = mutableSetOf<Pair<String, String>>()
        var cumulative = 0
        for ((condition, n) in counts) {
            if (cumulative >= threshold) break
            top += condition
            cumulative += n
        }
        return listInclusion(cells.filter { (it.regionId to it.stayKey) in top })
    }

    /** 항목이 없는 첫 페이지 `ListSample` 중 그 시각 `bookable`이 비어 있지 않은 건수. 뒤쪽 페이지의 빈 응답은 세지 않는다. */
    fun emptyListWithBookable(samples: List<ListSample>, truth: GroundTruth): Int =
        samples.count { it.firstPage && it.items.isEmpty() && truth.bookable(it.regionId, it.stayKey, it.atMs).isNotEmpty() }

    fun quoteCounts(quotes: List<QuoteRecord>): QuoteCounts = QuoteCounts(
        match = quotes.count { it.result == "MATCH" },
        changed = quotes.count { it.result == "CHANGED" },
        soldOut = quotes.count { it.result == "SOLD_OUT" },
        unverified = quotes.filter { it.result == "UNVERIFIED" }.groupingBy { it.reason ?: "UNKNOWN" }.eachCount(),
    )

    /** (`CHANGED` + `SOLD_OUT`) ÷ (`MATCH` + `CHANGED` + `SOLD_OUT`). 확인된 결제가 없으면 null. */
    fun selectionFailureRate(counts: QuoteCounts): Double? {
        val confirmed = counts.match + counts.changed + counts.soldOut
        return if (confirmed == 0) null else (counts.changed + counts.soldOut).toDouble() / confirmed
    }
}
