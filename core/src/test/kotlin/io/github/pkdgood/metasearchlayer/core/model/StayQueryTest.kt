package io.github.pkdgood.metasearchlayer.core.model

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.junit.jupiter.api.Test
import java.time.LocalDate

class StayQueryTest {
    @Test
    fun `조합 키는 체크인, 박수, 인원 코드를 콜론으로 잇는다`() {
        val stay = StayQuery(LocalDate.of(2027, 1, 10), 2, Occupancy(2, 0))

        assertThat(stay.key).isEqualTo("2027-01-10:2:2-0")
    }

    @Test
    fun `체크아웃은 체크인에 박수를 더한 날이다`() {
        val stay = StayQuery(LocalDate.of(2027, 12, 30), 3, Occupancy(1, 0))

        assertThat(stay.checkout).isEqualTo(LocalDate.of(2028, 1, 2))
    }

    @ParameterizedTest
    @ValueSource(strings = ["2027-01-10:2:2-0", "2027-02-28:1:1-0", "2027-06-01:7:8-6", "2028-02-29:3:3-1"])
    fun `키를 파싱하면 같은 키로 돌아온다`(key: String) {
        val parsed = StayQuery.parse(key)

        assertThat(parsed.key).isEqualTo(key)
    }

    @Test
    fun `조합을 키로 바꿨다가 파싱하면 같은 조합이다`() {
        val stay = StayQuery(LocalDate.of(2027, 3, 5), 4, Occupancy(2, 1))

        assertThat(StayQuery.parse(stay.key)).isEqualTo(stay)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 8, -1])
    fun `박수가 1에서 7을 벗어나면 거부한다`(nights: Int) {
        assertThatThrownBy { StayQuery(LocalDate.of(2027, 1, 10), nights, Occupancy(2, 0)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 7])
    fun `박수 1과 7은 받는다`(nights: Int) {
        assertThat(StayQuery(LocalDate.of(2027, 1, 10), nights, Occupancy(2, 0)).nights).isEqualTo(nights)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "2027-01-10:2", "2027-01-10:2:2-0:x", "2027-13-01:2:2-0", "2027-01-10:two:2-0", "2027-01-10:9:2-0", "2027-01-10:2:2"])
    fun `형식이나 범위가 틀린 키는 IllegalArgumentException으로 거부한다`(key: String) {
        assertThatThrownBy { StayQuery.parse(key) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}

class OccupancyTest {
    @Test
    fun `인원 코드는 성인과 아동 수를 하이픈으로 잇는다`() {
        assertThat(Occupancy(2, 1).code).isEqualTo("2-1")
    }

    @ParameterizedTest
    @CsvSource("1,0", "8,6", "2,0")
    fun `코드를 파싱하면 같은 인원이다`(adults: Int, children: Int) {
        val occupancy = Occupancy(adults, children)

        assertThat(Occupancy.parse(occupancy.code)).isEqualTo(occupancy)
    }

    @ParameterizedTest
    @CsvSource("0,0", "9,0", "2,-1", "2,7")
    fun `성인 1에서 8, 아동 0에서 6을 벗어나면 거부한다`(adults: Int, children: Int) {
        assertThatThrownBy { Occupancy(adults, children) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "2", "2-0-1", "a-0", "2-b", "0-0"])
    fun `형식이나 범위가 틀린 코드는 IllegalArgumentException으로 거부한다`(code: String) {
        assertThatThrownBy { Occupancy.parse(code) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
