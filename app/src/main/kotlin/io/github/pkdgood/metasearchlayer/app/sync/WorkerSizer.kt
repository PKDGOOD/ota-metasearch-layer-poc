package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/** 공급사로 나간 BACKGROUND 호출 한 번의 시간을 받는다(게이트웨이 호출 앞뒤). */
fun interface LatencyRecorder {
    fun record(supplierId: SupplierId, latencyMs: Double)
}

/**
 * 공급사마다 워커 수 `W`를 정한다(07 문서 11절). `workers`가 1 이상이면 그 수로 고정하고,
 * 0이면 `W = clamp(⌈ratePerSec × L̂ × 2⌉, 1, workers-max)`다. `L̂`은 호출 시간의 지수 이동 평균이다.
 * [ratePerSec]는 공급사가 초당 받는 호출 수다.
 */
class WorkerSizer(
    private val props: SyncProperties,
    private val ratePerSec: (SupplierId) -> Double,
    private val meters: MeterRegistry = SimpleMeterRegistry(),
) : LatencyRecorder {
    private val log = LoggerFactory.getLogger(WorkerSizer::class.java)
    private val averageMs = ConcurrentHashMap<SupplierId, Double>()
    private val current = ConcurrentHashMap<SupplierId, AtomicInteger>()

    /** 워커 루프를 몇 개 띄우나. 자동이면 [SyncProperties.workersMax]개를 띄우고 [current] 이상의 번호는 쉰다. */
    val loopCount: Int get() = if (props.workers >= 1) props.workers else props.workersMax

    override fun record(supplierId: SupplierId, latencyMs: Double) {
        averageMs.merge(supplierId, latencyMs) { old, new -> old * (1 - EMA_WEIGHT) + new * EMA_WEIGHT }
    }

    /** 잰 것이 없으면 `initial-latency-ms`. */
    fun latencyMs(supplierId: SupplierId): Double = averageMs[supplierId] ?: props.initialLatencyMs.toDouble()

    /** 지금 데이터로 구한 워커 수. 상태를 바꾸지 않는다. */
    fun compute(supplierId: SupplierId): Int {
        if (props.workers >= 1) return props.workers
        val wanted = ceil(ratePerSec(supplierId) * latencyMs(supplierId) / 1000.0 * HEADROOM).toInt()
        return wanted.coerceIn(1, props.workersMax)
    }

    /** 다시 구해 반영한다. 일정 계산 주기마다 부른다. 바뀌면 로그를 남긴다. */
    fun refresh(supplierId: SupplierId): Int {
        val workers = compute(supplierId)
        val holder = current.computeIfAbsent(supplierId) {
            AtomicInteger(workers).also { holder ->
                Gauge.builder("metasearchlayer_sync_workers") { holder.get() }.tag("sid", supplierId.value).register(meters)
            }
        }
        val before = holder.getAndSet(workers)
        if (before != workers) {
            log.info("[sync] 워커 수 변경: sid={} from={} to={} latencyMs={}", supplierId.value, before, workers, latencyMs(supplierId).toLong())
        }
        return workers
    }

    /** 마지막으로 반영한 워커 수. 아직 구한 적이 없으면 지금 구한다. */
    fun current(supplierId: SupplierId): Int = current[supplierId]?.get() ?: refresh(supplierId)

    companion object {
        const val EMA_WEIGHT = 0.2
        const val HEADROOM = 2
    }
}
