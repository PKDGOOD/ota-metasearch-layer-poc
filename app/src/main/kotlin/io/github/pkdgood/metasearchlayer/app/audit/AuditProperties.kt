package io.github.pkdgood.metasearchlayer.app.audit

import org.springframework.boot.context.properties.ConfigurationProperties

/** 접두사 `metasearchlayer.audit`. 기본값은 08 문서 1절. */
@ConfigurationProperties(prefix = "metasearchlayer.audit")
data class AuditProperties(
    val topic: String = "audit-events",
    val listSampleRate: Double = 0.02,
    val coverageSampleRate: Double = 0.002,
)
