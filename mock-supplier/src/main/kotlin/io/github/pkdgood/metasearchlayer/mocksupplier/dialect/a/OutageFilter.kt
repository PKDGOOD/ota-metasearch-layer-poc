package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

import io.github.pkdgood.metasearchlayer.mocksupplier.SupplierRuntimes
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.io.IOException

/**
 * 공급사의 chaos `outage`가 true면(방언 A의 `/a`, 방언 B의 `/b` 경로 모두) 요청을 처리하지 않고 연결을 끊는다. 한도에도 지표에도 잡히지 않는다.
 * 응답 머리를 내보낸 뒤 약속한 길이만큼 본문을 보내지 않고 중단해, 클라이언트가 응답 중간에 끊긴 것을 본다.
 */
@Component
class OutageFilter(private val runtimes: SupplierRuntimes) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = sidOf(request)?.let { runtimes[it]?.chaos?.outage } != true

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        response.setHeader("Connection", "close")
        response.setContentLength(CLAIMED_LENGTH)
        response.flushBuffer()
        throw IOException("공급사 중단")
    }

    private fun sidOf(request: HttpServletRequest): String? {
        val parts = request.requestURI.split("/")
        return if (parts.size >= 3 && (parts[1] == "a" || parts[1] == "b")) parts[2] else null
    }

    private companion object {
        const val CLAIMED_LENGTH = 1024
    }
}
