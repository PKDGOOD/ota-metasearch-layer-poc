package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.b

import io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a.FixedWindowLimiter

/** 방언 B의 한도 판정 결과. */
enum class Admission { ADMITTED, EXCEEDED, BLOCKED }

/**
 * 방언 B의 제한기 앞단(03 문서 5절). 구간은 방언 A와 같은 [FixedWindowLimiter]로 세고, 넘은 요청이 나오면 그 순간부터
 * `blockFor` 동안 공급사를 차단한다. 차단 중의 요청은 제한기에 닿기 전에 거부하므로 구간의 요청 수에 세지 않고 차단도 늘리지 않는다.
 */
class BlockGate {
    private var blockedUntilMs = Long.MIN_VALUE

    @Synchronized
    fun admit(limiter: FixedWindowLimiter, nowMs: Long, permits: Int, perMs: Long, blockForMs: Long): Admission {
        if (nowMs < blockedUntilMs) return Admission.BLOCKED
        if (limiter.hit(nowMs, permits, perMs)) return Admission.ADMITTED
        blockedUntilMs = nowMs + blockForMs
        return Admission.EXCEEDED
    }

    @Synchronized
    fun reset() {
        blockedUntilMs = Long.MIN_VALUE
    }
}
