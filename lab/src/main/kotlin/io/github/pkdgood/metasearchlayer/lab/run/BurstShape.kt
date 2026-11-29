package io.github.pkdgood.metasearchlayer.lab.run

/** 부하 시작을 0으로 한 G1의 두 구간(초, 끝 포함 범위의 양 끝). */
data class BurstWindows(val baseline: LongRange, val hold: LongRange)

/** `burst:<배수>:<도달 초>:<유지 초>`의 평상시 구간과 유지 구간. `load/browse.js`의 단계와 같다(08 문서 6절 G1). */
object BurstShape {
    private val pattern = Regex("^burst:([0-9.]+):(\\d+):(\\d+)$")

    /** 평상시 구간이 이보다 짧으면 G1은 판정 불가다. */
    const val MIN_BASELINE_SEC = 20L

    /** 유지 구간이 이보다 짧으면(스크레이프 간격 5초의 2배 미만) G1은 판정 불가다. */
    const val MIN_HOLD_SEC = 10L

    /** burst가 아니면 null. `pre`는 부하 스크립트의 `min(30, floor(DURATION / 4))`. */
    fun windowsSec(shape: String, durationSec: Long): BurstWindows? {
        val m = pattern.matchEntire(shape) ?: return null
        val reach = m.groupValues[2].toLong()
        val hold = m.groupValues[3].toLong()
        val pre = minOf(30L, durationSec / 4)
        val start = pre + reach
        return BurstWindows(0L..pre, start..(start + hold))
    }
}
