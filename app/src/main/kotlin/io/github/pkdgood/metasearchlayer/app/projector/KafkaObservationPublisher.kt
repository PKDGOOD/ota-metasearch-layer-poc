package io.github.pkdgood.metasearchlayer.app.projector

import io.github.pkdgood.metasearchlayer.core.event.toEvent
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.kafka.core.KafkaTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** 키는 `<sid>:<pid>`다(05 문서 1절). 프로듀서의 acks=all과 멱등 설정은 [ProjectorConfig]에 있다. */
class KafkaObservationPublisher(
    private val kafka: KafkaTemplate<String, String>,
    private val topic: String,
    private val timeoutMs: Long,
    private val meters: MeterRegistry,
) : ObservationPublisher {

    override fun publish(observations: List<Observation>): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val sent = observations.map { it to send(it, deadline) }
        return sent.map { (observation, future) ->
            val ok = awaitRecorded(future, deadline)
            countPublished(observation, ok)
            ok
        }.all { it }
    }

    /** send는 메타데이터를 기다리며 블록할 수 있으므로, 마감이 지났으면 보내지 않고 실패로 둔다. */
    private fun send(observation: Observation, deadlineNanos: Long): CompletableFuture<*> =
        if (System.nanoTime() >= deadlineNanos) {
            CompletableFuture.failedFuture<Unit>(IllegalStateException("publish timeout"))
        } else try {
            val key = "${observation.supplierId.value}:${observation.propertyId.value}"
            kafka.send(topic, key, EventJson.write(observation.toEvent()))
        } catch (e: Exception) {
            CompletableFuture.failedFuture<Unit>(e)
        }

    private fun awaitRecorded(future: CompletableFuture<*>, deadlineNanos: Long): Boolean =
        try {
            future.get(maxOf(deadlineNanos - System.nanoTime(), 0L), TimeUnit.NANOSECONDS)
            true
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: Exception) {
            false
        }

    private fun countPublished(observation: Observation, ok: Boolean) {
        meters.counter(
            "metasearchlayer_observations_published_total",
            "sid", observation.supplierId.value,
            "source", observation.source.name,
            "result", if (ok) "ok" else "failed",
        ).increment()
    }
}
