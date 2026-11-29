package io.github.pkdgood.metasearchlayer.app.store

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * `metasearchlayer_store_memory_bytes`: Redis `used_memory`를 주기적으로 읽어 gauge로 낸다(08 문서 2절).
 * Redis를 읽지 못하면 경고만 남기고 마지막 값을 유지한다.
 */
@Component
class StoreMemoryGauge(
    private val redis: StringRedisTemplate,
    meters: MeterRegistry,
    @Qualifier(SCHEDULER) private val scheduler: ScheduledExecutorService,
    @Value("\${metasearchlayer.store.memory-poll-interval-ms:10000}") private val intervalMs: Long,
) {
    private val usedMemory = AtomicLong(0)

    init {
        Gauge.builder(METRIC, usedMemory) { it.get().toDouble() }.baseUnit("bytes").register(meters)
    }

    @PostConstruct
    fun start() {
        scheduler.scheduleWithFixedDelay(::refresh, 0, intervalMs, TimeUnit.MILLISECONDS)
    }

    fun refresh() {
        try {
            val info = redis.execute { it.serverCommands().info("memory") }
            val bytes = info?.getProperty("used_memory")?.toLongOrNull()
            if (bytes == null) {
                log.warn("[store] 메모리 지표 읽기 실패: reason=used_memory 없음")
                return
            }
            usedMemory.set(bytes)
        } catch (e: Exception) {
            log.warn("[store] 메모리 지표 읽기 실패: reason={}", e.toString())
        }
    }

    companion object {
        const val METRIC = "metasearchlayer_store_memory_bytes"
        const val SCHEDULER = "storeMemoryScheduler"
        private val log = LoggerFactory.getLogger(StoreMemoryGauge::class.java)
    }
}

@Configuration
@EnableConfigurationProperties(StoreProperties::class)
class StoreMemoryConfig {
    @Bean(name = [StoreMemoryGauge.SCHEDULER], destroyMethod = "shutdownNow")
    fun storeMemoryScheduler(): ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "store-memory-gauge").apply { isDaemon = true } }
}
