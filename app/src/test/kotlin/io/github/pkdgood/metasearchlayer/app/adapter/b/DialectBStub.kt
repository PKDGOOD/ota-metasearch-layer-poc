package io.github.pkdgood.metasearchlayer.app.adapter.b

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.pkdgood.metasearchlayer.app.adapter.Situation
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * 03 문서 8절의 형식대로 답하는 방언 B HTTP 스텁. mock-supplier를 띄우지 않는다.
 * 키가 틀리면 200 `INVALID_API_KEY`로 답한다. 요청한 숙소(`hotel`)를 그대로 응답에 싣는다.
 */
class DialectBStub(private val sid: String, private val key: String) : AutoCloseable {
    class Received(val path: String, val query: Map<String, String>, val apiKey: String?)

    /** 있으면 200 응답 본문을 이것으로 바꾼다. 깨진 값을 직접 만들 때 쓴다. */
    @Volatile
    var rawOk: String? = null

    @Volatile
    var situation: Situation = Situation.TWO_PROPERTIES_AVAILABLE

    /** 요청을 받은 직후, 응답하기 전에 부른다. 요청과 응답 사이에 시계를 돌리는 데 쓴다. */
    @Volatile
    var onRequest: () -> Unit = {}
    val requests = mutableListOf<Received>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val executor = Executors.newCachedThreadPool()

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = executor
        server.createContext("/b/$sid/availability") { handle(it) }
        server.start()
    }

    private fun handle(exchange: HttpExchange) {
        exchange.use {
            val query = parseQuery(it.requestURI.rawQuery)
            val apiKey = it.requestHeaders.getFirst("X-Api-Key")
            synchronized(requests) { requests += Received(it.requestURI.path, query, apiKey) }
            onRequest()

            val (status, payload, contentType) = when {
                apiKey != key || situation == Situation.AUTH_REJECTED -> Triple(200, error("INVALID_API_KEY"), JSON)
                situation == Situation.OVER_LIMIT || situation == Situation.BLOCKED -> Triple(200, error("RATE_LIMIT_EXCEEDED"), JSON)
                situation == Situation.SERVER_ERROR -> Triple(503, "Service Unavailable", TEXT)
                else -> {
                    if (situation == Situation.SLOW) Thread.sleep(1_000)
                    Triple(200, rawOk ?: okResponse(query.getValue("hotel")), JSON)
                }
            }
            val bytes = payload.toByteArray(Charsets.UTF_8)
            it.responseHeaders.add("Content-Type", contentType)
            runCatching {
                it.sendResponseHeaders(status, bytes.size.toLong())
                it.responseBody.write(bytes)
            }
        }
    }

    private fun okResponse(hotel: String): String {
        val hotels = when (situation) {
            Situation.ONE_AVAILABLE_ONE_SOLD_OUT -> emptyList()
            Situation.MALFORMED_ITEM -> listOf(hotelOffer(hotel, amount = "12a00.00"))
            Situation.UNKNOWN_SUPPLIER_ID -> listOf(hotelOffer(hotel), hotelOffer(UNKNOWN_HOTEL))
            // 대상 객실(rm01, rt01)이 아닌 다른 객실만 싣는다
            Situation.PRICE_CHECK_SOLD_OUT -> listOf(hotelOffer(hotel, room = "rm05"))
            else -> listOf(hotelOffer(hotel))
        }
        return """{"status":"ok","data":{"hotels":[${hotels.joinToString(",")}]}}"""
    }

    private fun error(code: String) = """{"status":"error","error":{"code":"$code","message":"stub"}}"""

    private fun parseQuery(raw: String?): Map<String, String> = raw.orEmpty().split("&").filter { it.isNotEmpty() }.associate {
        val (k, v) = it.split("=", limit = 2)
        k to URLDecoder.decode(v, Charsets.UTF_8)
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    companion object {
        const val UNKNOWN_HOTEL = "s2-h-99999"
        private const val JSON = "application/json; charset=utf-8"
        private const val TEXT = "text/plain; charset=utf-8"

        fun hotelOffer(code: String, room: String = "rm01", rate: String = "rt01", amount: String = "167273.00", tax: String = "16727.00") =
            """{"code":"$code","rooms":[{"roomCode":"$room","rates":[{"rateCode":"$rate","amount":"$amount","tax":"$tax","currency":"KRW"}]}]}"""
    }
}
