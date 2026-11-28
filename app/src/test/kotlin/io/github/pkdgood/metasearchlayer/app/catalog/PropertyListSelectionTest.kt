package io.github.pkdgood.metasearchlayer.app.catalog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

class PropertyListSelectionTest {
    @Test
    fun `A2 순위 앞쪽 100개가 값이 없으면 101번째부터 20개를 싣고 저장소만 읽는다`() {
        val fixture = ListFixture((0 until 150).map { property(it) })
        (100 until 150).forEach { fixture.store.put(pid(it), available(S1, option(pid(it), 100_000L + it))) }

        fixture.list()
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(20))
            .andExpect(jsonPath("$.items[0].propertyId").value("p000100"))
            .andExpect(jsonPath("$.items[19].propertyId").value("p000119"))
        assertThat(fixture.meters.find("metasearchlayer.list.scanned").summary()!!.max()).isEqualTo(120.0)
    }

    @Test
    fun `A3 한 숙소를 두 공급사가 팔면 싼 쪽의 공급사와 금액을 싣는다`() {
        val fixture = ListFixture(listOf(property(0, listOf(S1, S2))))
        fixture.store.put(pid(0), available(S1, option(pid(0), 184_000)), available(S2, option(pid(0), 170_000)))

        fixture.list()
            .andExpect(jsonPath("$.items[0].price.supplierId").value("S2"))
            .andExpect(jsonPath("$.items[0].price.totalMinor").value(170_000))
            .andExpect(jsonPath("$.items[0].price.currency").value("KRW"))
            .andExpect(jsonPath("$.items[0].price.confirmedAtMs").value(CONFIRMED_AT.toEpochMilli()))
    }

    @Test
    fun `두 공급사의 금액이 같으면 supplierId가 사전순으로 앞선 쪽을 싣는다`() {
        val fixture = ListFixture(listOf(property(0, listOf(S2, S1))))
        fixture.store.put(pid(0), available(S2, option(pid(0), 170_000)), available(S1, option(pid(0), 170_000)))

        fixture.list().andExpect(jsonPath("$.items[0].price.supplierId").value("S1"))
    }

    @Test
    fun `A4 유일한 공급사가 품절이면 그 숙소는 싣지 않고, 품절인 쪽 대신 팔 수 있는 쪽을 싣는다`() {
        val fixture = ListFixture(listOf(property(0), property(1, listOf(S1, S2))))
        fixture.store.put(pid(0), soldOut(S1))
        fixture.store.put(pid(1), soldOut(S1), available(S2, option(pid(1), 90_000)))

        fixture.list()
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].propertyId").value("p000001"))
            .andExpect(jsonPath("$.items[0].price.supplierId").value("S2"))
    }

    @Test
    fun `A6 저장소가 비어 있으면 200과 빈 items, null 커서다`() {
        val fixture = ListFixture((0 until 5).map { property(it) })

        fixture.list()
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items").isEmpty)
            .andExpect(jsonPath("$.nextCursor").value(null as String?))
    }

    @Test
    fun `X-Debug-Option 헤더가 없으면 옵션 ID 필드가 응답에 없다`() {
        val fixture = ListFixture(listOf(property(0)))
        fixture.store.put(pid(0), available(S1, option(pid(0), 100_000)))

        fixture.list()
            .andExpect(jsonPath("$.items[0].price.roomTypeId").doesNotExist())
            .andExpect(jsonPath("$.items[0].price.optionId").doesNotExist())
            .andExpect(jsonPath("$.items[0].price.rateType").doesNotExist())
    }

    @Test
    fun `X-Debug-Option 헤더가 true면 roomTypeId, optionId, rateType을 더한다`() {
        val fixture = ListFixture(listOf(property(0)))
        fixture.store.put(pid(0), available(S1, option(pid(0), 100_000, rateType = "B")))

        fixture.list(ListFixture.VALID_QUERY, "X-Debug-Option" to "true")
            .andExpect(jsonPath("$.items[0].price.roomTypeId").value("p000000-r01"))
            .andExpect(jsonPath("$.items[0].price.optionId").value("p000000-r01-o01"))
            .andExpect(jsonPath("$.items[0].price.rateType").value("B"))
    }

    @Test
    fun `저장소에 닿지 않으면 503 STORE_UNAVAILABLE이다`() {
        val fixture = ListFixture(listOf(property(0)))
        fixture.store.failure = IllegalStateException("redis down")

        fixture.list()
            .andExpect(status().`is`(HttpStatus.SERVICE_UNAVAILABLE.value()))
            .andExpect(jsonPath("$.error").value("STORE_UNAVAILABLE"))
    }

    @Test
    fun `숙소 읽기는 60개씩 끊어서 한다`() {
        val fixture = ListFixture((0 until 130).map { property(it) })

        fixture.list()

        assertThat(fixture.store.readSizes).containsExactly(60, 60, 10)
    }

    @Test
    fun `리스트 요청 하나가 살펴본 숙소 수를 지표로 남긴다`() {
        val fixture = ListFixture((0 until 5).map { property(it) })

        fixture.list()

        val summary = fixture.meters.find("metasearchlayer.list.scanned").summary()!!
        assertThat(summary.count()).isEqualTo(1)
        assertThat(summary.totalAmount()).isEqualTo(5.0)
    }
}
