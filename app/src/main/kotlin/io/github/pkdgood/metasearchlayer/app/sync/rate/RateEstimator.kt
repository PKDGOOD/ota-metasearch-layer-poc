package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.app.projector.EventJson
import io.github.pkdgood.metasearchlayer.app.projector.PRICE_OBSERVED_TOPIC
import io.github.pkdgood.metasearchlayer.core.event.PriceObservedEvent
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.MeterRegistry
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.kafka.core.ConsumerFactory
import java.time.Duration
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

/**
 * price-observed를 읽어 대상별 변경 관측 통계를 쌓는다(05 문서 8절).
 * 자동 커밋을 끄고, 가져온 묶음을 모두 처리한 뒤에 커밋한다. Redis 쓰기가 실패하면 커밋하지 않고
 * 같은 묶음을 [retryIntervalMs]마다 다시 시도한다.
 */
class RateEstimator(
    private val consumerFactory: ConsumerFactory<String, String>,
    private val stats: RateStats,
    meters: MeterRegistry,
    private val topic: String = PRICE_OBSERVED_TOPIC,
    private val groupId: String = "rate-estimator",
    private val retryIntervalMs: Long = 1000,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(RateEstimator::class.java)
    private val running = AtomicBoolean(false)
    private val unreadable = meters.counter("metasearchlayer_rate_estimator_skipped_total", "reason", "unreadable")
    private val checkout = meters.counter("metasearchlayer_rate_estimator_skipped_total", "reason", "checkout")
    private val stale = meters.counter("metasearchlayer_rate_estimator_skipped_total", "reason", "stale")

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var consumer: Consumer<String, String>? = null

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread(::run, "rate-estimator").apply { start() }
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
            log.error("[rate] 소비 스레드 종료: error={}", e.toString())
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
                    if (running.get()) log.warn("[rate] 소비 실패: error={}", e.toString())
                    continue
                }
                if (records.isEmpty) continue
                if (processAll(records.map { r -> r.value() as String? })) commit(it)
            }
        }
    }

    /** 커밋이 실패해도 멈추지 않는다. 다시 받은 메시지는 `rate_observe`가 건너뛴다. */
    private fun commit(consumer: Consumer<String, String>) {
        try {
            consumer.commitSync()
        } catch (e: Exception) {
            if (running.get()) log.warn("[rate] 커밋 실패, 계속 진행: error={}", e.toString())
        }
    }

    /** 모두 처리했으면 true. 처리 도중 멈추면 false이고 커밋하지 않는다. */
    private fun processAll(values: List<String?>): Boolean {
        var next = 0
        while (next < values.size) {
            if (!running.get()) return false
            try {
                process(values[next])
                next++
            } catch (e: Exception) {
                log.warn("[rate] 통계 쓰기 실패, 다시 시도: error={}", e.toString())
                Thread.sleep(retryIntervalMs)
            }
        }
        return true
    }

    /** 해석 실패(값이 null인 것 포함)는 unreadable로 세고 넘어간다. 재시도 대상은 Redis 호출 실패뿐이다. */
    private fun process(value: String?) {
        val event = decode(value)
        if (event == null) {
            unreadable.increment()
            return
        }
        if (event.source == "CHECKOUT") {
            checkout.increment()
            return
        }
        val observation = try {
            stats.observe(event)
        } catch (e: IllegalArgumentException) {
            unreadable.increment()
            return
        }
        when (observation) {
            RateObservation.Skipped -> stale.increment()
            RateObservation.First -> Unit
            is RateObservation.Interval -> stats.addToSupplierSum(SupplierId(event.supplierId), observation)
        }
    }

    private fun decode(value: String?): PriceObservedEvent? =
        if (value == null) null else try {
            EventJson.read(value)
        } catch (e: Exception) {
            log.warn("[rate] 메시지 건너뜀: error={}", e.javaClass.simpleName)
            null
        }
}
