package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.slf4j.LoggerFactory
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class MutableClock(var now: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
}

@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class UniformSchedulerTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private val clock = MutableClock(now)
    private val sid = SupplierId("S-${UUID.randomUUID()}")
    private val region = RegionId("rg-${UUID.randomUUID()}")
    private val gateway = FakeGateway()
    private val queue = SyncQueue(redis)
    private val budget = FakeBudgetReader()

    private fun scheduler(
        seen: SeenStays = FakeSeenStays(listOf(region to STAY)),
        propertyCount: Int = 600,
        store: FakePriceStore = FakePriceStore(),
        props: SyncProperties = SyncProperties(),
        instanceId: String = "i-1",
        scorerTtl: Duration = UniformScheduler.SCORER_TTL,
        catalog: FakeCatalog = FakeCatalog(mapOf(region to properties(region, propertyCount, listOf(sid)))),
    ) = UniformScheduler(
        redis, queue, seen, catalog, store, gateway, budget, FakeDemandSignals(), FakeChangeRates(), props, clock, instanceId, scorerTtl,
    )

    private fun items(stay: StayQuery = STAY) =
        redis.opsForZSet().rangeWithScores(SyncKeys.items(sid, stay.key), 0, -1).orEmpty()
            .associate { PropertyId(it.value!!) to it.score!!.toLong() }

    private fun cellScore(stay: StayQuery = STAY) = redis.opsForZSet().score(SyncKeys.cells(sid), stay.key)?.toLong()

    @Test
    fun `Y1 저장소가 비어 있으면 조합의 숙소 전부가 지금 마감으로 items에 들어간다`() {
        scheduler().runOnce(sid)

        val items = items()
        assertThat(items).hasSize(600)
        assertThat(items.values).containsOnly(now.toEpochMilli())
        assertThat(cellScore()).isEqualTo(now.toEpochMilli())
    }

    @Test
    fun `조회되지 않은 조합과 이 공급사가 팔지 않는 숙소는 대상이 아니다`() {
        val other = StayQuery.parse("2027-02-01:1:2-0")
        val otherSid = SupplierId("S-other")
        val catalog = FakeCatalog(
            mapOf(region to properties(region, 3, listOf(sid), "a") + properties(region, 2, listOf(otherSid), "b")),
        )

        scheduler(catalog = catalog).runOnce(sid)

        assertThat(items().keys.map { it.value }).containsExactlyInAnyOrder("a00000", "a00001", "a00002")
        assertThat(items(other)).isEmpty()
        assertThat(cellScore(other)).isNull()
    }

    @Test
    fun `Y10 저장소에 값이 있으면 마감은 confirmedAt에 period를 더한 시각이다`() {
        val confirmed = now.minusSeconds(10)
        val store = FakePriceStore(mapOf(PropertyId("p00000") to confirmed))
        val props = SyncProperties(minPeriodMs = 60_000)

        scheduler(propertyCount = 2, store = store, props = props).runOnce(sid)

        assertThat(items()).containsEntry(PropertyId("p00000"), confirmed.toEpochMilli() + 60_000)
        assertThat(items()).containsEntry(PropertyId("p00001"), now.toEpochMilli())
        assertThat(cellScore()).isEqualTo(now.toEpochMilli())
    }

    @Test
    fun `period는 대상 수를 초당 관측 수로 나눈 값이다`() {
        // BACKGROUND 몫이 초당 1, 묶음 1, 유형 1이면 R은 초당 1이다
        gateway.caps = capabilities(batchSize = 1)
        budget.ratePerSec = 1.0
        val confirmed = now.minusSeconds(1000)
        val store = FakePriceStore(mapOf(PropertyId("p00000") to confirmed))
        val props = SyncProperties(minPeriodMs = 1000)

        scheduler(propertyCount = 300, store = store, props = props).runOnce(sid)

        assertThat(items()).containsEntry(PropertyId("p00000"), confirmed.toEpochMilli() + 300_000)
    }

    @Test
    fun `Y12 묶음 채우기를 끄면 R은 켬일 때의 묶음 크기 분의 1이다`() {
        gateway.caps = capabilities(batchSize = 250)
        budget.ratePerSec = 1.0
        val confirmed = now.minusSeconds(100_000)
        val store = FakePriceStore(mapOf(PropertyId("p00000") to confirmed))
        val on = SyncProperties(packing = true, minPeriodMs = 1)
        val off = on.copy(packing = false)

        scheduler(propertyCount = 500, store = store, props = on).runOnce(sid)
        val periodOn = items().getValue(PropertyId("p00000")) - confirmed.toEpochMilli()
        redis.delete(SyncKeys.items(sid, STAY.key))
        scheduler(propertyCount = 500, store = store, props = off).runOnce(sid)
        val periodOff = items().getValue(PropertyId("p00000")) - confirmed.toEpochMilli()

        // 켬: R = 1 x 250 = 250/s, period 2s. 끔: R = 1/s, period 500s
        assertThat(periodOn).isEqualTo(2_000)
        assertThat(periodOff).isEqualTo(500_000)
        assertThat(periodOff).isEqualTo(periodOn * 250)
    }

    @Test
    fun `Y41 새 마감이 더 늦으면 늦은 마감으로 덮는다`() {
        val props = SyncProperties(minPeriodMs = 60_000)
        val first = FakePriceStore(mapOf(PropertyId("p00000") to now.minusSeconds(100)))
        scheduler(propertyCount = 1, store = first, props = props).runOnce(sid)
        val before = items().getValue(PropertyId("p00000"))

        val later = FakePriceStore(mapOf(PropertyId("p00000") to now))
        scheduler(propertyCount = 1, store = later, props = props).runOnce(sid)

        assertThat(before).isEqualTo(now.minusSeconds(40).toEpochMilli())
        assertThat(items().getValue(PropertyId("p00000"))).isEqualTo(now.plusSeconds(60).toEpochMilli())
        assertThat(cellScore()).isEqualTo(now.plusSeconds(60).toEpochMilli())
    }

    @Test
    fun `Y42 기존 마감이 지금 더하기 retry-delay보다 멀면 더 이른 새 마감으로 앞당긴다`() {
        val first = FakePriceStore(mapOf(PropertyId("p00000") to now))
        scheduler(propertyCount = 1, store = first, props = SyncProperties(minPeriodMs = 3_600_000)).runOnce(sid)
        val before = items().getValue(PropertyId("p00000"))

        scheduler(propertyCount = 1, store = first, props = SyncProperties(minPeriodMs = 60_000)).runOnce(sid)

        assertThat(before).isEqualTo(now.plusSeconds(3600).toEpochMilli())
        assertThat(items().getValue(PropertyId("p00000"))).isEqualTo(now.plusSeconds(60).toEpochMilli())
        assertThat(cellScore()).isEqualTo(now.plusSeconds(60).toEpochMilli())
    }

    @Test
    fun `Y13 되돌리기로 넣은 재시도 마감은 직후의 일정 계산이 앞당기지 않는다`() {
        val props = SyncProperties(retryDelayMs = 5000)
        val retryAt = now.toEpochMilli() + props.retryDelayMs
        queue.requeue(sid, STAY.key, listOf(PropertyId("p00000")), retryAt)

        scheduler(propertyCount = 3, props = props).runOnce(sid)

        assertThat(items().getValue(PropertyId("p00000"))).isEqualTo(retryAt)
        assertThat(items().getValue(PropertyId("p00001"))).isEqualTo(now.toEpochMilli())
    }

    @Test
    fun `Y9 담당 인스턴스가 사라지면 TTL 뒤 다른 인스턴스가 담당을 잡고 계산한다`() {
        val a = scheduler(instanceId = "a")
        val b = scheduler(instanceId = "b")
        assertThat(a.runOnce(sid)).isTrue()
        assertThat(b.runOnce(sid)).isFalse()
        redis.delete(SyncKeys.items(sid, STAY.key))

        redis.expire(SyncKeys.scorer(sid), Duration.ofMillis(100))

        await().atMost(Duration.ofSeconds(3)).until { b.runOnce(sid) }
        assertThat(items()).hasSize(600)
        assertThat(a.runOnce(sid)).isFalse()
    }

    @Test
    fun `담당 인스턴스는 계산할 때마다 TTL을 늘린다`() {
        val a = scheduler(instanceId = "a", scorerTtl = Duration.ofSeconds(30))
        a.runOnce(sid)
        redis.expire(SyncKeys.scorer(sid), Duration.ofSeconds(2))

        a.runOnce(sid)

        assertThat(redis.getExpire(SyncKeys.scorer(sid))).isGreaterThan(20)
    }

    @Test
    fun `다른 인스턴스가 scorer를 잡은 뒤에는 연장이 실패하고 남의 TTL을 늘리지 않는다`() {
        val a = scheduler(instanceId = "a", scorerTtl = Duration.ofSeconds(30))
        a.runOnce(sid)
        redis.opsForValue().set(SyncKeys.scorer(sid), "b", Duration.ofSeconds(2))
        redis.delete(SyncKeys.items(sid, STAY.key))
        redis.delete(SyncKeys.cells(sid))

        val ran = a.runOnce(sid)

        assertThat(ran).isFalse()
        assertThat(redis.opsForValue().get(SyncKeys.scorer(sid))).isEqualTo("b")
        assertThat(redis.getExpire(SyncKeys.scorer(sid))).isLessThanOrEqualTo(2)
        assertThat(items()).isEmpty()
    }

    @Test
    fun `Y11체크인이 지난 조합은 seen stays, items, cells에서 사라진다`() {
        val seen = RedisSeenStays(redis, clock)
        val soon = StayQuery.parse("2027-01-05:1:2-0")
        seen.touch(region, soon)
        seen.touch(region, STAY)
        val sched = scheduler(seen = seen, propertyCount = 3)
        sched.runOnce(sid)
        assertThat(items(soon)).hasSize(3)

        clock.now = Instant.parse("2027-01-06T00:00:00Z")
        sched.runOnce(sid)

        assertThat(seen.all()).doesNotContain(region to soon)
        assertThat(seen.all()).contains(region to STAY)
        assertThat(items(soon)).isEmpty()
        assertThat(cellScore(soon)).isNull()
        assertThat(items()).hasSize(3)
    }

    @Test
    fun `체크인이 오늘인 조합은 아직 대상이다`() {
        clock.now = Instant.parse("2027-01-10T12:00:00Z")

        scheduler(propertyCount = 2).runOnce(sid)

        assertThat(items()).hasSize(2)
    }

    private fun meteredScheduler(instanceId: String, meters: SimpleMeterRegistry) = UniformScheduler(
        redis, queue, FakeSeenStays(listOf(region to STAY)), FakeCatalog(mapOf(region to properties(region, 3, listOf(sid)))),
        FakePriceStore(), gateway, budget, FakeDemandSignals(), FakeChangeRates(), SyncProperties(), clock, instanceId,
        meters = meters,
    )

    private fun held(meters: SimpleMeterRegistry) = meters.get("metasearchlayer_sync_scorer_held").tag("sid", sid.value).gauge().value()

    private fun scheduleGaugeCount(meters: SimpleMeterRegistry) =
        listOf("metasearchlayer_sync_targets", "metasearchlayer_sync_observation_rate")
            .count { meters.find(it).tag("sid", sid.value).gauge() != null }

    @Test
    fun `RP1 인스턴스 둘이 같은 Redis로 runOnce하면 하나만 true이고 scorer_held는 한쪽 1 다른 쪽 0이다`() {
        val metersA = SimpleMeterRegistry()
        val metersB = SimpleMeterRegistry()
        val a = meteredScheduler("i-a", metersA)
        val b = meteredScheduler("i-b", metersB)

        val results = listOf(a.runOnce(sid), b.runOnce(sid))

        assertThat(results).containsExactlyInAnyOrder(true, false)
        assertThat(listOf(held(metersA), held(metersB))).containsExactlyInAnyOrder(1.0, 0.0)
        assertThat(held(metersA)).isEqualTo(if (results[0]) 1.0 else 0.0)
    }

    @Test
    fun `RP2 담당이 키를 잃고 다른 쪽이 잡으면 예전 담당은 held 0이 되고 일정 게이지 시리즈가 사라진다`() {
        val metersA = SimpleMeterRegistry()
        val metersB = SimpleMeterRegistry()
        val a = meteredScheduler("i-a", metersA)
        val b = meteredScheduler("i-b", metersB)
        assertThat(a.runOnce(sid)).isTrue()
        assertThat(b.runOnce(sid)).isFalse()
        assertThat(scheduleGaugeCount(metersA)).isEqualTo(2)

        redis.delete(SyncKeys.scorer(sid))
        assertThat(b.runOnce(sid)).isTrue()
        assertThat(a.runOnce(sid)).isFalse()

        assertThat(held(metersA)).isEqualTo(0.0)
        assertThat(held(metersB)).isEqualTo(1.0)
        assertThat(scheduleGaugeCount(metersA)).isZero()
        assertThat(scheduleGaugeCount(metersB)).isEqualTo(2)
    }

    @Test
    fun `담당이었다가 되찾으면 일정 게이지가 다시 만들어진다`() {
        val meters = SimpleMeterRegistry()
        val a = meteredScheduler("i-a", meters)
        val b = meteredScheduler("i-b", SimpleMeterRegistry())
        a.runOnce(sid)
        redis.delete(SyncKeys.scorer(sid))
        b.runOnce(sid)
        a.runOnce(sid)
        assertThat(scheduleGaugeCount(meters)).isZero()

        redis.delete(SyncKeys.scorer(sid))
        assertThat(a.runOnce(sid)).isTrue()

        assertThat(held(meters)).isEqualTo(1.0)
        assertThat(scheduleGaugeCount(meters)).isEqualTo(2)
    }

    @Test
    fun `일정 계산이 scorer TTL의 절반보다 길면 경고 로그를 남긴다`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val logger = LoggerFactory.getLogger(UniformScheduler::class.java) as Logger
        logger.addAppender(appender)
        try {
            val slowStore = object : PriceStore by FakePriceStore() {
                override fun getMany(
                    propertyIds: List<PropertyId>,
                    stay: StayQuery,
                    suppliersOf: (PropertyId) -> List<SupplierId>,
                ): Map<PropertyId, Map<SupplierId, SupplierStay>> {
                    Thread.sleep(60)
                    return emptyMap()
                }
            }
            UniformScheduler(
                redis, queue, FakeSeenStays(listOf(region to STAY)), FakeCatalog(mapOf(region to properties(region, 3, listOf(sid)))),
                slowStore, gateway, budget, FakeDemandSignals(), FakeChangeRates(), SyncProperties(), clock, "i-slow",
                scorerTtl = Duration.ofMillis(100),
            ).runOnce(sid)
        } finally {
            logger.detachAppender(appender)
        }

        assertThat(appender.list.map { it.formattedMessage }).anyMatch { it.startsWith("[sync] 일정 계산이 김: sid=${sid.value} ms=") }
    }

    /** getMany가 불릴 때마다 [onGetMany]를 부르는 저장소. 계산 한 번을 길게 만든다 */
    private fun slowStore(onGetMany: (StayQuery) -> Unit) = object : PriceStore by FakePriceStore() {
        override fun getMany(
            propertyIds: List<PropertyId>,
            stay: StayQuery,
            suppliersOf: (PropertyId) -> List<SupplierId>,
        ): Map<PropertyId, Map<SupplierId, SupplierStay>> {
            onGetMany(stay)
            return emptyMap()
        }
    }

    private fun leasedScheduler(instanceId: String, store: PriceStore, meters: SimpleMeterRegistry, stays: List<StayQuery> = listOf(STAY)) =
        UniformScheduler(
            redis, queue, FakeSeenStays(stays.map { region to it }), FakeCatalog(mapOf(region to properties(region, 3, listOf(sid)))),
            store, gateway, budget, FakeDemandSignals(), FakeChangeRates(), SyncProperties(), clock, instanceId,
            scorerTtl = Duration.ofMillis(300), meters = meters,
        )

    @Test
    fun `RP12 계산이 TTL보다 길어도 담당은 임대를 늘려 다른 인스턴스가 끼어들지 못한다`() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val a = leasedScheduler("i-a", slowStore { entered.countDown(); Thread.sleep(1200) }, SimpleMeterRegistry())
        val b = leasedScheduler("i-b", FakePriceStore(), SimpleMeterRegistry())
        val resultA = java.util.concurrent.CompletableFuture.supplyAsync { a.runOnce(sid) }
        assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue()

        Thread.sleep(600) // TTL(300ms)의 두 배가 지나도록 기다린다
        val resultB = b.runOnce(sid)

        assertThat(resultB).isFalse()
        assertThat(resultA.get(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
        assertThat(redis.opsForValue().get(SyncKeys.scorer(sid))).isEqualTo("i-a")
    }

    @Test
    fun `RP13 계산 도중 임대를 잃으면 남은 조합을 쓰지 않고 false와 held 0이다`() {
        val second = StayQuery.parse("2027-01-20:2:2-0")
        val meters = SimpleMeterRegistry()
        val a = leasedScheduler(
            "i-a",
            slowStore { stay ->
                if (stay == STAY) {
                    redis.opsForValue().set(SyncKeys.scorer(sid), "i-other", Duration.ofSeconds(10))
                    Thread.sleep(500) // 연장(100ms마다)이 실패를 알아챌 시간
                }
            },
            meters,
            stays = listOf(STAY, second),
        )

        val result = a.runOnce(sid)

        assertThat(result).isFalse()
        assertThat(held(meters)).isEqualTo(0.0)
        assertThat(scheduleGaugeCount(meters)).isZero()
        assertThat(items(second)).isEmpty()
        assertThat(redis.opsForValue().get(SyncKeys.scorer(sid))).isEqualTo("i-other")
    }
}
