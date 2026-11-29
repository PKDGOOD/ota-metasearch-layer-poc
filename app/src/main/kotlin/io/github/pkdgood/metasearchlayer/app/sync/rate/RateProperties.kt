package io.github.pkdgood.metasearchlayer.app.sync.rate

import org.springframework.boot.context.properties.ConfigurationProperties

/** 07 문서 5절의 `metasearchlayer.sync.rate`. */
@ConfigurationProperties("metasearchlayer.sync.rate")
data class RateProperties(
    /** 공급사 평균이 없을 때 요금 유형 하나의 변경 빈도(시간당) */
    val initialPerHour: Double = 1.0,
    /** 공급사 평균에 주는 가상의 간격 수 */
    val priorIntervals: Double = 5.0,
    /** 대상별 통계가 기억하는 간격 수 */
    val maxIntervals: Int = 50,
) {
    init {
        require(initialPerHour > 0.0) { "initial-per-hour는 0보다 커야 한다: $initialPerHour" }
        require(priorIntervals > 0.0) { "prior-intervals는 0보다 커야 한다: $priorIntervals" }
        require(maxIntervals >= 1) { "max-intervals는 1 이상이어야 한다: $maxIntervals" }
    }
}
