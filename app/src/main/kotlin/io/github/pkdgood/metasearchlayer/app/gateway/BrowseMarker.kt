package io.github.pkdgood.metasearchlayer.app.gateway

/**
 * 탐색 요청을 처리하는 스레드에 다는 표시(04 문서 5절).
 * 게이트웨이는 호출될 때 표시가 있으면 metasearchlayer_gateway_calls_on_browse_total을 올린다. 호출을 막지는 않는다.
 */
object BrowseMarker {
    private val endpoint = ThreadLocal<String?>()

    /** [block]이 도는 동안 이 스레드에 표시를 단다. 끝나면 이전 표시로 되돌린다. */
    fun <T> during(endpoint: String, block: () -> T): T {
        val previous = this.endpoint.get()
        this.endpoint.set(endpoint)
        try {
            return block()
        } finally {
            if (previous == null) this.endpoint.remove() else this.endpoint.set(previous)
        }
    }

    /** 표시가 있으면 endpoint 이름 */
    fun current(): String? = endpoint.get()
}
