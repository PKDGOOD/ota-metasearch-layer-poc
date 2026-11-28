package io.github.pkdgood.metasearchlayer.app.projector

import io.github.pkdgood.metasearchlayer.app.store.PriceStoreWriter
import io.github.pkdgood.metasearchlayer.core.event.toObservation
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.micrometer.core.instrument.MeterRegistry
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.kafka.core.ConsumerFactory
import java.time.Clock
import java.time.Duration
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * price-observed를 읽어 저장소에 반영한다(05 문서 6절).
 * 자동 커밋을 끄고, 가져온 묶음을 모두 반영한 뒤에 커밋한다. 저장소 쓰기가 실패하면 커밋하지 않고
 * 같은 묶음을 [retryIntervalMs]마다 다시 시도한다. 이미 반영한 이벤트는 버전 비교가 건너뛴다.
 */
class StoreProjector(
    private val consumerFactory: ConsumerFactory<String, String>,
    private val writer: PriceStoreWriter,
    private val clock: Clock,
    meters: MeterRegistry,
    private val topic: String = PRICE_OBSERVED_TOPIC,
    private val groupId: String = "store-projector",
    private val retryIntervalMs: Long = 1000,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(StoreProjector::class.java)
    private val running = AtomicBoolean(false)
    private val appliedCounter = meters.counter("metasearchlayer_projector_applied_total", "result", "applied")
    private val staleCounter = meters.counter("metasearchlayer_projector_applied_total", "result", "stale")
    private val skippedCounter = meters.counter("metasearchlayer_projector_skipped_total")
    private val lagMs = AtomicLong(0).also { meters.gauge("metasearchlayer_projector_lag_ms", it) }

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var consumer: org.apache.kafka.clients.consumer.Consumer<String, String>? = null

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread(::run, "store-projector").apply { start() }
    }

    override fun stop() {
        running.set(false)
        consumer?.wakeup()
        thread?.join()
        thread = null
    }

    override fun isRunning(): Boolean = running.get()

    private fun run() {
        try {
            consume()
        } catch (e: Exception) {
            log.error("[projector] 소비 스레드 종료: error={}", e.toString())
        } finally {
            running.set(false)
        }
    }

    private fun consume() {
        val consumer = consumerFactory.createConsumer(
            groupId, null, null,
            Properties().apply {
                put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
                put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
            },
        )
        this.consumer = consumer
        consumer.use {
            it.subscribe(listOf(topic))
            while (running.get()) {
                val records = try {
                    it.poll(Duration.ofMillis(200))
                } catch (e: org.apache.kafka.common.errors.AuthenticationException) {
                    throw e
                } catch (e: org.apache.kafka.common.errors.AuthorizationException) {
                    throw e
                } catch (e: Exception) {
                    if (running.get()) log.warn("[projector] 소비 실패: error={}", e.toString())
                    continue
                }
                if (records.isEmpty) continue
                if (applyAll(decode(records.toList()))) commit(it)
            }
        }
    }

    /** 커밋이 실패해도 멈추지 않는다. 다시 받은 메시지는 버전 비교가 건너뛴다. */
    private fun commit(consumer: org.apache.kafka.clients.consumer.Consumer<String, String>) {
        try {
            consumer.commitSync()
        } catch (e: Exception) {
            if (running.get()) log.warn("[projector] 커밋 실패, 계속 진행: error={}", e.toString())
        }
    }

    private fun decode(records: List<ConsumerRecord<String, String>>): List<Observation> =
        records.mapNotNull { record ->
            try {
                EventJson.read(record.value()).toObservation()
            } catch (e: Exception) {
                skippedCounter.increment()
                log.warn("[projector] 메시지 건너뜀: partition={} offset={} error={}", record.partition(), record.offset(), e.javaClass.simpleName)
                null
            }
        }

    /** 모두 반영했으면 true. 반영 도중 멈추면 false이고 커밋하지 않는다. */
    private fun applyAll(observations: List<Observation>): Boolean {
        var next = 0
        while (next < observations.size) {
            if (!running.get()) return false
            try {
                apply(observations[next])
                next++
            } catch (e: Exception) {
                log.warn("[projector] 저장소 쓰기 실패, 다시 시도: error={}", e.toString())
                Thread.sleep(retryIntervalMs)
            }
        }
        return true
    }

    private fun apply(observation: Observation) {
        val applied = writer.put(observation)
        (if (applied) appliedCounter else staleCounter).increment()
        lagMs.set(clock.millis() - observation.requestedAt.toEpochMilli())
    }
}
