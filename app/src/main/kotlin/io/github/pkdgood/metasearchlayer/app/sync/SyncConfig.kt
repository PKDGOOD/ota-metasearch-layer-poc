package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.app.budget.BudgetReader
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Duration

/**
 * `metasearchlayer.sync.enabled=false`면 이 설정이 통째로 빠져 일정 계산도 워커도 돌지 않는다.
 * 필요한 빈이 하나라도 없으면 기동이 실패한다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "metasearchlayer.sync", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class SyncConfig {
    @Bean
    fun syncEngine(
        props: SyncProperties,
        redis: StringRedisTemplate,
        seen: SeenStays,
        clock: Clock,
        meters: MeterRegistry,
        registry: AdapterRegistry,
        gateway: SupplierGateway,
        budget: BudgetReader,
        demand: DemandSignals,
        changeRates: ChangeRates,
        publisher: ObservationPublisher,
        store: PriceStore,
        catalog: Catalog,
        @Value("\${metasearchlayer.gateway.timeout-ms:5000}") timeoutMs: Long,
    ): SyncEngine {
        val queue = SyncQueue(redis)
        val sizer = WorkerSizer(props, budget::backgroundRatePerSec, meters)
        val fetcher = CellFetcher(gateway, publisher, meters, Duration.ofMillis(timeoutMs), sizer)
        return SyncEngine(
            registry.supplierIds(),
            UniformScheduler(redis, queue, seen, catalog, store, gateway, budget, demand, changeRates, props, clock, meters = meters),
            SyncWorker(queue, fetcher, gateway, props, clock),
            props,
            sizer,
        )
    }

    @Bean
    fun syncRunner(engine: SyncEngine): SyncRunner = SyncRunner(engine)
}

/** 앱이 뜰 때 수집 엔진을 시작하고 내려갈 때 멈춘다. */
class SyncRunner(private val engine: SyncEngine) : SmartLifecycle {
    @Volatile
    private var running = false

    override fun start() {
        engine.start()
        running = true
    }

    override fun stop() {
        engine.stop()
        running = false
    }

    override fun isRunning(): Boolean = running
}
