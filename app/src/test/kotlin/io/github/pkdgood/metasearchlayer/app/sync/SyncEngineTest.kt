package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class SyncEngineTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private fun runEngine(props: SyncProperties): Pair<FakePublisher, WorkerSizer> {
        val clock = Clock.systemUTC()
        val sid = SupplierId("S-${UUID.randomUUID()}")
        val region = RegionId("rg-${UUID.randomUUID()}")
        val stay = StayQuery(LocalDate.now(clock).plusDays(30), 1, Occupancy(2, 0))
        val gateway = FakeGateway()
        val publisher = FakePublisher()
        val queue = SyncQueue(redis)
        val catalog = FakeCatalog(mapOf(region to properties(region, 5, listOf(sid))))
        val scheduler = UniformScheduler(
            redis, queue, FakeSeenStays(listOf(region to stay)), catalog, FakePriceStore(), gateway,
            FakeBudgetReader(), FakeDemandSignals(), FakeChangeRates(), props, clock,
        )
        val sizer = WorkerSizer(props, { 8.0 })
        val fetcher = CellFetcher(gateway, publisher, SimpleMeterRegistry(), Duration.ofSeconds(5), sizer)
        val engine = SyncEngine(listOf(sid), scheduler, SyncWorker(queue, fetcher, gateway, props, clock), props, sizer)

        engine.start()
        try {
            await().atMost(Duration.ofSeconds(10)).until { publisher.published.size >= 5 }
        } finally {
            engine.stop()
        }
        return publisher to sizer
    }

    @Test
    fun `일정 계산과 워커가 함께 돌아 조회된 조합의 숙소를 수집한다`() {
        val (publisher, _) = runEngine(SyncProperties(workers = 2, scheduleIntervalMs = 100))

        assertThat(publisher.published.map { it.propertyId.value }.toSet()).hasSize(5)
    }

    @Test
    fun `워커 수를 자동으로 두면 정한 수의 워커가 수집한다`() {
        val (publisher, sizer) = runEngine(SyncProperties(workers = 0, workersMax = 6, scheduleIntervalMs = 100))

        assertThat(publisher.published.map { it.propertyId.value }.toSet()).hasSize(5)
        assertThat(sizer.loopCount).isEqualTo(6)
    }
}

class SyncEngineErrorTest {
    private val sid = SupplierId("S1")
    private val props = SyncProperties(workers = 1, scheduleIntervalMs = 20)
    private val sizer = WorkerSizer(props, { 8.0 })

    @Test
    fun `일정 계산이 Error를 던져도 다음 주기가 돈다`() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val scheduler = org.mockito.Mockito.mock(UniformScheduler::class.java)
        org.mockito.Mockito.`when`(scheduler.runOnce(sid)).thenAnswer {
            if (calls.incrementAndGet() == 1) throw OutOfMemoryError("test")
            null
        }
        val worker = org.mockito.Mockito.mock(SyncWorker::class.java)
        org.mockito.Mockito.`when`(worker.runOnce(sid)).thenReturn(1_000L)
        val engine = SyncEngine(listOf(sid), scheduler, worker, props, sizer)

        engine.start()
        try {
            await().atMost(Duration.ofSeconds(5)).until { calls.get() >= 3 }
        } finally {
            engine.stop()
        }
    }

    @Test
    fun `워커가 Error를 만나도 다음 작업을 처리한다`() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val scheduler = org.mockito.Mockito.mock(UniformScheduler::class.java)
        val worker = org.mockito.Mockito.mock(SyncWorker::class.java)
        org.mockito.Mockito.`when`(worker.runOnce(sid)).thenAnswer {
            if (calls.incrementAndGet() == 1) throw OutOfMemoryError("test")
            1L
        }
        val engine = SyncEngine(listOf(sid), scheduler, worker, props, sizer)

        engine.start()
        try {
            await().atMost(Duration.ofSeconds(10)).until { calls.get() >= 2 }
        } finally {
            engine.stop()
        }
    }
}

class SyncConfigTest {
    @Configuration
    @EnableConfigurationProperties(SyncProperties::class)
    class PropsConfig

    private val runner = ApplicationContextRunner()
        .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration::class.java))
        .withUserConfiguration(PropsConfig::class.java, SyncConfig::class.java)
        .withBean(StringRedisTemplate::class.java, { org.mockito.Mockito.mock(StringRedisTemplate::class.java) })
        .withBean(SeenStays::class.java, { FakeSeenStays(emptyList()) })
        .withBean(Clock::class.java, { Clock.systemUTC() })
        .withBean(io.micrometer.core.instrument.MeterRegistry::class.java, { SimpleMeterRegistry() })

    @Test
    fun `enabled가 false면 수집 빈이 하나도 만들어지지 않는다`() {
        runner.withPropertyValues("metasearchlayer.sync.enabled=false").run { context ->
            assertThat(context).doesNotHaveBean(SyncRunner::class.java)
        }
    }

    @Test
    fun `enabled가 true인데 필요한 빈이 없으면 기동이 실패한다`() {
        runner.withPropertyValues("metasearchlayer.sync.enabled=true").run { context ->
            assertThat(context).hasFailed()
        }
    }

    @Test
    fun `필요한 빈이 모두 있으면 수집 엔진을 시작하고 내려갈 때 멈춘다`() {
        val registry = object : AdapterRegistry {
            override fun adapter(supplierId: SupplierId): SupplierAdapter = throw NoSuchElementException()

            override fun supplierIds(): List<SupplierId> = emptyList()
        }
        runner
            .withBean(AdapterRegistry::class.java, { registry })
            .withBean(io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway::class.java, { FakeGateway() })
            .withBean(io.github.pkdgood.metasearchlayer.app.budget.BudgetReader::class.java, { FakeBudgetReader() })
            .withBean(DemandSignals::class.java, { FakeDemandSignals() })
            .withBean(ChangeRates::class.java, { FakeChangeRates() })
            .withBean(io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher::class.java, { FakePublisher() })
            .withBean(io.github.pkdgood.metasearchlayer.app.store.PriceStore::class.java, { FakePriceStore() })
            .withBean(io.github.pkdgood.metasearchlayer.core.model.Catalog::class.java, { FakeCatalog(emptyMap()) })
            .withPropertyValues("metasearchlayer.sync.enabled=true")
            .run { context ->
                assertThat(context.getBean(SyncRunner::class.java).isRunning).isTrue()
            }
    }
}
