package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.catalog.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.catalog.ListService
import io.github.pkdgood.metasearchlayer.app.catalog.REGION
import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.core.model.StockState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

class DetailApiTest {
    private val fixture = DetailApiFixture()
    private val p = pid(1)
    private val earlier: Instant = NOW.minusSeconds(60)

    @Test
    fun `H1 - 두 공급사가 값을 가지면 supplierId 순으로 객실별 옵션과 함께 응답한다`() {
        fixture.store.put(
            p,
            stay(SUPPLIER_S2, "A" to rate(opt(p, 1, 1, "A", 200_000), requestedAt = earlier)),
            stay(SUPPLIER_S1, "A" to rate(opt(p, 2, 3, "A", 184_000), opt(p, 2, 4, "A", 170_000))),
        )

        fixture.detail()
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.propertyId").value("p000001"))
            .andExpect(jsonPath("$.name").value("숙소 1"))
            .andExpect(jsonPath("$.starRating").value(4))
            .andExpect(jsonPath("$.suppliers.length()").value(2))
            .andExpect(jsonPath("$.suppliers[0].supplierId").value("S1"))
            .andExpect(jsonPath("$.suppliers[0].available").value(true))
            .andExpect(jsonPath("$.suppliers[0].confirmedAtMs").value(NOW.toEpochMilli()))
            .andExpect(jsonPath("$.suppliers[0].refetch").value("NOT_NEEDED"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].roomTypeId").value("p000001-r02"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].optionId").value("p000001-r02-o04"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].rateType").value("A"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].totalMinor").value(170_000))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].currency").value("KRW"))
            .andExpect(jsonPath("$.suppliers[1].supplierId").value("S2"))
            .andExpect(jsonPath("$.suppliers[1].confirmedAtMs").value(earlier.toEpochMilli()))
    }

    @Test
    fun `H2 - 품절인 공급사는 available이 false이고 rooms가 비어 있다`() {
        fixture.store.put(
            p,
            stay(SUPPLIER_S1, "A" to rate(opt(p, 1, 1, "A", 100_000))),
            stay(SUPPLIER_S2, "A" to rate(state = StockState.SOLD_OUT)),
        )

        fixture.detail()
            .andExpect(jsonPath("$.suppliers[0].available").value(true))
            .andExpect(jsonPath("$.suppliers[1].supplierId").value("S2"))
            .andExpect(jsonPath("$.suppliers[1].available").value(false))
            .andExpect(jsonPath("$.suppliers[1].rooms").isEmpty)
    }

    @Test
    fun `H3 - 값이 없는 공급사는 응답에 없고 값이 하나도 없으면 빈 suppliers다`() {
        fixture.store.put(p, stay(SUPPLIER_S2, "A" to rate(opt(p, 1, 1, "A", 100_000))))
        fixture.detail()
            .andExpect(jsonPath("$.suppliers.length()").value(1))
            .andExpect(jsonPath("$.suppliers[0].supplierId").value("S2"))

        val empty = DetailApiFixture()
        empty.detail().andExpect(status().isOk).andExpect(jsonPath("$.suppliers").isEmpty)
    }

    @Test
    fun `H4 - 요금 유형 A와 B에 같은 객실이 있으면 한 roomTypeId 아래 두 rateType의 옵션이 온다`() {
        fixture.store.put(
            p,
            stay(
                SUPPLIER_S1,
                "A" to rate(opt(p, 1, 1, "A", 150_000), requestedAt = earlier),
                "B" to rate(opt(p, 1, 2, "B", 130_000)),
            ),
        )

        fixture.detail()
            .andExpect(jsonPath("$.suppliers[0].rooms.length()").value(1))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options.length()").value(2))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].rateType").value("B"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].confirmedAtMs").value(NOW.toEpochMilli()))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[1].rateType").value("A"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[1].confirmedAtMs").value(earlier.toEpochMilli()))
            .andExpect(jsonPath("$.suppliers[0].confirmedAtMs").value(earlier.toEpochMilli()))
    }

    @Test
    fun `H4 - 일부 요금 유형만 저장돼 있으면 있는 것만 싣는다`() {
        fixture.store.put(p, stay(SUPPLIER_S1, "B" to rate(opt(p, 1, 2, "B", 130_000))))

        fixture.detail()
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options.length()").value(1))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].rateType").value("B"))
    }

    @Test
    fun `H5 - 객실은 roomTypeId 순, 옵션은 금액 순, 같으면 optionId 순이다`() {
        fixture.store.put(
            p,
            stay(
                SUPPLIER_S1,
                "A" to rate(
                    opt(p, 3, 1, "A", 90_000),
                    opt(p, 1, 2, "A", 120_000),
                    opt(p, 1, 3, "A", 100_000),
                    opt(p, 1, 1, "A", 120_000),
                ),
            ),
        )

        fixture.detail()
            .andExpect(jsonPath("$.suppliers[0].rooms[0].roomTypeId").value("p000001-r01"))
            .andExpect(jsonPath("$.suppliers[0].rooms[1].roomTypeId").value("p000001-r03"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].optionId").value("p000001-r01-o03"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[1].optionId").value("p000001-r01-o01"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[2].optionId").value("p000001-r01-o02"))
    }

    @Test
    fun `H6 - 같은 저장값으로 리스트의 가격과 상세의 같은 공급사 가장 싼 옵션이 같다`() {
        val properties = listOf(property(1, listOf(SUPPLIER_S1, SUPPLIER_S2)))
        val withStore = DetailApiFixture(properties)
        withStore.store.put(
            p,
            stay(SUPPLIER_S1, "A" to rate(opt(p, 1, 1, "A", 150_000)), "B" to rate(opt(p, 2, 1, "B", 140_000))),
            stay(SUPPLIER_S2, "A" to rate(opt(p, 1, 2, "A", 160_000))),
        )

        val listed = ListService(FakeCatalog(properties), withStore.store).list(REGION, DetailApiFixture.STAY, null).items.single()
        withStore.detail()
            .andExpect(jsonPath("$.suppliers[0].supplierId").value("S1"))
            .andExpect(jsonPath("$.suppliers[0].rooms[0].options[0].totalMinor").value(150_000))
            .andExpect(jsonPath("$.suppliers[0].rooms[1].options[0].totalMinor").value(listed.option.totalMinor))

        assertThat(listed.supplierId).isEqualTo(SUPPLIER_S1)
        assertThat(listed.option.totalMinor).isEqualTo(140_000)
    }

    @Test
    fun `H7 - 모르는 숙소는 404 UNKNOWN_PROPERTY다`() {
        fixture.detail("p999999")
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("UNKNOWN_PROPERTY"))
    }

    @Test
    fun `H7 - 틀린 파라미터는 400 BAD_REQUEST다`() {
        val valid = DetailApiFixture.VALID_QUERY
        val bad = listOf(
            "nights=0", "nights=8", "nights=x", "adults=0", "adults=9", "children=7", "children=-1",
            "checkin=2026-11-30", "checkin=2027-06-01", "checkin=20261210",
        )
        for (override in bad) {
            val key = override.substringBefore("=")
            val query = valid.split("&").filterNot { it.startsWith("$key=") }.joinToString("&") + "&$override"
            fixture.detail(query = query).andExpect(status().isBadRequest).andExpect(jsonPath("$.error").value("BAD_REQUEST"))
        }
        for (missing in listOf("checkin", "nights", "adults")) {
            val query = valid.split("&").filterNot { it.startsWith("$missing=") }.joinToString("&")
            fixture.detail(query = query).andExpect(status().isBadRequest)
        }
    }

    @Test
    fun `H7 - 저장소에 닿지 않으면 503 STORE_UNAVAILABLE이다`() {
        fixture.store.failure = IllegalStateException("redis down")

        fixture.detail()
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.error").value("STORE_UNAVAILABLE"))
    }

    @Test
    fun `H8 - 상세 요청에는 탐색 표시가 달리지 않는다`() {
        fixture.detail().andExpect(status().isOk)

        assertThat(fixture.demand.markers).containsExactly(null)
    }

    @Test
    fun `조회마다 채널 DETAIL로 수요 신호를 남긴다`() {
        fixture.detail(headers = arrayOf("X-Client-Id" to "c-1")).andExpect(status().isOk)

        val entry = fixture.demand.entries.single()
        assertThat(entry.clientId).isEqualTo("c-1")
        assertThat(entry.channel).isEqualTo(DemandChannel.DETAIL)
        assertThat(entry.ids).containsExactly(p)
        assertThat(entry.region).isNull()
    }

    @Test
    fun `헤더가 없는 요청의 클라이언트는 anonymous다`() {
        fixture.detail().andExpect(status().isOk)

        assertThat(fixture.demand.entries.single().clientId).isEqualTo("anonymous")
    }

    @Test
    fun `모르는 숙소는 수요 신호를 남기지 않는다`() {
        fixture.detail("p999999").andExpect(status().isNotFound)

        assertThat(fixture.demand.entries).isEmpty()
    }

    @Test
    fun `응답 시간 지표가 재조회 없음 라벨로 올라간다`() {
        fixture.store.put(
            p,
            stay(SUPPLIER_S1, "A" to rate(opt(p, 1, 1, "A", 100_000))),
            stay(SUPPLIER_S2, "A" to rate(opt(p, 1, 2, "A", 110_000))),
        )
        fixture.detail().andExpect(status().isOk)

        assertThat(fixture.meters.find("metasearchlayer.detail").tag("refetched", "false").timer()!!.count()).isEqualTo(1)
        assertThat(fixture.meters.find("metasearchlayer.detail").tag("refetched", "true").timer()!!.count()).isEqualTo(0)
    }

    @Test
    fun `응답 시간 지표의 버킷 경계는 0_3초와 상한 더하기 100밀리초다`() {
        val boundaries = fixture.meters.find("metasearchlayer.detail").tag("refetched", "true").timer()!!
            .takeSnapshot().histogramCounts().map { it.bucket(java.util.concurrent.TimeUnit.MILLISECONDS) }

        assertThat(boundaries).contains(300.0, 350.0)
    }
}
