package io.github.pkdgood.metasearchlayer.mocksupplier.engine

/**
 * 변경률 배율의 시간표. 관리용 API가 배율을 바꾸면 그 시각부터 새 배율이 적용된다.
 *
 * 변경은 "배율을 시간에 대해 적분한 값"(시간 단위)이 단위의 변경 간격 합에 닿을 때 일어난다.
 * 그래서 이력은 배율을 바꾼 시각들에만 기대고, 언제 누가 조회해서 이어 붙이는지와 무관하다.
 */
class ChangeSchedule(startMs: Long) {
    private val starts = ArrayList<Long>().apply { add(startMs) }
    private val multipliers = ArrayList<Double>().apply { add(1.0) }
    private val cumulative = ArrayList<Double>().apply { add(0.0) }

    /** [atMs]부터 배율을 바꾼다. 과거로는 되돌리지 않는다. */
    @Synchronized
    fun setMultiplier(atMs: Long, multiplier: Double) {
        require(multiplier >= 0.0) { "배율은 0 이상: $multiplier" }
        val last = starts.lastIndex
        if (atMs <= starts[last]) {
            multipliers[last] = multiplier
            return
        }
        val hoursAtNew = hoursUntil(atMs)
        starts.add(atMs)
        multipliers.add(multiplier)
        cumulative.add(hoursAtNew)
    }

    /** 시작부터 [tMs]까지 배율을 적분한 값. 단위는 시간. */
    @Synchronized
    fun hoursUntil(tMs: Long): Double {
        if (tMs <= starts[0]) return 0.0
        val i = indexAtTime(tMs)
        return cumulative[i] + (tMs - starts[i]) / MS_PER_HOUR * multipliers[i]
    }

    /** 적분값이 [hours]가 되는 시각. [hours]는 지금까지 시간표가 닿은 범위 안이어야 한다. */
    @Synchronized
    fun timeAt(hours: Double): Long {
        var i = cumulative.lastIndex
        while (i > 0 && cumulative[i] > hours) i--
        val m = multipliers[i]
        return if (m <= 0.0) starts[i] else starts[i] + Math.round((hours - cumulative[i]) / m * MS_PER_HOUR)
    }

    private fun indexAtTime(tMs: Long): Int {
        var i = starts.lastIndex
        while (i > 0 && starts[i] > tMs) i--
        return i
    }

    private companion object {
        const val MS_PER_HOUR = 3_600_000.0
    }
}
