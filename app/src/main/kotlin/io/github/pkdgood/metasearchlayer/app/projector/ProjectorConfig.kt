package io.github.pkdgood.metasearchlayer.app.projector

import io.github.pkdgood.metasearchlayer.app.store.PriceStoreWriter
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.kafka.core.ConsumerFactory
import java.time.Clock
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.StringSerializer
import org.springframework.boot.kafka.autoconfigure.KafkaProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder
import org.springframework.kafka.core.DefaultKafkaProducerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.core.ProducerFactory

const val PRICE_OBSERVED_TOPIC = "price-observed"
private const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProjectorProperties::class)
class ProjectorConfig {
    @Bean
    fun priceObservedTopic(): NewTopic =
        TopicBuilder.name(PRICE_OBSERVED_TOPIC).partitions(6).replicas(1)
            .config("retention.ms", RETENTION_MS.toString())
            .build()

    @Bean
    fun observationProducerFactory(
        kafkaProperties: KafkaProperties,
        properties: ProjectorProperties,
    ): ProducerFactory<String, String> {
        val props = kafkaProperties.buildProducerProperties() +
            mapOf(
                ProducerConfig.ACKS_CONFIG to "all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG to true,
                // send가 블록하는 시간도 publish-timeout-ms를 넘지 않게 한다
                ProducerConfig.MAX_BLOCK_MS_CONFIG to properties.publishTimeoutMs,
            )
        return DefaultKafkaProducerFactory(props, StringSerializer(), StringSerializer())
    }

    @Bean
    fun observationKafkaTemplate(factory: ProducerFactory<String, String>): KafkaTemplate<String, String> =
        KafkaTemplate(factory)

    @Bean
    fun storeProjector(
        consumerFactory: ConsumerFactory<String, String>,
        writer: PriceStoreWriter,
        clock: Clock,
        meters: MeterRegistry,
    ): StoreProjector = StoreProjector(consumerFactory, writer, clock, meters)

    @Bean
    fun observationPublisher(
        template: KafkaTemplate<String, String>,
        properties: ProjectorProperties,
        meters: MeterRegistry,
    ): ObservationPublisher =
        KafkaObservationPublisher(template, PRICE_OBSERVED_TOPIC, properties.publishTimeoutMs, meters)
}
