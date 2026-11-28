package io.github.pkdgood.metasearchlayer.app.config

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.audit.KafkaAuditRecorder
import org.apache.kafka.clients.admin.NewTopic
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

@SpringBootTest
class AuditConfigTest(
    @Autowired private val recorder: AuditRecorder,
    @Autowired private val auditEventsTopic: NewTopic,
) {
    @Test
    fun `대조용 기록기는 Kafka 기록기다`() {
        assertThat(recorder).isInstanceOf(KafkaAuditRecorder::class.java)
    }

    @Test
    fun `audit-events 토픽은 파티션 3개, 보관 1일이다`() {
        assertThat(auditEventsTopic.name()).isEqualTo("audit-events")
        assertThat(auditEventsTopic.numPartitions()).isEqualTo(3)
        assertThat(auditEventsTopic.configs()["retention.ms"]).isEqualTo("86400000")
    }
}
