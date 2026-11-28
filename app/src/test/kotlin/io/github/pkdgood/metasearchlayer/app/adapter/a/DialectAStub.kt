package io.github.pkdgood.metasearchlayer.app.adapter.a

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.pkdgood.metasearchlayer.app.adapter.Situation
import tools.jackson.databind.json.JsonMapper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 03 문서 4절의 형식대로 답하는 방언 A HTTP 스텁. mock-supplier를 띄우지 않는다.
 * 서명(HMAC-SHA256)을 실제로 검증하고, 틀리면 401로 답한다.
 */
class DialectAStub(private val sid: String, private val secret: String) : AutoCloseable {
    class Received(val path: String, val timestamp: String?, val signature: String?, val body: String)

    /** 있으면 200 응답 본문을 이것으로 바꾼다. 깨진 값을 직접 만들 때 쓴다. */
    @Volatile
    var rawOk: String? = null

    @Volatile
    var situation: Situation = Situation.TWO_PROPERTIES_AVAILABLE
    val requests = mutableListOf<Received>()
    private val mapper = JsonMapper.builder().build()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val executor = Executors.newCachedThreadPool()

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = executor
        server.createContext("/a/$sid/rates") { handle(it, ::ratesResponse) }
        server.createContext("/a/$sid/price-check") { handle(it, ::priceCheckResponse) }
        server.start()
    }

    private fun handle(exchange: HttpExchange, respond: (String) -> Pair<Int, String>) {
        exchange.use {
            val body = it.requestBody.readAllBytes().toString(Charsets.UTF_8)
            val timestamp = it.requestHeaders.getFirst("X-Timestamp")
            val signature = it.requestHeaders.getFirst("X-Signature")
            synchronized(requests) { requests += Received(it.requestURI.path, timestamp, signature, body) }

            val signed = timestamp != null && signature == sign(timestamp, it.requestMethod, it.requestURI.path)
            val (status, payload) = when {
                !signed || situation == Situation.AUTH_REJECTED -> 401 to """{"error":"UNAUTHORIZED"}"""
                situation == Situation.OVER_LIMIT -> 429 to """{"error":"RATE_LIMITED"}"""
                situation == Situation.SERVER_ERROR -> 503 to """{"error":"UNAVAILABLE"}"""
                else -> {
                    if (situation == Situation.SLOW) Thread.sleep(1_000)
                    rawOk?.let { raw -> 200 to raw } ?: respond(body)
                }
            }
            val bytes = payload.toByteArray(Charsets.UTF_8)
            it.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            runCatching {
                it.sendResponseHeaders(status, bytes.size.toLong())
                it.responseBody.write(bytes)
            }
        }
    }

    private fun ratesResponse(body: String): Pair<Int, String> {
        val node = mapper.readTree(body).get("hotelIds")
        val hotelIds = (0 until node.size()).map { node.get(it).stringValue() }
        val items = when (situation) {
            Situation.ONE_AVAILABLE_ONE_SOLD_OUT -> listOf(available(hotelIds[0]), soldOut(hotelIds[1]))
            Situation.MALFORMED_ITEM -> listOf(available(hotelIds[0]), available(hotelIds[1], total = "\"abc\""))
            Situation.UNKNOWN_SUPPLIER_ID -> hotelIds.map { available(it) } + available("s1-h-99999")
            else -> hotelIds.map { available(it) }
        }
        return 200 to """{"results":[${items.joinToString(",")}]}"""
    }

    private fun priceCheckResponse(body: String): Pair<Int, String> {
        val payload = when (situation) {
            Situation.PRICE_CHECK_SOLD_OUT -> """{"available":false,"version":$VERSION,"validUntil":${VERSION + 60_000}}"""
            Situation.MALFORMED_ITEM ->
                """{"available":true,"total":"abc","currency":"KRW","version":$VERSION,"validUntil":${VERSION + 60_000}}"""
            else -> """{"available":true,"total":184000,"currency":"KRW","version":$VERSION,"validUntil":${VERSION + 60_000}}"""
        }
        return 200 to payload
    }

    private fun available(hotelId: String, total: String = "184000") =
        """{"hotelId":"$hotelId","roomId":"rm02","rateId":"rt03","total":$total,"currency":"KRW","available":true,"version":$VERSION}"""

    private fun soldOut(hotelId: String) = """{"hotelId":"$hotelId","available":false,"version":$VERSION}"""

    private fun sign(timestamp: String, method: String, path: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal("$timestamp\n$method\n$path".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    companion object {
        const val VERSION = 1_795_889_123_456L
    }
}
