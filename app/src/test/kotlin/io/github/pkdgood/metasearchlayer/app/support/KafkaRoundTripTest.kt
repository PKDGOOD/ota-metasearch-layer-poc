package io.github.pkdgood.metasearchlayer.app.support

import org.apache.kafka.clients.consumer.ConsumerConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import java.time.Duration
import java.util.Properties
import java.util.UUID

class KafkaRoundTripTest(
    @Autowired private val kafkaTemplate: KafkaTemplate<String, String>,
    @Autowired private val consumerFactory: ConsumerFactory<String, String>,
) : IntegrationTestBase() {
    @Test
    fun `베이스의 Kafka에 발행한 메시지를 같은 키와 값으로 소비한다`() {
        val topic = "support-test-${UUID.randomUUID()}"
        kafkaTemplate.send(topic, "S1:p000001", "hello").get()

        val records = consumerFactory.createConsumer(
            "support-test-${UUID.randomUUID()}",
            null,
            null,
            Properties().apply { put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest") },
        ).use { consumer ->
            consumer.subscribe(listOf(topic))
            consumer.poll(Duration.ofSeconds(10)).toList()
        }

        assertThat(records).hasSize(1)
        assertThat(records.single().key()).isEqualTo("S1:p000001")
        assertThat(records.single().value()).isEqualTo("hello")
    }
}
