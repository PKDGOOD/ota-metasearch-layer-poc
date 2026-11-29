package io.github.pkdgood.metasearchlayer.app.partner

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

/** 서버 간 조회 요청을 처리하는 스레드에 탐색 표시 `partner`를 단다(06 문서 5절). */
class PartnerBrowseMarkerFilter : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.requestURI.removePrefix(request.contextPath.orEmpty()) != PARTNER_PATH

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        BrowseMarker.during(MARKER) { chain.doFilter(request, response) }
    }

    companion object {
        const val PARTNER_PATH = "/api/partner/availability"
        const val MARKER = "partner"
    }
}
