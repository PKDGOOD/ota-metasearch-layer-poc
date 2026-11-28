package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/** 리스트 요청을 처리하는 스레드에 탐색 표시를 달고, 끝나면 뗀다(04 문서 5절, 06 문서 1절). */
@Component
class BrowseMarkerFilter : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.requestURI.removePrefix(request.contextPath.orEmpty()) != LIST_PATH

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        BrowseMarker.during("list") { chain.doFilter(request, response) }
    }

    companion object {
        const val LIST_PATH = "/api/properties"
    }
}
