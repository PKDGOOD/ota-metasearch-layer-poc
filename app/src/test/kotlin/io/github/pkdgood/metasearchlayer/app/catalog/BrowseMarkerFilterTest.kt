package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class BrowseMarkerFilterTest {
    private fun markerSeen(contextPath: String, uri: String): String? {
        var seen: String? = null
        val request = MockHttpServletRequest("GET", uri).apply { this.contextPath = contextPath }
        val chain = FilterChain { _, _ -> seen = BrowseMarker.current() }
        BrowseMarkerFilter().doFilter(request, MockHttpServletResponse(), chain)
        return seen
    }

    @Test
    fun `context path가 있어도 리스트 요청에는 탐색 표시를 단다`() {
        assertThat(markerSeen("/app", "/app/api/properties")).isEqualTo("list")
        assertThat(BrowseMarker.current()).isNull()
    }

    @Test
    fun `context path가 없는 리스트 요청에도 탐색 표시를 단다`() {
        assertThat(markerSeen("", "/api/properties")).isEqualTo("list")
    }

    @Test
    fun `지역 목록 요청에도 탐색 표시를 단다`() {
        assertThat(markerSeen("/app", "/app/api/regions")).isEqualTo("regions")
        assertThat(markerSeen("", "/api/regions")).isEqualTo("regions")
    }

    @Test
    fun `리스트가 아닌 요청에는 표시를 달지 않는다`() {
        assertThat(markerSeen("/app", "/app/actuator/health")).isNull()
    }
}
