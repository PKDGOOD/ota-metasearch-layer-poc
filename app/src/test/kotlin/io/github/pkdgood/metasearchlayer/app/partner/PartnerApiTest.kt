package io.github.pkdgood.metasearchlayer.app.partner

import io.github.pkdgood.metasearchlayer.app.catalog.FakePriceStore
import io.github.pkdgood.metasearchlayer.app.catalog.ListFixture
import io.github.pkdgood.metasearchlayer.app.catalog.S1
import io.github.pkdgood.metasearchlayer.app.catalog.S2
import io.github.pkdgood.metasearchlayer.app.catalog.available
import io.github.pkdgood.metasearchlayer.app.catalog.option
import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.catalog.soldOut
import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.databind.json.JsonMapper

class PartnerApiTest {
    private val properties = (0 until 25).map { property(it, listOf(S1, S2)) }
    private val store = FakePriceStore()
    private val fixture = PartnerFixture(properties, store)
    private val ids = (0 until 20).map { pid(it).value }

    private fun missed() = fixture.meters.counter("metasearchlayer.partner.deadline.missed").count()
    private fun items(priced: Boolean) = fixture.meters.counter("metasearchlayer.partner.items", "priced", priced.toString()).count()

    @Test
    fun `N1 20개 중 12개만 저장값이 있으면 20개 모두 요청 순서대로 싣고 8개는 가격이 null이다`() {
        (0 until 12).forEach { store.put(pid(it), available(S1, option(pid(it), 100_000L + it))) }

        val result = fixture.post(PartnerFixture.body(ids)).andExpect(status().isOk).andReturn()

        val items = JsonMapper().readTree(result.response.contentAsString)["items"].iterator().asSequence().toList()
        assertThat(items.map { it["propertyId"].asString() }).isEqualTo(ids)
        assertThat(items.count { it["price"].isNull }).isEqualTo(8)
        assertThat(items[3]["price"]["totalMinor"].asLong()).isEqualTo(100_003L)
        assertThat(items[3]["price"]["supplierId"].asString()).isEqualTo("S1")
        assertThat(items[3]["price"]["currency"].asString()).isEqualTo("KRW")
        assertThat(items[3]["price"]["confirmedAtMs"].asLong()).isEqualTo(1_795_889_123_456)
        assertThat(items(true)).isEqualTo(12.0)
        assertThat(items(false)).isEqualTo(8.0)
    }

