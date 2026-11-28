package io.github.pkdgood.metasearchlayer.core.model

import java.time.LocalDate
import java.time.format.DateTimeParseException

data class Occupancy(val adults: Int, val children: Int) {
    init {
        require(adults in 1..8 && children in 0..6) { "인원 범위를 벗어남: adults=$adults, children=$children" }
    }

    /** "2-0" */
    val code: String get() = "$adults-$children"

    companion object {
        /** [code]의 역. 형식이나 범위가 틀리면 IllegalArgumentException. */
        fun parse(code: String): Occupancy {
            val parts = code.split("-")
            require(parts.size == 2) { "인원 코드 형식이 아님: $code" }
            val adults = requireNotNull(parts[0].toIntOrNull()) { "인원 코드 형식이 아님: $code" }
            val children = requireNotNull(parts[1].toIntOrNull()) { "인원 코드 형식이 아님: $code" }
            return Occupancy(adults, children)
        }
    }
}

data class StayQuery(val checkin: LocalDate, val nights: Int, val occupancy: Occupancy) {
    init {
        require(nights in 1..7) { "박수 범위를 벗어남: $nights" }
    }

    val checkout: LocalDate get() = checkin.plusDays(nights.toLong())

    /** Redis 키와 Kafka 메시지에 그대로 쓰는 표기. "2027-01-10:2:2-0". 형식을 바꾸면 인터페이스 명세 변경이다. */
    val key: String get() = "$checkin:$nights:${occupancy.code}"

    companion object {
        /** [key]의 역. 형식이나 범위가 틀리면 IllegalArgumentException. */
        fun parse(key: String): StayQuery {
            val parts = key.split(":")
            require(parts.size == 3) { "조합 키 형식이 아님: $key" }
            val checkin = try {
                LocalDate.parse(parts[0])
            } catch (e: DateTimeParseException) {
                throw IllegalArgumentException("조합 키의 날짜가 틀림: $key", e)
            }
            val nights = requireNotNull(parts[1].toIntOrNull()) { "조합 키의 박수가 틀림: $key" }
            return StayQuery(checkin, nights, Occupancy.parse(parts[2]))
        }
    }
}
