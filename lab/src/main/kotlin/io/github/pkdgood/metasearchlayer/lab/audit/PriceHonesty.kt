package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.DetailSample

/**
 * U3 가격 일치율과 U4 리스트의 정직함(08 문서 6.3). 판정하지 않고 측정값을 만든다.
 * 쌍은 화면마다 `listed`가 있는 첫 `DetailSample`이다.
 */
data class PriceHonesty(
    val pairs: Int,
    val matched: Int,
    /** 원인별 어긋난 수. 네 원인 모두 키가 있다 */
    val mismatch: Map<String, Int>,
    /** U4에 쓴 쌍 수(2,000개를 넘으면 앞의 2,000개) */
    val pairsUsed: Int,
    val unbookableInDetail: Int,
    val soldOutMeanwhile: Int,
    /** 상세에서 예약 불가인데 정답상 상세를 연 시각에는 팔 수 있던 쌍 */
    val unbookableButBookable: Int,
) {
    val priceMatchRate: Double? get() = if (pairs == 0) null else matched.toDouble() / pairs
    val unbookableInDetailRate: Double? get() = if (pairsUsed == 0) null else unbookableInDetail.toDouble() / pairsUsed
    val soldOutMeanwhileRate: Double? get() = if (pairsUsed == 0) null else soldOutMeanwhile.toDouble() / pairsUsed

    companion object {
        const val MISSING = "MISSING"
        const val REFETCHED = "REFETCHED"
        const val CHANGED_BETWEEN = "CHANGED_BETWEEN"
        const val UNEXPLAINED = "UNEXPLAINED"
        const val MAX_PAIRS = 2_000

        /** 화면마다 `listed`가 있는 `DetailSample` 중 가장 이른 것 */
        fun pairs(details: List<DetailSample>): List<DetailSample> =
            details.filter { it.listed != null }.groupBy { it.screenId }.values.map { g -> g.minBy { it.atMs } }

        /** 어긋남의 원인(위에서부터 먼저 맞는 것). 일치하면 null */
        fun causeOf(d: DetailSample): String? {
            val listed = d.listed!!
            val s = d.suppliers.firstOrNull { it.supplierId == listed.supplierId } ?: return MISSING
            if (s.cheapestTotalMinor == listed.totalMinor) return null
            val later = s.confirmedAtMs > listed.confirmedAtMs
            return when {
                later && (s.refetch == "REFRESHED" || s.refetch == "TIMED_OUT") -> REFETCHED
                later -> CHANGED_BETWEEN
                else -> UNEXPLAINED
            }
        }

        fun compute(details: List<DetailSample>, truth: GroundTruth): PriceHonesty {
            val all = pairs(details)
            val causes = all.mapNotNull { causeOf(it) }
            val mismatch = listOf(MISSING, REFETCHED, CHANGED_BETWEEN, UNEXPLAINED).associateWith { c -> causes.count { it == c } }

            // 같은 실행이면 같은 쌍을 쓰도록 screenId의 해시 순으로 앞에서 자른다
            val used = all.sortedWith(compareBy<DetailSample> { it.screenId.hashCode() }.thenBy { it.screenId }).take(MAX_PAIRS)
            var unbookable = 0
            var meanwhile = 0
            var unbookableButBookable = 0
            for (d in used) {
                val listed = d.listed!!
                val region = d.regionId
                val nowBookable = truth.bookable(region, d.stayKey, d.atMs)
                if (d.suppliers.none { it.cheapestTotalMinor != null }) {
                    unbookable++
                    if (d.propertyId in nowBookable) unbookableButBookable++
                }
                if (d.propertyId in truth.bookable(region, d.stayKey, listed.listedAtMs) && d.propertyId !in nowBookable) meanwhile++
            }
            return PriceHonesty(all.size, all.size - causes.size, mismatch, used.size, unbookable, meanwhile, unbookableButBookable)
        }
    }
}