    @Test
    fun `N2 품절만 있는 숙소는 가격이 null이다`() {
        store.put(pid(0), soldOut(S1), soldOut(S2))

        fixture.post(PartnerFixture.body(listOf(pid(0).value)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items[0].propertyId").value(pid(0).value))
            .andExpect(jsonPath("$.items[0].price").value(null as String?))
    }

    @Test
    fun `N3 모르는 숙소 ID는 가격이 null이고 200이다`() {
        store.put(pid(1), available(S1, option(pid(1), 90_000)))

        fixture.post(PartnerFixture.body(listOf("p999999", pid(1).value)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].propertyId").value("p999999"))
            .andExpect(jsonPath("$.items[0].price").value(null as String?))
            .andExpect(jsonPath("$.items[1].price.totalMinor").value(90_000))
    }

    @Test
    fun `N4 숙소가 0개, 21개이거나 ID가 중복이면 400 BAD_REQUEST다`() {
        val tooMany = (0 until 21).map { pid(it).value }
        val bodies = listOf(
            PartnerFixture.body(emptyList()),
            PartnerFixture.body(tooMany),
            PartnerFixture.body(listOf(pid(1).value, pid(1).value)),
        )
        for (body in bodies) {
            fixture.post(body).andExpect(status().isBadRequest).andExpect(jsonPath("$.error").value("BAD_REQUEST"))
        }
    }

    @Test
    fun `N4 본문이 틀리거나 조합 값이 범위를 벗어나면 400 BAD_REQUEST다`() {
        val one = pid(1).value
        val bodies = listOf(
            "{",
            """{"checkin":"2026-12-10","nights":2,"adults":2}""",
            """{"propertyIds":["$one"],"nights":2,"adults":2}""",
            """{"propertyIds":["$one"],"checkin":"20261210","nights":2,"adults":2}""",
            """{"propertyIds":["$one"],"checkin":"2026-11-30","nights":2,"adults":2}""",
            """{"propertyIds":["$one"],"checkin":"2026-12-10","nights":0,"adults":2}""",
            """{"propertyIds":["$one"],"checkin":"2026-12-10","nights":2,"adults":0}""",
            """{"propertyIds":["$one"],"checkin":"2026-12-10","nights":"x","adults":2}""",
        )
        for (body in bodies) {
            fixture.post(body).andExpect(status().isBadRequest).andExpect(jsonPath("$.error").value("BAD_REQUEST"))
        }
    }

    @Test
    fun `N5 저장소가 시한보다 늦게 답하면 시한 더하기 50ms 안에 모두 null로 답하고 시한 초과를 센다`() {
        val slow = PartnerFixture(properties, store, deadlineMs = 100)
        store.put(pid(0), available(S1, option(pid(0), 90_000)))
        slow.probe.delayMs = 600

        val started = System.nanoTime()
        slow.post(PartnerFixture.body(listOf(pid(0).value, pid(1).value)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.items[0].price").value(null as String?))
            .andExpect(jsonPath("$.items[1].price").value(null as String?))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(elapsedMs).isLessThan(150)
        assertThat(slow.meters.counter("metasearchlayer.partner.deadline.missed").count()).isEqualTo(1.0)
        assertThat(missed()).isEqualTo(0.0)
    }

    @Test
    fun `N6 저장소가 예외로 실패하면 503 STORE_UNAVAILABLE이다`() {
        fixture.probe.failure = IllegalStateException("redis down")

        fixture.post(PartnerFixture.body(ids))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.error").value("STORE_UNAVAILABLE"))
        assertThat(missed()).isEqualTo(0.0)
    }

    @Test
    fun `N7 요청을 처리하는 동안 저장소 읽기에 탐색 표시 partner가 달리고 끝나면 떨어진다`() {
        fixture.post(PartnerFixture.body(ids)).andExpect(status().isOk)

        assertThat(fixture.probe.markersAtRead).containsExactly("partner")
        assertThat(BrowseMarker.current()).isNull()
    }

    @Test
    fun `N7 수요 신호는 채널 PARTNER, 지역 null, 요청한 숙소로 남긴다`() {
        fixture.post(PartnerFixture.body(ids), "X-Client-Id" to "c1").andExpect(status().isOk)

        val call = fixture.demand.calls.single()
        assertThat(call.clientId).isEqualTo("c1")
        assertThat(call.channel).isEqualTo(DemandChannel.PARTNER)
        assertThat(call.regionId).isNull()
        assertThat(call.stay.key).isEqualTo("2026-12-10:2:2-0")
        assertThat(call.propertyIds.map { it.value }).isEqualTo(ids)
    }

    @Test
    fun `N7 잘못된 요청은 수요 신호를 남기지 않는다`() {
        fixture.post(PartnerFixture.body(emptyList())).andExpect(status().isBadRequest)

        assertThat(fixture.demand.calls).isEmpty()
    }

    @Test
    fun `N8 같은 저장값이면 리스트와 서버 간 조회의 공급사와 금액이 같다`() {
        val list = ListFixture(listOf(property(0, listOf(S1, S2)), property(1, listOf(S1, S2))))
        list.store.put(pid(0), available(S1, option(pid(0), 120_000)), available(S2, option(pid(0), 110_000)))
        list.store.put(pid(1), available(S1, option(pid(1), 130_000)), available(S2, option(pid(1), 130_000)))
        val partner = PartnerFixture(listOf(property(0, listOf(S1, S2)), property(1, listOf(S1, S2))), list.store)
        val mapper = JsonMapper()

        val listed = mapper.readTree(list.list().andReturn().response.contentAsString)["items"]
        val partnered = mapper.readTree(
            partner.post(PartnerFixture.body(listOf(pid(0).value, pid(1).value))).andReturn().response.contentAsString,
        )["items"]

        assertThat(listed).hasSize(2)
        for (i in 0..1) {
            assertThat(partnered[i]["propertyId"].asString()).isEqualTo(listed[i]["propertyId"].asString())
            assertThat(partnered[i]["price"]["supplierId"].asString()).isEqualTo(listed[i]["price"]["supplierId"].asString())
            assertThat(partnered[i]["price"]["totalMinor"].asLong()).isEqualTo(listed[i]["price"]["totalMinor"].asLong())
        }
        assertThat(partnered[0]["price"]["supplierId"].asString()).isEqualTo("S2")
        assertThat(partnered[1]["price"]["supplierId"].asString()).isEqualTo("S1")
    }

    @Test
    fun `N9 숙소 20개를 저장소 왕복 한 번으로 읽는다`() {
        fixture.post(PartnerFixture.body(ids)).andExpect(status().isOk)

        assertThat(fixture.probe.readSizes).containsExactly(20)
    }

    @Test
    fun `응답 시간 지표의 버킷 경계는 시한을 초로 바꾼 값이다`() {
        val f = PartnerFixture(properties, store, deadlineMs = 250)
        f.post(PartnerFixture.body(ids)).andExpect(status().isOk)

        val timer = f.meters.find("metasearchlayer.partner").timer()!!
        val boundaries = timer.takeSnapshot().histogramCounts().map { it.bucket(java.util.concurrent.TimeUnit.SECONDS) }
        assertThat(timer.count()).isEqualTo(1)
        assertThat(boundaries).contains(0.25)
    }
}
