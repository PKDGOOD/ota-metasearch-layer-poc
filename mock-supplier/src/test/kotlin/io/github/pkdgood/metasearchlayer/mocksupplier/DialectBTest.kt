package io.github.pkdgood.metasearchlayer.mocksupplier

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.IOException
import java.math.BigDecimal

class DialectBTest : DialectBTestBase() {
    private fun truthTotal(hotel: String, room: String, rate: String): Long {
        val reply = get("/admin/truth/option?sid=S2&hotelId=$hotel&roomId=$room&rateId=$rate&rateType=A&checkIn=2027-01-10&nights=2&adults=2&children=0")
        return mapper.readTree(reply.body)["total"].asLong()
    }

    /** MB1 */
    @Test
    fun `팔 수 있는 숙소는 중첩 응답이고 amount와 tax의 합이 정답 API의 total과 같다`() {
        val hotel = hotelB()

        val reply = spaced { availability(hotel = hotel) }

        assertThat(reply.status).isEqualTo(200)
        assertThat(reply.json["status"].asString()).isEqualTo("ok")
        val hotels = reply.json["data"]["hotels"]
        assertThat(hotels).hasSize(1)
        assertThat(hotels[0]["code"].asString()).isEqualTo(hotel)
        val rooms = hotels[0]["rooms"]
        assertThat(rooms).isNotEmpty()
        for (room in rooms) {
            assertThat(room["roomCode"].asString()).matches("rm\\d+")
            assertThat(room["rates"]).isNotEmpty()
            for (rate in room["rates"]) {
                assertThat(rate["rateCode"].asString()).matches("rt\\d+")
                assertThat(rate["currency"].asString()).isEqualTo("KRW")
                val sum = BigDecimal(rate["amount"].asString()).add(BigDecimal(rate["tax"].asString()))
                assertThat(sum.longValueExact()).isEqualTo(truthTotal(hotel, room["roomCode"].asString(), rate["rateCode"].asString()))
            }
        }
    }

    /** MB2 */
    @Test
    fun `품절인 숙소와 모르는 숙소는 둘 다 빈 hotels다`() {
        // 정원은 최대 6이라 성인 7명이면 어느 옵션도 팔 수 없다
        val soldOut = spaced { availability(adults = 7) }
        val unknown = spaced { availability(hotel = "s2-h-123456789") }

        assertThat(soldOut.status).isEqualTo(200)
        assertThat(soldOut.json["status"].asString()).isEqualTo("ok")
        assertThat(soldOut.json["data"]["hotels"]).isEmpty()
        assertThat(unknown.status).isEqualTo(200)
        assertThat(unknown.json["data"]["hotels"]).isEmpty()
    }

    /** MB3 */
    @Test
    fun `amount와 tax는 소수 둘째 자리까지 쓴 문자열이고 tax는 총액에서 총액 나누기 1점1을 반올림한 값을 뺀 것이다`() {
        val rates = spaced { availability() }.json["data"]["hotels"][0]["rooms"].flatMap { it["rates"] }

        for (rate in rates) {
            assertThat(rate["amount"].isString).isTrue()
            assertThat(rate["tax"].isString).isTrue()
            assertThat(rate["amount"].asString()).matches("\\d+\\.00")
            assertThat(rate["tax"].asString()).matches("\\d+\\.00")
            val amount = BigDecimal(rate["amount"].asString()).toLong()
            val tax = BigDecimal(rate["tax"].asString()).toLong()
            assertThat(tax).isEqualTo(amount + tax - Math.round((amount + tax) / 1.1))
        }
    }

    /** MB4 */
    @Test
    fun `키가 틀리거나 없으면 200 INVALID_API_KEY다`() {
        val wrong = spaced { availability(key = "nope") }
        val missing = spaced { availability(key = null) }

        assertThat(wrong.status).isEqualTo(200)
        assertThat(wrong.json["status"].asString()).isEqualTo("error")
        assertThat(errorCode(wrong)).isEqualTo("INVALID_API_KEY")
        assertThat(missing.status).isEqualTo(200)
        assertThat(errorCode(missing)).isEqualTo("INVALID_API_KEY")
    }

    /** MB5 */
    @Test
    fun `hotel이 둘이거나 departure가 arrival 이하이거나 날짜 형식이 틀리면 200 INVALID_PARAMETER다`() {
        val replies = listOf(
            spaced { availability(extra = "&hotel=${hotelB(1)}") },
            spaced { availability(hotel = null) },
            spaced { availability(arrival = "2027-01-10", departure = "2027-01-10") },
            spaced { availability(arrival = "2027-01-10", departure = "2027-01-09") },
            spaced { availability(arrival = "10/01/2027") },
            spaced { availability(adults = null) },
        )

        for (reply in replies) {
            assertThat(reply.status).isEqualTo(200)
            assertThat(errorCode(reply)).isEqualTo("INVALID_PARAMETER")
        }
    }

    /** MB6 */
    @Test
    fun `한 구간에 permits보다 한 번 더 요청하면 마지막이 RATE_LIMIT_EXCEEDED이고 rate_limited로 센다`() {
        val limited = count("rate_limited")

        val replies = (1..4).map { availability() }

        assertThat(replies.take(3).map { it.json["status"].asString() }).containsOnly("ok")
        assertThat(replies[3].status).isEqualTo(200)
        assertThat(errorCode(replies[3])).isEqualTo("RATE_LIMIT_EXCEEDED")
        assertThat(count("rate_limited")).isEqualTo(limited + 1)
    }

