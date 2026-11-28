package io.github.pkdgood.metasearchlayer.app.projector

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("metasearchlayer.projector")
data class ProjectorProperties(
    /** publish가 브로커의 기록 확인을 기다리는 시간(05 문서 3절) */
    val publishTimeoutMs: Long = 3000,
)
