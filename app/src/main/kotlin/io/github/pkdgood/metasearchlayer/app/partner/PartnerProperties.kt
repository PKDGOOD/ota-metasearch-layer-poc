package io.github.pkdgood.metasearchlayer.app.partner

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("metasearchlayer.partner")
data class PartnerProperties(
    /** 서버 간 조회의 응답 시한(06 문서 5절). 08 문서 2.2의 버킷 경계도 이 값에서 온다 */
    val deadlineMs: Long = 500,
)
