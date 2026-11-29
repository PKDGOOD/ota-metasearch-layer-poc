package io.github.pkdgood.metasearchlayer.mocksupplier.engine

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * 판매 기간(03 문서 9절). 오늘은 그 시각(UTC)의 날짜이고, 체크인이 `[오늘, 오늘 + days)` 안인 숙박을 판다.
 * 박수는 따지지 않는다. 기간 밖의 숙박은 엔진의 변경 단위를 건드리지 않아야 하므로 호출하는 쪽이 엔진에 묻기 전에 걸러낸다.
 */
class SalesWindow(private val days: Int) {
    enum class Position {
        /** 체크인이 오늘보다 이름. 팔 수 없는 것이 아니라 물을 수 없는 것이다 */
        PAST,
        OPEN,

        /** 체크인이 `오늘 + days` 이상. 판매 불가 */
        BEYOND,
    }

    fun today(atMs: Long): LocalDate = Instant.ofEpochMilli(atMs).atOffset(ZoneOffset.UTC).toLocalDate()

    fun position(checkIn: LocalDate, atMs: Long): Position {
        val today = today(atMs)
        return when {
            checkIn.isBefore(today) -> Position.PAST
            checkIn.isBefore(today.plusDays(days.toLong())) -> Position.OPEN
            else -> Position.BEYOND
        }
    }
}
