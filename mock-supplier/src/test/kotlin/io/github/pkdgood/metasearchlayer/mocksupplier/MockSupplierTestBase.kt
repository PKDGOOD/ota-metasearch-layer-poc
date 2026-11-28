package io.github.pkdgood.metasearchlayer.mocksupplier

import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 테스트가 시각을 직접 움직이는 시계. */
class TestClock(startMs: Long) : Clock() {
    private val now = AtomicLong(startMs)

    fun set(ms: Long) = now.set(ms)

    fun advance(ms: Long) = now.addAndGet(ms)

    override fun getZone() = ZoneOffset.UTC

    override fun withZone(zone: java.time.ZoneId?): Clock = this

    override fun instant(): Instant = Instant.ofEpochMilli(now.get())

    override fun millis(): Long = now.get()
}

@TestConfiguration
class TestClockConfig {
    @Bean
    @Primary
    fun testClock(): TestClock = TestClock(START_MS)

    companion object {
        /** 2026-12-01T00:00:00Z. 10초와 60초 구간의 경계에 맞는다. */
        const val START_MS = 1_796_083_200_000L
    }
}

private val sequence = AtomicLong(10)

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "metasearchlayer.mocksupplier.suppliers-dir=src/test/resources/suppliers",
        "metasearchlayer.mocksupplier.properties=300",
        "metasearchlayer.mocksupplier.seed=5",
    ],
)
@Import(TestClockConfig::class)
abstract class MockSupplierTestBase {
    @LocalServerPort
    protected var port: Int = 0

    @Autowired
    protected lateinit var clock: TestClock

    protected val http: HttpClient = HttpClient.newHttpClient()

    /** 이 테스트가 시작한 시각. 엔진도 이 시각부터 시작해 변경이 아직 없다. */
    protected var testStartMs: Long = 0

    /**
     * 컨텍스트를 공유하는 테스트끼리 한도 구간과 가격 확인 고정이 겹치지 않게, 테스트마다 다른 시각에서 시작하고
     * 관리용 API로 상태를 처음으로 되돌린다.
     */
    @BeforeEach
    fun startFresh() {
        testStartMs = TestClockConfig.START_MS + sequence.incrementAndGet() * 1_000_000L
        clock.set(testStartMs)
        check(postAdmin("/admin/reset").status == 200)
    }

    protected data class Reply(val status: Int, val body: String)

    protected fun url(path: String): URI = URI.create("http://localhost:$port$path")

    protected fun get(path: String): Reply = send(HttpRequest.newBuilder(url(path)).GET().build())

    protected fun put(path: String, json: String): Reply =
        send(HttpRequest.newBuilder(url(path)).header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(json)).build())

    protected fun postAdmin(path: String): Reply = send(HttpRequest.newBuilder(url(path)).POST(HttpRequest.BodyPublishers.noBody()).build())

    /** 방언 A 요청. 서명은 [sign]으로 올바르게 만든다. */
    protected fun postA(path: String, json: String, secret: String = "test-secret-s1", timestampSec: Long = clock.millis() / 1000, signature: String? = null): Reply {
        val sig = signature ?: sign(secret, timestampSec, "POST", path)
        return send(
            HttpRequest.newBuilder(url(path)).header("Content-Type", "application/json")
                .header("X-Timestamp", timestampSec.toString()).header("X-Signature", sig)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
        )
    }

    protected fun sign(secret: String, timestampSec: Long, method: String, path: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return mac.doFinal("$timestampSec\n$method\n$path".toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun send(request: HttpRequest): Reply {
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        return Reply(response.statusCode(), response.body())
    }
}
