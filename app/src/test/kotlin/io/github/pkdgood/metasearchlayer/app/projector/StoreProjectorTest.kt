package io.github.pkdgood.metasearchlayer.app.projector

import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.PriceStoreWriter
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.event.toEvent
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
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class StoreProjectorTest(
    @Autowired private val kafka: KafkaTemplate<String, String>,
    @Autowired private val consumerFactory: ConsumerFactory<String, String>,
    @Autowired private val writer: PriceStoreWriter,
    @Autowired private val store: PriceStore,
) : IntegrationTestBase() {
    private val s1 = SupplierId("S1")
    private val rateA = RateType("A")
    private val stay = StayQuery(LocalDate.parse("2099-01-10"), 2, Occupancy(2, 0))
    private val run = UUID.randomUUID().toString().take(8)
    private val topic = "projector-test-$run"
    private val groupId = "projector-test-$run"
    private val meters = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.ofEpochMilli(1_800_000_010_000), ZoneOffset.UTC)

    private fun obs(pid: String, version: Long, total: Long = 100_000 + version) = Observation(
        s1, PropertyId(pid), stay, rateA, StockState.AVAILABLE,
        listOf(OptionPrice(RoomTypeId("$pid-r01"), OptionId("$pid-r01-o01"), rateA, total, "KRW", version)),
        version, Instant.ofEpochMilli(1_800_000_000_000 + version), ObservationSource.SYNC,
    )

    private fun publisher() = KafkaObservationPublisher(kafka, topic, 5000, SimpleMeterRegistry())

    private fun projector(
        w: PriceStoreWriter = writer,
        group: String = groupId,
        m: SimpleMeterRegistry = meters,
    ) = StoreProjector(consumerFactory, w, clock, m, topic, group, retryIntervalMs = 50)

    private fun stored(pid: String) = store.get(PropertyId(pid), stay, listOf(s1))[s1]?.byRateType?.get(rateA)

    private fun awaitStored(pid: String, version: Long) =
        await().atMost(Duration.ofSeconds(30)).untilAsserted { assertThat(stored(pid)?.version).isEqualTo(version) }

    @Test
    fun `P1 반영기를 50개 처리 중에 멈췄다가 다시 띄워도 100개 모두 반영된다`() {
        val pids = (1..100).map { "p$run-%03d".format(it) }
        assertThat(publisher().publish(pids.map { obs(it, 1) })).isTrue()
        lateinit var first: StoreProjector
        val seen = AtomicInteger()
        val dyingWriter = object : PriceStoreWriter {
            override fun put(observation: Observation): Boolean {
                val applied = writer.put(observation)
                if (seen.incrementAndGet() == 50) {
                    Thread { first.stop() }.start()
                    await().atMost(Duration.ofSeconds(5)).until { !first.isRunning }
                }
                return applied
            }
        }

        first = projector(dyingWriter)
        first.start()
        await().atMost(Duration.ofSeconds(30)).until { !first.isRunning }
        first.stop()
        assertThat(seen.get()).isEqualTo(50)
        val second = projector()
        second.start()

        pids.forEach { awaitStored(it, 1) }
        second.stop()
        assertThat(pids.map { stored(it)!!.options.single().totalMinor }).allMatch { it == 100_001L }
    }

    @Test
    fun `P2 같은 이벤트를 세 번 순서를 섞어 발행해도 최종 값은 가장 높은 버전이다`() {
        val pid = "p$run-order"
        val events = listOf(obs(pid, 1), obs(pid, 3), obs(pid, 2))
        val shuffled = listOf(3, 1, 2, 2, 3, 1, 1, 3, 2).map { events.first { e -> e.version == it.toLong() } }
        assertThat(publisher().publish(shuffled)).isTrue()

        val projector = projector()
        projector.start()

        awaitStored(pid, 3)
        projector.stop()
        assertThat(stored(pid)!!.options.single().totalMinor).isEqualTo(100_003)
        assertThat(meters.counter("metasearchlayer_projector_applied_total", "result", "applied").count()).isGreaterThanOrEqualTo(1.0)
        assertThat(meters.counter("metasearchlayer_projector_applied_total", "result", "stale").count()).isGreaterThanOrEqualTo(1.0)
    }

    @Test
    fun `P3 깨진 JSON이 섞여 있으면 건너뛰고 나머지를 반영하며 지표를 올린다`() {
        val good1 = "p$run-g1"
        val good2 = "p$run-g2"
        kafka.send(topic, "S1:$good1", EventJson.write(obs(good1, 1).toEvent())).get()
        kafka.send(topic, "S1:x", "{이건 JSON이 아니다").get()
        kafka.send(topic, "S1:y", """{"eventId":"e"}""").get()
        kafka.send(topic, "S1:z", EventJson.write(obs("pz", 1).toEvent()).replace("2099-01-10:2:2-0", "깨진키")).get()
        kafka.send(topic, "S1:$good2", EventJson.write(obs(good2, 1).toEvent())).get()

        val projector = projector()
        projector.start()

        awaitStored(good1, 1)
        awaitStored(good2, 1)
        projector.stop()
        assertThat(meters.counter("metasearchlayer_projector_skipped_total").count()).isEqualTo(3.0)
    }

    @Test
    fun `모르는 필드가 있는 이벤트도 읽어 반영한다`() {
        val pid = "p$run-extra"
        val json = EventJson.write(obs(pid, 1).toEvent()).replaceFirst("{", """{"future":"x",""")
        kafka.send(topic, "S1:$pid", json).get()

        val projector = projector()
        projector.start()

        awaitStored(pid, 1)
        projector.stop()
    }

    @Test
    fun `저장소 쓰기가 실패하는 동안은 커밋하지 않고 같은 묶음을 다시 시도해 모두 반영한다`() {
        val pids = (1..5).map { "p$run-r$it" }
        assertThat(publisher().publish(pids.map { obs(it, 1) })).isTrue()
        val failures = AtomicInteger(3)
        val flaky = object : PriceStoreWriter {
            override fun put(observation: Observation): Boolean {
                if (failures.getAndDecrement() > 0) error("redis down")
                return writer.put(observation)
            }
        }

        val projector = projector(flaky)
        projector.start()

        pids.forEach { awaitStored(it, 1) }
        projector.stop()
    }

    @Test
    fun `커밋이 실패해도 반영기는 멈추지 않고 이어서 반영한다`() {
        val real = consumerFactory
        val failing = org.mockito.Mockito.mock(ConsumerFactory::class.java) as ConsumerFactory<String, String>
        org.mockito.Mockito.`when`(failing.createConsumer(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any<java.util.Properties>()))
            .thenAnswer { inv ->
                val c = org.mockito.Mockito.spy(real.createConsumer(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument<java.util.Properties>(3)))
                org.mockito.Mockito.doThrow(RuntimeException("commit failed")).doCallRealMethod().`when`(c).commitSync()
                c
            }
        val first = "p$run-c1"
        val second = "p$run-c2"
        assertThat(publisher().publish(listOf(obs(first, 1)))).isTrue()
        val projector = StoreProjector(failing, writer, clock, meters, topic, groupId, retryIntervalMs = 50)

        projector.start()
        awaitStored(first, 1)
        assertThat(publisher().publish(listOf(obs(second, 1)))).isTrue()

        awaitStored(second, 1)
        assertThat(projector.isRunning).isTrue()
        projector.stop()
    }

    @Test
    fun `복구할 수 없는 소비 오류를 만나면 루프를 끝내고 running을 내린다`() {
        val real = consumerFactory
        val broken = org.mockito.Mockito.mock(ConsumerFactory::class.java) as ConsumerFactory<String, String>
        org.mockito.Mockito.`when`(broken.createConsumer(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any<java.util.Properties>()))
            .thenAnswer { inv ->
                val c = org.mockito.Mockito.spy(real.createConsumer(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument<java.util.Properties>(3)))
                org.mockito.Mockito.doThrow(org.apache.kafka.common.errors.AuthorizationException("denied"))
                    .`when`(c).poll(org.mockito.ArgumentMatchers.any<Duration>())
                c
            }
        val projector = StoreProjector(broken, writer, clock, meters, topic, groupId, retryIntervalMs = 50)

        projector.start()

        await().atMost(Duration.ofSeconds(10)).until { !projector.isRunning }
    }

    @Test
    fun `stop은 스레드가 끝난 뒤에 돌아오고 그 뒤로는 반영하지 않는다`() {
        val puts = AtomicInteger()
        val counting = object : PriceStoreWriter {
            override fun put(observation: Observation): Boolean {
                puts.incrementAndGet()
                return writer.put(observation)
            }
        }
        val projector = projector(counting)
        projector.start()
        assertThat(publisher().publish(listOf(obs("p$run-s1", 1)))).isTrue()
        awaitStored("p$run-s1", 1)

        projector.stop()
        val after = puts.get()
        assertThat(publisher().publish(listOf(obs("p$run-s2", 1)))).isTrue()
        Thread.sleep(1500)

        assertThat(projector.isRunning).isFalse()
        assertThat(puts.get()).isEqualTo(after)
    }

    @Test
    fun `반영기 지표는 반영과 건너뜀을 구분해 세고 지연을 올린다`() {
        val pid = "p$run-metric"
        assertThat(publisher().publish(listOf(obs(pid, 5), obs(pid, 4)))).isTrue()

        val projector = projector()
        projector.start()

        awaitStored(pid, 5)
        await().atMost(Duration.ofSeconds(10)).until {
            meters.counter("metasearchlayer_projector_applied_total", "result", "stale").count() == 1.0
        }
        projector.stop()
        assertThat(meters.counter("metasearchlayer_projector_applied_total", "result", "applied").count()).isEqualTo(1.0)
        assertThat(meters.get("metasearchlayer_projector_lag_ms").gauge().value()).isEqualTo(10_000.0 - 4)
    }
}
