package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

/**
 * 방언 A의 한도. 시계에 맞춘 고정 구간으로 센다. 구간은 `floor(epoch초 / per초)`이고 구간 안의 요청 수가
 * `permits`를 넘으면 거부한다. 거부한 요청도 센다(실제 공급사에서 흔한 동작이다).
 */
class FixedWindowLimiter {
    private var window = Long.MIN_VALUE
    private var count = 0
    private var max = 0

    /** 요청 하나를 센다. 구간 안의 요청 수가 [permits] 이하면 true. */
    @Synchronized
    fun hit(nowMs: Long, permits: Int, perMs: Long): Boolean {
        val perSeconds = (perMs / 1000).coerceAtLeast(1)
        val current = Math.floorDiv(nowMs / 1000, perSeconds)
        if (current != window) {
            window = current
            count = 0
        }
        count++
        if (count > max) max = count
        return count <= permits
    }

    /** 지금까지 한 구간에 들어온 요청 수의 최댓값. 거부한 요청도 센다. */
    @get:Synchronized
    val windowMax: Int get() = max

    @Synchronized
    fun reset() {
        window = Long.MIN_VALUE
        count = 0
        max = 0
    }
}
