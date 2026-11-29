package io.github.pkdgood.metasearchlayer.app.detail

import org.springframework.boot.context.properties.ConfigurationProperties

/** 09 문서 9절의 `metasearchlayer.detail`. 기본값 가운데 일부는 초안 값이다. */
@ConfigurationProperties("metasearchlayer.detail")
data class DetailProperties(
    /** 상세 요청이 재조회를 기다리는 상한 */
    val waitCapMs: Long = 1000,
) {
    init {
        require(waitCapMs > 0) { "wait-cap-ms는 0보다 커야 한다: $waitCapMs" }
    }
}
