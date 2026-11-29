package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord

/**
 * 이상선(08 문서 6.2)과 첫 결제 확인의 선택 실패율(6.3 U1).
 * 같은 집합(화면마다 첫 결제 확인 가운데 들어온 시각을 아는 것)에서 둘을 재야 차이가 서비스 탓이 된다.
 */
data class IdealLine(
    /** 이상선과 U1의 대상 수 */
    val targets: Int,
    /** 들어온 시각에는 팔 수 있었는데 확인 시각에 값이 바뀌었거나 팔 수 없게 된 건 */
    val failures: Int,
    /** 들어온 시각에 정답상 팔 수 없던 건. 이상선에서는 성공으로 센다 */
    val notSelectable: Int,
    /** 같은 `screenId`의 `DetailSample`이 없어 대상에서 뺀 건 */
    val unmatched: Int,
    /** 대상 중 실제 결과가 `CHANGED`나 `SOLD_OUT`인 건(U1의 분자) */
    val selectionFailures: Int,
    /** 참고값: 들어온 시각을 그 결제 확인 직전의 마지막 `DetailSample`로 바꿔 센 실패 수 */
    val failuresAtLastView: Int,
) {
    val idealFailureRate: Double? get() = ratio(failures)
    val firstSelectionFailureRate: Double? get() = ratio(selectionFailures)
    val idealFailureRateAtLastView: Double? get() = ratio(failuresAtLastView)

    private fun ratio(n: Int): Double? = if (targets == 0) null else n.toDouble() / targets

    companion object {
        private val confirmed = setOf("MATCH", "CHANGED", "SOLD_OUT")

        /** 화면(`screenId`)마다 첫 결제 확인. `atMs`가 가장 이르고 확정 결과(`MATCH`, `CHANGED`, `SOLD_OUT`)인 것. `screenId`가 null이면 제외. */
        fun firstQuotes(quotes: List<QuoteRecord>): List<QuoteRecord> =
            quotes.filter { it.screenId != null && it.result in confirmed }
                .groupBy { it.screenId!! }
                .values
                .map { group -> group.minBy { it.atMs } }

        fun compute(quotes: List<QuoteRecord>, details: List<DetailSample>, truth: GroundTruth): IdealLine {
            val byScreen = details.groupBy { it.screenId }
            var targets = 0
            var failures = 0
            var notSelectable = 0
            var unmatched = 0
            var selectionFailures = 0
            var failuresAtLastView = 0
            for (q in firstQuotes(quotes)) {
                val seen = byScreen[q.screenId].orEmpty()
                val enter = seen.minOfOrNull { it.atMs }
                if (enter == null) {
                    unmatched++
                    continue
                }
                targets++
                if (q.result != "MATCH") selectionFailures++
                val check = q.checkedAtMs ?: q.atMs
                val lastView = seen.map { it.atMs }.filter { it <= q.atMs }.maxOrNull() ?: enter
                val atEnter = truthAt(truth, q, enter)
                val atCheck = truthAt(truth, q, check)
                if (!atEnter.available) notSelectable++ else if (changed(atEnter, atCheck)) failures++
                val atLast = truthAt(truth, q, lastView)
                if (atLast.available && changed(atLast, atCheck)) failuresAtLastView++
            }
            return IdealLine(targets, failures, notSelectable, unmatched, selectionFailures, failuresAtLastView)
        }

        private fun changed(before: TruthOption, after: TruthOption) = !after.available || after.total != before.total

        fun truthAt(truth: GroundTruth, q: QuoteRecord, atMs: Long): TruthOption =
            truth.option(q.supplierId, q.propertyId, q.roomTypeId, q.optionId, q.rateType, q.stayKey, atMs)
    }
}
