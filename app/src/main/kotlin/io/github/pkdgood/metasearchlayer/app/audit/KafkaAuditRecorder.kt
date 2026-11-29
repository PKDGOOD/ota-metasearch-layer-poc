package io.github.pkdgood.metasearchlayer.app.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.kafka.core.KafkaTemplate

/**
 * 토픽 `audit-events`에 키 `requestId`로 남긴다. 발행 실패는 응답에 영향을 주지 않고
 * `metasearchlayer_audit_publish_failed_total{type}`으로만 센다.
 * 표본을 뽑는 것은 부르는 쪽이다([AuditSampler]). 여기서는 받은 것을 그대로 남긴다.
 */
class KafkaAuditRecorder(
    private val kafka: KafkaTemplate<String, String>,
    private val registry: MeterRegistry,
    private val properties: AuditProperties = AuditProperties(),
) : AuditRecorder {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun listSample(record: ListSample) =
        publish(AuditJson.LIST_SAMPLE, record.requestId) { AuditJson.encode(record) }

    override fun coverageSnapshot(record: CoverageSnapshot) =
        publish(AuditJson.COVERAGE_SNAPSHOT, record.requestId) { AuditJson.encode(record) }

    override fun quote(record: QuoteRecord) =
        publish(AuditJson.QUOTE, record.requestId) { AuditJson.encode(record) }

    override fun detailSample(record: DetailSample) =
        publish(AuditJson.DETAIL_SAMPLE, record.requestId) { AuditJson.encode(record) }

    private fun publish(type: String, key: String, encode: () -> String) {
        try {
            kafka.send(properties.topic, key, encode()).whenComplete { _, error ->
                if (error != null) failed(type, error)
            }
        } catch (e: Exception) {
            failed(type, e)
        }
    }

    private fun failed(type: String, error: Throwable) {
        registry.counter("metasearchlayer_audit_publish_failed_total", "type", type).increment()
        log.warn("[audit] 대조용 기록 발행 실패: type={} error={}", type, error.toString())
    }
}
