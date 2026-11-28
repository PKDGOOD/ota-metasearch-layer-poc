package io.github.pkdgood.metasearchlayer.app.projector

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.event.toObservation
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.serialization.StringSerializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.DefaultKafkaProducerFactory
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.core.ProducerFactory
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.Properties
import java.util.UUID

class KafkaObservationPublisherTest(
    @Autowired private val publisher: ObservationPublisher,
    @Autowired private val properties: ProjectorProperties,
    @Autowired private val producerFactory: ProducerFactory<String, String>,
    @Autowired private val consumerFactory: ConsumerFactory<String, String>,
) : IntegrationTestBase() {

    private fun observation(pid: String, version: Long) = Observation(
        supplierId = SupplierId("S1"),
        propertyId = PropertyId(pid),
        stay = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0)),
        rateType = RateType("A"),
        state = StockState.AVAILABLE,
        options = listOf(
            OptionPrice(RoomTypeId("$pid-r01"), OptionId("$pid-r01-o01"), RateType("A"), 150_000, "KRW", version),
        ),
        version = version,
        requestedAt = Instant.ofEpochMilli(1_800_000_000_000),
        source = ObservationSource.SYNC,
    )

    @Test
    fun `발행한 관측을 price-observed에서 소비하면 같은 값이고 키는 공급사와 숙소다`() {
        val sent = observation("p-${UUID.randomUUID()}", 7)

        val ok = publisher.publish(listOf(sent))

        val consumer = consumerFactory.createConsumer(
            "publisher-test-${UUID.randomUUID()}", null, null,
            Properties().apply { put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest") },
        )
        val record = consumer.use {
            it.subscribe(listOf(PRICE_OBSERVED_TOPIC))
            generateSequence { it.poll(Duration.ofSeconds(2)).toList() }.take(10).flatten()
                .first { r -> r.key() == "S1:${sent.propertyId.value}" }
        }
        assertThat(ok).isTrue()
        assertThat(EventJson.read(record.value()).toObservation()).isEqualTo(sent)
    }

    @Test
    fun `프로듀서는 acks all과 멱등 설정으로 만든다`() {
        val config = producerFactory.configurationProperties

        assertThat(config[ProducerConfig.ACKS_CONFIG]).isEqualTo("all")
        assertThat(config[ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG]).isEqualTo(true)
    }

    @Test
    fun `Kafka에 닿지 않으면 예외 없이 false를 돌려주고 실패를 센다`() {
        val meters = SimpleMeterRegistry()
        val dead = DefaultKafkaProducerFactory<String, String>(
            mapOf(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to "localhost:1",
                ProducerConfig.MAX_BLOCK_MS_CONFIG to 300,
                ProducerConfig.ACKS_CONFIG to "all",
            ),
            StringSerializer(), StringSerializer(),
        )
        val unreachable = KafkaObservationPublisher(KafkaTemplate(dead), PRICE_OBSERVED_TOPIC, 500, meters)

        val started = System.nanoTime()
        val ok = unreachable.publish((1..5).map { observation("p$it", 1) })
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(ok).isFalse()
        assertThat(elapsedMs).isLessThan(1500)
        assertThat(
            meters.counter("metasearchlayer_observations_published_total", "sid", "S1", "source", "SYNC", "result", "failed").count(),
        ).isEqualTo(5.0)
    }

    @Test
    fun `프로듀서가 블록하는 시간은 publish-timeout-ms 이하다`() {
        val maxBlock = producerFactory.configurationProperties[ProducerConfig.MAX_BLOCK_MS_CONFIG]

        assertThat(maxBlock).isEqualTo(properties.publishTimeoutMs)
    }
}
