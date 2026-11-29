package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/** 리스트와 지역 목록 요청을 처리하는 스레드에 탐색 표시를 달고, 끝나면 뗀다(04 문서 5절, 06 문서 1절, 3.1절). */
@Component
class BrowseMarkerFilter : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.requestURI.removePrefix(request.contextPath.orEmpty()) !in BROWSE_PATHS

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val path = request.requestURI.removePrefix(request.contextPath.orEmpty())
        BrowseMarker.during(if (path == REGIONS_PATH) "regions" else "list") { chain.doFilter(request, response) }
    }

    companion object {
        const val LIST_PATH = "/api/properties"
        const val REGIONS_PATH = "/api/regions"
        private val BROWSE_PATHS = setOf(LIST_PATH, REGIONS_PATH)
    }
}