    /** MB7 */
    @Test
    fun `차단 중의 요청은 모두 RATE_LIMIT_EXCEEDED이고 blocked로 세며 구간의 요청 수에 세지 않는다`() {
        repeat(4) { availability() }
        val blocked = count("blocked")
        val windowMax = runtimes["S2"]!!.limiter.windowMax

        val during = (1..3).map { clock.advance(1_000); availability(adults = 7, key = "nope") }

        assertThat(during.map { errorCode(it) }).containsOnly("RATE_LIMIT_EXCEEDED")
        assertThat(count("blocked")).isEqualTo(blocked + 3)
        assertThat(count("rate_limited")).isGreaterThanOrEqualTo(1.0)
        assertThat(runtimes["S2"]!!.limiter.windowMax).isEqualTo(windowMax)
    }

    /** MB8 */
    @Test
    fun `blockFor가 지나면 다시 정상 응답하고 차단 중의 요청이 차단을 늘리지 않는다`() {
        repeat(4) { availability() }
        clock.advance(2_000)
        assertThat(errorCode(availability())).isEqualTo("RATE_LIMIT_EXCEEDED")
        clock.advance(2_999) // 차단이 시작된 지 4999ms
        assertThat(errorCode(availability())).isEqualTo("RATE_LIMIT_EXCEEDED")

        clock.advance(1) // 5000ms

        assertThat(availability().json["status"].asString()).isEqualTo("ok")
    }

    /** MB9 */
    @Test
    fun `limitPermits를 chaos로 낮추면 다음 요청부터 낮춘 값으로 차단한다`() {
        assertThat(spaced { availability() }.json["status"].asString()).isEqualTo("ok")
        chaos("""{"limitPermits":1}""")

        val first = availability()
        val second = availability()
        val third = availability()

        assertThat(first.json["status"].asString()).isEqualTo("ok")
        assertThat(errorCode(second)).isEqualTo("RATE_LIMIT_EXCEEDED")
        assertThat(errorCode(third)).isEqualTo("RATE_LIMIT_EXCEEDED")
        clock.advance(5_000)
        assertThat(availability().json["status"].asString()).isEqualTo("ok")
    }

    /** MB10 */
    @Test
    fun `errorRate가 1이면 503이고 본문은 JSON이 아닌 텍스트다`() {
        chaos("""{"errorRate":1.0}""")

        val reply = availability()

        assertThat(reply.status).isEqualTo(503)
        assertThat(reply.body).isEqualTo("Service Unavailable")
        assertThat(reply.contentType).startsWith("text/plain")
        assertThatThrownBy { reply.json }.isInstanceOf(RuntimeException::class.java)
        assertThat(count("unavailable")).isGreaterThanOrEqualTo(1.0)
    }

    /** MB11 */
    @Test
    fun `outage가 true면 연결이 끊기고 풀면 다시 응답한다`() {
        chaos("""{"outage":true}""")

        assertThatThrownBy { availability() }.isInstanceOf(IOException::class.java)

        chaos("""{"outage":false}""")
        assertThat(spaced { availability() }.json["status"].asString()).isEqualTo("ok")
    }

    /** MB13 */
    @Test
    fun `인증 실패와 파라미터 오류도 제한기에서 차감한다`() {
        val replies = listOf(
            availability(key = "nope"),
            availability(hotel = null),
            availability(key = "nope"),
            availability(),
        )

        assertThat(replies.map { errorCode(it) }).containsExactly("INVALID_API_KEY", "INVALID_PARAMETER", "INVALID_API_KEY", "RATE_LIMIT_EXCEEDED")
        assertThat(count("unauthorized")).isGreaterThanOrEqualTo(2.0)
        assertThat(count("bad_request")).isGreaterThanOrEqualTo(1.0)
    }

    /** MB14 */
    @Test
    fun `방언 B는 가격 확인 기록이 없어 admin price-checks가 빈 목록이다`() {
        spaced { availability() }

        val reply = get("/admin/price-checks?sid=S2&from=0&to=${Long.MAX_VALUE}")

        assertThat(reply.status).isEqualTo(200)
        assertThat(mapper.readTree(reply.body)["items"]).isEmpty()
    }

    /** MB15 */
    @Test
    fun `admin reset은 차단을 푼다`() {
        repeat(4) { availability() }
        assertThat(errorCode(availability())).isEqualTo("RATE_LIMIT_EXCEEDED")

        postAdmin("/admin/reset")

        assertThat(availability().json["status"].asString()).isEqualTo("ok")
    }

    @Test
    fun `모르는 공급사와 방언 A의 공급사는 b 경로에서 404 NOT_FOUND다`() {
        val unknown = availability(sid = "S9")
        val dialectA = availability(sid = "S1")

        assertThat(unknown.status).isEqualTo(404)
        assertThat(errorCode(unknown)).isEqualTo("NOT_FOUND")
        assertThat(dialectA.status).isEqualTo(404)
    }

    @Test
    fun `공급사 경로가 없는 a와 b 요청은 500이 아니라 일반 404다`() {
        for (path in listOf("/a", "/b", "/a/", "/b/")) {
            assertThat(get(path).status).isEqualTo(404)
        }
    }

    @Test
    fun `방언 B의 공급사는 a 경로에서 404다`() {
        val reply = postA("/a/S2/rates", """{"hotelIds":["${hotelB()}"],"checkIn":"2027-01-10","nights":2,"adults":2,"children":0,"rateType":"A"}""")

        assertThat(reply.status).isEqualTo(404)
    }

    @Test
    fun `ok 응답은 ok로 센다`() {
        val ok = count("ok")

        spaced { availability() }

        assertThat(count("ok")).isEqualTo(ok + 1)
    }
}
