package io.github.pkdgood.metasearchlayer.app.sync.rate

import kotlin.math.ln

/** 통계에서 초당 변경 빈도를 구하는 식(07 문서 8절). Redis와 시계에 기대지 않는다. */
class RateMath(initialPerHour: Double, private val priorIntervals: Double) {
    /** 공급사 평균이 없을 때의 요금 유형 하나의 초당 빈도 */
    val initialPerSec: Double = initialPerHour / 3600.0

    /** 간격이 고르다고 볼 때의 추정(Cho, Garcia-Molina 2003). n > 0, t는 ms. 초당. */
    fun est(n: Double, c: Double, t: Double): Double {
        val meanIntervalSec = t / n / 1000.0
        return -ln((n - c + 0.5) / (n + 0.5)) / meanIntervalSec
    }

    /** 관측이 적으면 prior에서 출발하는 요금 유형 하나의 초당 빈도. n = 0이면 prior. */
    fun shrunk(n: Double, c: Double, t: Double, prior: Double): Double =
        if (n <= 0.0) prior else (n * est(n, c, t) + priorIntervals * prior) / (n + priorIntervals)

    /** 공급사 평균 Δ_s. 통계가 없으면 initial-per-hour. */
    fun supplier(n: Double, c: Double, t: Double): Double = shrunk(n, c, t, initialPerSec)

    /** 대상 Δ = 요금 유형 수 × Δ_rt */
    fun target(rateTypeCount: Int, n: Double, c: Double, t: Double, supplierRate: Double): Double =
        rateTypeCount * shrunk(n, c, t, supplierRate)
}
