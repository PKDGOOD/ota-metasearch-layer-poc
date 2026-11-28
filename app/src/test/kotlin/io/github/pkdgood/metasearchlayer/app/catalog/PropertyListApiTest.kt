package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class PropertyListApiTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-01T03:00:00Z"), ZoneOffset.UTC)
    private val seenStays = RecordingSeenStays()
    private val meters = SimpleMeterRegistry()

    private val mvc: MockMvc = MockMvcBuilders
        .standaloneSetup(
            PropertyListController(FakeCatalog(listOf(property(0))), ListService(), seenStays, clock, meters),
        )
        .addFilters<org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder>(BrowseMarkerFilter())
        .build()

    private fun list(query: String) = mvc.perform(get("/api/properties?$query"))

    private val valid = "region=rg001&checkin=2026-12-10&nights=2&adults=2"

    @Test
    fun `올바른 요청은 200과 빈 목록, null 커서를 돌려준다`() {
        list(valid)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items").isEmpty)
            .andExpect(jsonPath("$.nextCursor").value(null as String?))
    }

    @Test
    fun `필수 파라미터가 없으면 400 BAD_REQUEST다`() {
        for (missing in listOf("region", "checkin", "nights", "adults")) {
            val query = valid.split("&").filterNot { it.startsWith("$missing=") }.joinToString("&")
            list(query).andExpect(status().isBadRequest).andExpect(jsonPath("$.error").value("BAD_REQUEST"))
        }
    }

    @Test
    fun `범위를 벗어난 파라미터는 400 BAD_REQUEST다`() {
        val bad = listOf(
            "nights=0", "nights=8", "nights=x", "adults=0", "adults=9", "children=7", "children=-1",
            "checkin=2026-11-30", "checkin=2027-06-01", "checkin=20261210",
        )
        for (override in bad) {
            val key = override.substringBefore("=")
            val query = valid.split("&").filterNot { it.startsWith("$key=") }.joinToString("&") + "&$override"
            list(query).andExpect(status().isBadRequest).andExpect(jsonPath("$.error").value("BAD_REQUEST"))
        }
    }

    @Test
    fun `오늘과 오늘 더하기 180일은 허용한다`() {
        list("region=rg001&checkin=2026-12-01&nights=1&adults=1").andExpect(status().isOk)
        list("region=rg001&checkin=2027-05-30&nights=1&adults=1").andExpect(status().isOk)
    }

    @Test
    fun `모르는 지역이면 404 UNKNOWN_REGION이다`() {
        list(valid.replace("rg001", "rg999"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error").value("UNKNOWN_REGION"))
    }

    @Test
    fun `조회마다 지역과 조합을 SeenStays에 기록한다`() {
        list("$valid&children=1").andExpect(status().isOk)

        assertThat(seenStays.touched).hasSize(1)
        assertThat(seenStays.touched[0].first).isEqualTo(REGION)
        assertThat(seenStays.touched[0].second.key).isEqualTo("2026-12-10:2:2-1")
    }

    @Test
    fun `요청을 처리하는 동안 탐색 표시가 달리고 끝나면 떨어진다`() {
        list(valid).andExpect(status().isOk)

        assertThat(seenStays.markerAtTouch).containsExactly("list")
        assertThat(BrowseMarker.current()).isNull()
    }

    @Test
    fun `리스트 응답 시간 지표가 올라간다`() {
        list(valid).andExpect(status().isOk)

        assertThat(meters.find("metasearchlayer.list").timer()!!.count()).isEqualTo(1)
    }
}
