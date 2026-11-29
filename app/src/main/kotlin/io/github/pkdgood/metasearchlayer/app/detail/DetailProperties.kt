package io.github.pkdgood.metasearchlayer.app.detail

import org.springframework.boot.context.properties.ConfigurationProperties

/** 09 문서 9절의 `metasearchlayer.detail`. 기본값 가운데 일부는 초안 값이다. */
@ConfigurationProperties("metasearchlayer.detail")
data class DetailProperties(
    /** 상세 요청이 재조회를 기다리는 상한 */
    val waitCapMs: Long = 1000,
    /** 바뀌었을 확률 p가 이 값을 넘으면 재조회 대상(초안 값) */
    val recheckThreshold: Double = 0.1,
) {
    init {
        require(recheckThreshold in 0.0..1.0) { "recheck-threshold는 0 이상 1 이하여야 한다: $recheckThreshold" }
        require(waitCapMs > 0) { "wait-cap-ms는 0보다 커야 한다: $waitCapMs" }
    }
}
