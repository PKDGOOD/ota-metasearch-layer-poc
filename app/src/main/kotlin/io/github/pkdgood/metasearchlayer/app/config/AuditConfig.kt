package io.github.pkdgood.metasearchlayer.app.config

import io.github.pkdgood.metasearchlayer.app.audit.AuditProperties
import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.audit.KafkaAuditRecorder
import io.micrometer.core.instrument.MeterRegistry
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.config.TopicConfig
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder
import org.springframework.kafka.core.KafkaTemplate
import java.time.Duration

/**
 * 대조용 기록(WP F)을 빈으로 잇는다. 토픽은 08 문서 1절대로 파티션 3, 보관 1일이다.
 * KafkaTemplate은 발행기(WP D)의 것을 같이 쓴다. 같은 타입을 하나 더 만들면 주입이 모호해진다.
 * 원래 WP H(조립)의 일이지만, 이 빈에 기대는 WP E, Q를 머지하려고 앞당겼다.
 */
@Configuration(proxyBeanMethods = false)
class AuditConfig {
    @Bean
    fun auditEventsTopic(props: AuditProperties): NewTopic =
        TopicBuilder.name(props.topic)
            .partitions(3)
            .replicas(1)
            .config(TopicConfig.RETENTION_MS_CONFIG, Duration.ofDays(1).toMillis().toString())
            .build()

    @Bean
    fun auditRecorder(kafka: KafkaTemplate<String, String>, meterRegistry: MeterRegistry, props: AuditProperties): AuditRecorder =
        KafkaAuditRecorder(kafka, meterRegistry, props)
}
