package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord

/** U2 연속 실패(08 문서 6.3). 같은 화면에서 첫 실패 뒤 유효 시간 안의 두 번째 실패를 센다. */
data class SecondFailures(
    /** 첫 실패의 응답(`refreshed`)을 만들 때 이미 알 수 있던 값으로 실패. U2 위반 */
    val avoidable: Int,
    /** 새로 고친 뒤 다시 바뀜. 위반 아님, 보고만 */
    val afterRefresh: Int,
    /** 첫 실패 뒤 유효 시간 안에 확정 결과로 다시 고른 화면 수 */
    val reselectedScreens: Int,
) {
    companion object {
        /** 유효 시간이 없는 공급사(방언 B)의 창. S1의 `priceCheckValidity`와 같은 길이 */
        const val DEFAULT_WINDOW_MS = 60_000L

        private val failed = setOf("CHANGED", "SOLD_OUT")
        private val confirmed = setOf("MATCH", "CHANGED", "SOLD_OUT")

        /** 창은 `f.atMs`부터 `f.validUntilMs`(절대 시각)까지. 없으면 `f.atMs + 60초`. */
        fun windowEnd(f: QuoteRecord): Long = f.validUntilMs ?: (f.atMs + DEFAULT_WINDOW_MS)

        fun compute(quotes: List<QuoteRecord>, truth: GroundTruth): SecondFailures {
            var avoidable = 0
            var afterRefresh = 0
            var reselected = 0
            quotes.filter { it.screenId != null }.groupBy { it.screenId!! }.values.forEach { screen ->
                val ordered = screen.sortedBy { it.atMs }
                val f = ordered.firstOrNull { it.result in failed } ?: return@forEach
                val end = windowEnd(f)
                val later = ordered.filter { it !== f && it.atMs > f.atMs && it.atMs <= end && it.result in confirmed }
                if (later.isNotEmpty()) reselected++
                later.filter { it.result in failed }.forEach { g ->
                    val atFailure = IdealLine.truthAt(truth, g, f.atMs)
                    val atCheck = IdealLine.truthAt(truth, g, g.checkedAtMs ?: g.atMs)
                    if (atFailure == atCheck) avoidable++ else afterRefresh++
                }
            }
            return SecondFailures(avoidable, afterRefresh, reselected)
        }
    }
}
