package io.github.pkdgood.metasearchlayer.app.gateway

import com.sun.net.httpserver.HttpServer
import io.github.pkdgood.metasearchlayer.app.adapter.FakeSupplierIdMapping
import io.github.pkdgood.metasearchlayer.app.adapter.a.DialectAStub
import io.github.pkdgood.metasearchlayer.app.adapter.registry.ProfileAdapterRegistry
import io.github.pkdgood.metasearchlayer.app.adapter.registry.SupplierProfile
import io.github.pkdgood.metasearchlayer.app.budget.BudgetClient
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** BH7: 공급사마다 `HttpClient`와 실행기가 따로라, S1이 30초 뒤에 응답해도 S2 호출이 밀리지 않는다. */
class BulkheadHttpTest {
    private val s1 = SupplierId("S1")
    private val s2 = SupplierId("S2")
    private val meters = SimpleMeterRegistry()
    private val release = CountDownLatch(1)
    private val s1Server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val s2Stub = DialectAStub("S2", "test-secret-s2")
    private val callers = Executors.newCachedThreadPool()
    private var gateway: DefaultSupplierGateway? = null

    @AfterEach
    fun tearDown() {
        release.countDown()
        callers.shutdownNow()
        gateway?.close()
        s1Server.stop(0)
        s2Stub.close()
    }

    private fun profile(sid: String, baseUrl: String) = SupplierProfile(
        id = SupplierId(sid), dialect = "a", batchSize = 250, rateTypes = listOf(RateType("A")),
        limit = LimitSpec.Rate(600, Duration.ofSeconds(60), true), priceCheckValidity = Duration.ofSeconds(60), blockFor = null,
        baseUrl = baseUrl, authKey = "test-key-${sid.lowercase()}", authSecret = "test-secret-${sid.lowercase()}",
    )

    private fun request() = RateRequest(
        StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0)),
        listOf(PropertyId("p000001")), RateType("A"), ObservationSource.SYNC, Duration.ofSeconds(5),
    )

    @Test
    fun `BH7 S1 스텁이 30초 뒤에 응답해도 S2 호출은 모두 Ok이고 S1 호출은 시한 안에 Failed TIMEOUT이다`() {
        s1Server.createContext("/a/S1/rates") { exchange ->
            release.await(30, TimeUnit.SECONDS)
            exchange.close()
        }
        s1Server.executor = Executors.newCachedThreadPool()
        s1Server.start()
        val registry = ProfileAdapterRegistry(
            listOf(
                profile("S1", "http://127.0.0.1:${s1Server.address.port}"),
                profile("S2", s2Stub.baseUrl),
            ),
            FakeSupplierIdMapping(), Clock.systemUTC(), meters,
        )
        val budget = object : BudgetClient {
            override fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass) = true
        }
        val gateway = DefaultSupplierGateway({ registry.adapter(it) }, budget, meters, registry.supplierIds(), BulkheadProperties())
            .also { this.gateway = it }

        val slowStartedAt = System.nanoTime()
        val slow = (1..16).map {
            callers.submit<Pair<GatewayResult<List<Observation>>, Duration>> {
                val startedAt = System.nanoTime()
                gateway.fetchRates(s1, request(), BudgetClass.BACKGROUND) to Duration.ofNanos(System.nanoTime() - startedAt)
            }
        }
        Thread.sleep(300) // S1 호출이 모두 나간 뒤
        val fast = (1..20).map {
            val startedAt = System.nanoTime()
            val result = gateway.fetchRates(s2, request(), BudgetClass.BACKGROUND)
            result to Duration.ofNanos(System.nanoTime() - startedAt)
        }

        assertThat(fast.map { it.first }).allMatch { it is GatewayResult.Ok }
        assertThat(fast.map { it.second }).allMatch { it < Duration.ofMillis(200) }
        val slowResults = slow.map { it.get() }
        assertThat(slowResults.map { it.first }).allMatch { it is GatewayResult.Failed && it.kind == FailureKind.TIMEOUT }
        assertThat(slowResults.map { it.second }).allMatch { it < Duration.ofMillis(5_600) }
        assertThat(Duration.ofNanos(System.nanoTime() - slowStartedAt)).isLessThan(Duration.ofSeconds(8))
    }
}
