package io.github.pkdgood.metasearchlayer.core.supplier

import java.time.Duration
import java.time.Instant

sealed interface AdapterResult<out T> {
    data class Ok<T>(val value: T) : AdapterResult<T>

    /** 한도를 넘었다고 공급사가 알렸다. */
    data class Throttled(val retryAfter: Duration?) : AdapterResult<Nothing>

    /** 일정 시간 전부 거부된다고 공급사가 알렸다. */
    data class Blocked(val until: Instant?) : AdapterResult<Nothing>

    /** 그 밖의 실패: 시간 초과, 연결 실패, 5xx, 형식이 깨진 응답, 인증 실패. */
    data class Failed(val kind: FailureKind, val detail: String) : AdapterResult<Nothing>
}

enum class FailureKind { TIMEOUT, CONNECT, SERVER_ERROR, MALFORMED, AUTH, OTHER }
