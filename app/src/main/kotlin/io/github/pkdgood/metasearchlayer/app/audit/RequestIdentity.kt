package io.github.pkdgood.metasearchlayer.app.audit

import java.util.UUID

/** 요청 헤더 `X-Request-Id`, `X-Client-Id`의 기본값 규칙(08 문서 1절). */
object RequestIdentity {
    const val REQUEST_ID_HEADER = "X-Request-Id"
    const val CLIENT_ID_HEADER = "X-Client-Id"
    const val ANONYMOUS = "anonymous"

    fun requestId(header: String?): String = header?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()

    fun clientId(header: String?): String = header?.takeIf { it.isNotBlank() } ?: ANONYMOUS
}
