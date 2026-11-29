package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.app.projector.EventJson
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.event.PriceObservedEvent
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.KafkaTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Random
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.exp

class RateEstimatorTest(
    @Autowired private val kafka: KafkaTemplate<String, String>,
    @Autowired private val consumerFactory: ConsumerFactory<String, String>,
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val run = UUID.randomUUID().toString().take(8)
    private val topic = "rate-test-$run"
    private val sid = "S-$run"
    private val meters = SimpleMeterRegistry()
    private val stats: RateStats = RedisRateStats(
        redis, Clock.fixed(Instant.ofEpochMilli(BASE_AT), ZoneOffset.UTC), 50, Duration.ofDays(7),
    )

    private fun send(e: PriceObservedEvent) {
        kafka.send(topic, "${e.supplierId}:${e.propertyId}", EventJson.write(e))
    }

    private fun estimator(s: RateStats = stats, group: String = "rate-test-$run") =
        RateEstimator(consumerFactory, s, meters, topic, group, retryIntervalMs = 50)

    private fun hash(key: String): Map<String, String> = redis.opsForHash<String, String>().entries(key)

    private fun targetHash(supplier: String, pid: String) = hash(RateKeys.target(supplier, pid, RATE_STAY.key))

    private fun skipped(reason: String) = meters.counter("metasearchlayer_rate_estimator_skipped_total", "reason", reason).count()

    private fun awaitSum(supplier: String, n: Int) =
        await().atMost(Duration.ofSeconds(60)).untilAsserted {
            assertThat(hash(RateKeys.supplierSum(supplier))["n"]?.toInt() ?: 0).isEqualTo(n)
        }

    @Test
    fun `P5 지문이 같은 이벤트 둘은 n이 1이고 c가 0이다`() {
        val pid = "p5-$run"
        send(rateEvent(sid, pid, BASE_AT, version = 1))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, version = 7))

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        assertThat(targetHash(sid, pid).getValue("n").toDouble()).isEqualTo(1.0)
        assertThat(targetHash(sid, pid).getValue("c").toDouble()).isEqualTo(0.0)
    }

    @Test
    fun `P6 옵션 금액이 하나 다른 이벤트 둘은 대상과 공급사의 c가 모두 1이다`() {
        val pid = "p6-$run"
        send(rateEvent(sid, pid, BASE_AT))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, total = 100_001))

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        assertThat(targetHash(sid, pid).getValue("c").toDouble()).isEqualTo(1.0)
        assertThat(hash(RateKeys.supplierSum(sid))).containsEntry("c", "1")
    }

    @Test
    fun `P7 AVAILABLE에서 SOLD_OUT으로 바뀌면 c가 1이다`() {
        val pid = "p7-$run"
        send(rateEvent(sid, pid, BASE_AT))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, state = "SOLD_OUT"))

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        assertThat(targetHash(sid, pid).getValue("c").toDouble()).isEqualTo(1.0)
    }

    @Test
    fun `P8 옵션 순서만 다른 이벤트 둘은 c가 0이다`() {
        val pid = "p8-$run"
        val first = rateEvent(sid, pid, BASE_AT).let {
            it.copy(options = it.options + it.options.single().copy(optionId = "o2", totalMinor = 5))
        }
        val second = first.copy(eventId = "x", requestedAtMs = BASE_AT + QUARTER_HOUR_MS, options = first.options.reversed())
        send(first)
        send(second)

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        assertThat(targetHash(sid, pid).getValue("c").toDouble()).isEqualTo(0.0)
    }

    @Test
    fun `P9 CHECKOUT 출처 이벤트는 통계와 마지막 관측을 그대로 두고 지표를 올린다`() {
        val pid = "p9-$run"
        send(rateEvent(sid, pid, BASE_AT))
        send(rateEvent(sid, pid, BASE_AT + 1, total = 5, source = "CHECKOUT"))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS))

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        val h = targetHash(sid, pid)
        assertThat(h.getValue("n").toDouble()).isEqualTo(1.0)
        assertThat(h.getValue("c").toDouble()).isEqualTo(0.0)
        assertThat(h.getValue("f:A")).endsWith("|${BASE_AT + QUARTER_HOUR_MS}")
        assertThat(skipped("checkout")).isEqualTo(1.0)
    }

    @Test
    fun `P10 요금 유형 A와 B가 번갈아 오면 같은 유형끼리만 비교해 n이 2다`() {
        val pid = "p10-$run"
        listOf("A" to 0L, "B" to 1L, "A" to QUARTER_HOUR_MS, "B" to QUARTER_HOUR_MS + 1).forEach { (rt, offset) ->
            send(rateEvent(sid, pid, BASE_AT + offset, rateType = rt))
        }

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 2)
        estimator.stop()

        assertThat(targetHash(sid, pid).getValue("n").toDouble()).isEqualTo(2.0)
        assertThat(targetHash(sid, pid).getValue("c").toDouble()).isEqualTo(0.0)
    }

    @Test
    fun `P11 이벤트 50개를 처리하던 소비자를 25개째에 죽였다가 다시 띄워도 통계가 한 번에 처리한 경우와 같다`() {
        val live = "S-live-$run"
        val reference = "S-ref-$run"
        val events = { s: String ->
            (0 until 5).flatMap { p -> (0 until 10).map { i -> rateEvent(s, "p11-$p-$run", BASE_AT + i * QUARTER_HOUR_MS, total = 100_000L + i / 3) } }
        }
        events(reference).forEach(::send)
        val whole = estimator(group = "rate-ref-$run").also { it.start() }
        awaitSum(reference, 45)
        whole.stop()
        events(live).forEach(::send)

        lateinit var first: RateEstimator
        val seen = AtomicInteger()
        val dying = object : RateStats by stats {
            override fun observe(event: PriceObservedEvent): RateObservation {
                val result = if (event.supplierId == live) stats.observe(event) else RateObservation.Skipped
                if (event.supplierId == live && seen.incrementAndGet() == 25) {
                    Thread { first.stop() }.start()
                    await().atMost(Duration.ofSeconds(5)).until { !first.isRunning }
                }
                return result
            }
        }
        first = estimator(dying, group = "rate-live-$run").also { it.start() }
        await().atMost(Duration.ofSeconds(60)).until { !first.isRunning }
        first.stop()
        estimator(group = "rate-live-$run").also { it.start() }.let { second ->
            awaitSum(live, 45)
            second.stop()
        }

        assertThat(hash(RateKeys.supplierSum(live))).isEqualTo(hash(RateKeys.supplierSum(reference)))
        (0 until 5).forEach { p ->
            assertThat(targetHash(live, "p11-$p-$run")).isEqualTo(targetHash(reference, "p11-$p-$run"))
        }
    }

    @Test
    fun `P13 반영기를 거치지 않아도 소비자는 통계를 쌓는다`() {
        val pid = "p13-$run"
        send(rateEvent(sid, pid, BASE_AT))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS))

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        assertThat(targetHash(sid, pid).getValue("n").toDouble()).isEqualTo(1.0)
    }

    @Test
    fun `P14 rate_sum_add 직전에 쓰기가 실패해 같은 묶음을 다시 처리하면 공급사 통계는 간격 없이 일관되고 대상 통계는 한 번만 센다`() {
        val pid = "p14-$run"
        send(rateEvent(sid, pid, BASE_AT))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, total = 1))
        send(rateEvent(sid, pid, BASE_AT + 2 * QUARTER_HOUR_MS, total = 2))
        val failures = AtomicInteger(1)
        val flaky = object : RateStats by stats {
            override fun addToSupplierSum(supplierId: SupplierId, observation: RateObservation.Interval) {
                if (failures.getAndDecrement() > 0) error("redis down")
                stats.addToSupplierSum(supplierId, observation)
            }
        }

        val estimator = estimator(flaky).also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        val sum = hash(RateKeys.supplierSum(sid))
        assertThat(sum).containsEntry("n", "1").containsEntry("c", "1").containsEntry("t", QUARTER_HOUR_MS.toString())
        assertThat(targetHash(sid, pid).getValue("n").toDouble()).isEqualTo(2.0)
        assertThat(targetHash(sid, pid).getValue("c").toDouble()).isEqualTo(2.0)
    }

    @Test
    fun `깨진 메시지는 건너뛰고 지표를 올린다`() {
        val pid = "bad-$run"
        kafka.send(topic, "x", "{이건 JSON이 아니다")
        kafka.send(topic, "y", EventJson.write(rateEvent(sid, pid, BASE_AT)).replace(RATE_STAY.key, "깨진키"))
        send(rateEvent(sid, pid, BASE_AT))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS))

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        assertThat(skipped("unreadable")).isEqualTo(2.0)
    }

    @Test
    fun `값이 null인 레코드는 unreadable로 세고 넘어가 뒤의 이벤트를 처리한다`() {
        val pid = "null-$run"
        kafka.send(topic, "tombstone", null)
        send(rateEvent(sid, pid, BASE_AT))
        send(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS))

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        estimator.stop()

        assertThat(skipped("unreadable")).isEqualTo(1.0)
    }

    @Test
    fun `같은 이벤트를 다시 받으면 통계가 같고 stale 지표가 오른다`() {
        val pid = "dup-$run"
        val second = rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, total = 1)
        send(rateEvent(sid, pid, BASE_AT))
        send(second)
        send(second)

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 1)
        await().atMost(Duration.ofSeconds(30)).until { skipped("stale") == 1.0 }
        estimator.stop()

        assertThat(hash(RateKeys.supplierSum(sid))).containsEntry("n", "1")
    }

    @Test
    fun `P12 시간당 2인 포아송 변경을 15분 간격 200번 관측한 대상 100개의 평균 Δ_rt는 시간당 2의 10퍼센트 안이다`() {
        val random = Random(7)
        val pChanged = 1 - exp(-2.0 * 0.25)
        val pids = (0 until 100).map { "p12-$it-$run" }
        val totals = LongArray(100) { 100_000 }
        for (i in 0 until 200) {
            pids.forEachIndexed { p, pid ->
                if (random.nextDouble() < pChanged) totals[p]++
                send(rateEvent(sid, pid, BASE_AT + i * QUARTER_HOUR_MS, total = totals[p]))
            }
        }

        val estimator = estimator().also { it.start() }
        awaitSum(sid, 100 * 199)
        estimator.stop()

        val rates = RedisChangeRates(redis, RateMath(1.0, 5.0)) { 1 }
        val perHour = rates.perSecMany(SupplierId(sid), RATE_STAY, pids.map(::PropertyId)).values.map { it * 3600 }
        assertThat(perHour.average()).isBetween(1.8, 2.2)
    }
}
