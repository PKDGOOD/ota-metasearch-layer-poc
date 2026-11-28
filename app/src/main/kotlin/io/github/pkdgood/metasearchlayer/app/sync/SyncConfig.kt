package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Duration

/** `metasearchlayer.sync.enabled=false`면 이 설정이 통째로 빠져 일정 계산도 워커도 돌지 않는다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "metasearchlayer.sync", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class SyncConfig {
    @Bean
    fun syncRunner(
        props: SyncProperties,
        redis: StringRedisTemplate,
        seen: SeenStays,
        clock: Clock,
        meters: MeterRegistry,
        registry: ObjectProvider<AdapterRegistry>,
        gateway: ObjectProvider<SupplierGateway>,
        publisher: ObjectProvider<ObservationPublisher>,
        store: ObjectProvider<PriceStore>,
        catalog: ObjectProvider<Catalog>,
        @Value("\${metasearchlayer.gateway.timeout-ms:5000}") timeoutMs: Long,
    ): SyncRunner = SyncRunner {
        val deps = listOf(registry, gateway, publisher, store, catalog)
        if (deps.any { it.getIfAvailable() == null }) {
            null
        } else {
            val queue = SyncQueue(redis)
            val supplierGateway = gateway.getObject()
            val fetcher = CellFetcher(supplierGateway, publisher.getObject(), meters, Duration.ofMillis(timeoutMs))
            SyncEngine(
                registry.getObject().supplierIds(),
                UniformScheduler(redis, queue, seen, catalog.getObject(), store.getObject(), supplierGateway, props, clock),
                SyncWorker(queue, fetcher, supplierGateway, props, clock),
                props,
            )
        }
    }
}

/**
 * 앱이 뜰 때 수집 엔진을 시작하고 내려갈 때 멈춘다.
 * 필요한 빈(어댑터 등록, 게이트웨이, 발행기, 가격 저장소, 카탈로그) 중 없는 것이 있으면 시작하지 않는다.
 */
class SyncRunner(private val engineFactory: () -> SyncEngine?) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(SyncRunner::class.java)

    @Volatile
    private var engine: SyncEngine? = null

    override fun start() {
        val created = engineFactory()
        if (created == null) {
            log.warn("[sync] 필요한 빈이 없어 수집을 시작하지 않음")
            return
        }
        created.start()
        engine = created
    }

    override fun stop() {
        engine?.stop()
        engine = null
    }

    override fun isRunning(): Boolean = engine != null
}
