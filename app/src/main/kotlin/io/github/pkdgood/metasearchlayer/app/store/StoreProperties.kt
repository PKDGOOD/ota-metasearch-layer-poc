package io.github.pkdgood.metasearchlayer.app.store

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("metasearchlayer.store")
data class StoreProperties(
    /** 새로 반영된 관측이 없는 채로 두는 최대 시간(05 문서 4절). 기본 7일 */
    val idleTtlMs: Long = 7L * 24 * 60 * 60 * 1000,
)
