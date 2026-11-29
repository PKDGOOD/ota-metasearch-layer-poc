package io.github.pkdgood.metasearchlayer.lab.run

/** `burst:<배수>:<도달 초>:<유지 초>`의 유지 구간. `load/browse.js`의 단계와 같다(08 문서 6절 G1). */
object BurstShape {
    private val pattern = Regex("^burst:([0-9.]+):(\\d+):(\\d+)$")

    /** 부하 시작을 0으로 한 유지 구간(초). burst가 아니면 null. `pre`는 부하 스크립트의 `min(30, floor(DURATION / 4))`. */
    fun holdRangeSec(shape: String, durationSec: Long): LongRange? {
        val m = pattern.matchEntire(shape) ?: return null
        val reach = m.groupValues[2].toLong()
        val hold = m.groupValues[3].toLong()
        val pre = minOf(30L, durationSec / 4)
        val start = pre + reach
        return start..(start + hold)
    }
}
