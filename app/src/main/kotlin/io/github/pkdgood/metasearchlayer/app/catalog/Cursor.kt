package io.github.pkdgood.metasearchlayer.app.catalog

import java.util.Base64

/** 리스트 커서. 마지막으로 살펴본 숙소의 순위 정수를 Base64로 감쌌다(06 문서 1절). */
object Cursor {
    fun encode(rank: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(rank.toString().toByteArray())

    /** 풀리지 않거나 음수면 null */
    fun decode(cursor: String): Int? = try {
        String(Base64.getUrlDecoder().decode(cursor)).toIntOrNull()?.takeIf { it >= 0 }
    } catch (e: IllegalArgumentException) {
        null
    }
}
