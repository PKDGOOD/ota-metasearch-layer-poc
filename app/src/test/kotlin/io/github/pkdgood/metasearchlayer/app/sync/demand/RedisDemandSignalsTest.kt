package io.github.pkdgood.metasearchlayer.app.sync.demand

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.sync.MutableClock
import io.github.pkdgood.metasearchlayer.app.sync.RedisSeenStays
import io.github.pkdgood.metasearchlayer.app.sync.properties
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.math.pow

@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class RedisDemandSignalsTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    // 분 경계에 맞춘 시각. 같은 분 안의 신호끼리 상한을 센다.
    private val start = Instant.parse("2027-01-01T00:00:00Z")
    private val clock = MutableClock(start)
    private val meters = SimpleMeterRegistry()
    private val seen = RedisSeenStays(redis, clock)
    private val id = UUID.randomUUID().toString().take(8)
    private val r1 = RegionId("r1-$id")
    private val r2 = RegionId("r2-$id")
    private val s1 = listOf(SupplierId("S1"))
    private val region1 = properties(r1, 4, s1, prefix = "a$id-")
    private val region2 = properties(r2, 1, s1, prefix = "b$id-")
    private val catalog = FakeCatalog(mapOf(r1 to region1, r2 to region2))
    private val opened = mutableListOf<RedisDemandSignals>()

    private fun signals(
        cap: Int = 60,
        template: StringRedisTemplate = redis,
        queueSize: Int = RedisDemandSignals.QUEUE_SIZE,
    ): RedisDemandSignals {
        val props = DemandProperties(
            halfLifeMs = 1_800_000,
            clientCapPerMinute = cap,
            weights = mapOf(DemandChannel.LIST to 1.0, DemandChannel.DETAIL to 2.0, DemandChannel.PARTNER to 0.5),
        )
        return RedisDemandSignals(props, template, clock, seen, catalog, meters, 604_800_000, queueSize)
            .also { opened += it }
    }

    @AfterEach
    fun close() = opened.forEach { it.close() }

    private fun stay(day: Int) = StayQuery(LocalDate.of(2027, 3, day), 2, Occupancy(2, 0))

    private fun pid(property: Int) = region1[property].id

    @Test
    fun `Y14 리스트 한 페이지는 지역과 응답에 실린 숙소마다 가중치를 더하고 조합을 기록한다`() {
        val demand = signals()
        val q = stay(1)

        demand.record(id, DemandChannel.LIST, q, r1, listOf(pid(0), pid(1), pid(2)))
        demand.drain()

        val read = demand.read(q)
        assertThat(read.byRegion).containsEntry(r1, 1.0).hasSize(1)
        assertThat(read.byProperty).containsOnlyKeys(pid(0), pid(1), pid(2))
        assertThat(read.byProperty.values).containsOnly(1.0)
        assertThat(seen.all()).contains(r1 to q)
    }

    @Test
    fun `Y14 빈 페이지도 지역에는 더한다`() {
        val demand = signals()
        val q = stay(2)

        demand.record(id, DemandChannel.LIST, q, r1, emptyList())
        demand.drain()

        val read = demand.read(q)
        assertThat(read.byRegion).containsEntry(r1, 1.0)
        assertThat(read.byProperty).isEmpty()
        assertThat(seen.all()).contains(r1 to q)
    }

    @Test
    fun `Y15 상세 한 번은 그 숙소에만 더하고 숙소의 지역과 조합을 기록한다`() {
        val demand = signals()
        val q = stay(3)

        demand.record(id, DemandChannel.DETAIL, q, null, listOf(pid(1)))
        demand.drain()

        val read = demand.read(q)
        assertThat(read.byProperty).containsEntry(pid(1), 2.0).hasSize(1)
        assertThat(read.byRegion).isEmpty()
        assertThat(seen.all()).contains(r1 to q)
    }

    @Test
    fun `Y16 서버 간 조회는 숙소마다 더하되 조합을 기록하지 않는다`() {
        val demand = signals()
        val q = stay(4)
        val other = region2[0].id

        val seenBefore = seen.all()

        demand.record(id, DemandChannel.PARTNER, q, null, listOf(pid(0), other))
        demand.drain()

        val read = demand.read(q)
        assertThat(read.byProperty).containsEntry(pid(0), 0.5).containsEntry(other, 0.5).hasSize(2)
        assertThat(read.byRegion).isEmpty()
        assertThat(seen.all()).isEqualTo(seenBefore)
    }

    @Test
    fun `Y17 클라이언트별 상한을 넘는 신호는 수요에 반영하지 않고 지표로 센다`() {
        val demand = signals(cap = 3)
        val q = stay(5)

        repeat(5) { demand.record(id, DemandChannel.PARTNER, q, null, listOf(pid(0))) }
        demand.record("other-$id", DemandChannel.PARTNER, q, null, listOf(pid(1)))
        demand.drain()

        assertThat(demand.read(q).byProperty.getValue(pid(0))).isEqualTo(1.5)
        assertThat(demand.read(q).byProperty.getValue(pid(1))).isEqualTo(0.5)
        assertThat(meters.counter("metasearchlayer_demand_signals_dropped_total", "channel", "PARTNER").count())
            .isEqualTo(2.0)

        clock.now = clock.now.plusSeconds(60)
        demand.record(id, DemandChannel.PARTNER, q, null, listOf(pid(0)))
        demand.drain()
        val expected = 1.5 * 2.0.pow(-1.0 / 30) + 0.5
        assertThat(demand.read(q).byProperty.getValue(pid(0))).isCloseTo(expected, within(1e-6))
    }

    @Test
    fun `Y17 상한에 걸린 신호는 조합도 기록하지 않는다`() {
        val demand = signals(cap = 1)
        val q = stay(6)

        demand.record(id, DemandChannel.LIST, q, r1, listOf(pid(0)))
        demand.record(id, DemandChannel.LIST, q, r2, listOf(region2[0].id))
        demand.drain()

        assertThat(seen.all()).contains(r1 to q).doesNotContain(r2 to q)
        assertThat(demand.read(q).byRegion).doesNotContainKey(r2)
    }

    @Test
    fun `Y18 반감기 30분에 0분과 30분에 1씩 더하면 30분에 1점5 60분에 읽으면 0점75`() {
        val demand = signals()
        val q = stay(7)

        demand.record(id, DemandChannel.LIST, q, null, listOf(pid(0)))
        demand.drain()
        clock.now = clock.now.plus(Duration.ofMinutes(30))
        demand.record(id, DemandChannel.LIST, q, null, listOf(pid(0)))
        demand.drain()
        val at30 = demand.read(q).byProperty.getValue(pid(0))
        clock.now = clock.now.plus(Duration.ofMinutes(30))
        val at60 = demand.read(q).byProperty.getValue(pid(0))

        assertThat(at30).isCloseTo(1.5, within(1e-9))
        assertThat(at60).isCloseTo(0.75, within(1e-9))
    }

    @Test
    fun `인스턴스 간 시계가 기준 시각보다 이르면 감쇠 없이 더하고 기준 시각은 그대로 둔다`() {
        val demand = signals()
        val q = stay(8)
        demand.record(id, DemandChannel.LIST, q, null, listOf(pid(0)))
        demand.drain()

        clock.now = start.minusSeconds(10)
        demand.record(id, DemandChannel.LIST, q, null, listOf(pid(0)))
        demand.drain()

        val raw = redis.opsForHash<String, String>().get(RedisDemandSignals.key(q), "p:${pid(0).value}")!!
        assertThat(raw.substringAfter('|')).isEqualTo(start.toEpochMilli().toString())
        clock.now = start
        assertThat(demand.read(q).byProperty.getValue(pid(0))).isCloseTo(2.0, within(1e-9))
    }

    @Test
    fun `키의 TTL은 체크인이 멀면 seen-ttl이다`() {
        val demand = signals()
        val q = stay(9)

        demand.record(id, DemandChannel.LIST, q, r1, listOf(pid(0)))
        demand.drain()

        assertThat(redis.getExpire(RedisDemandSignals.key(q))).isBetween(604_790L, 604_800L)
    }

    @Test
    fun `키의 TTL은 체크인이 가까우면 체크인 다음 날 0시까지다`() {
        val demand = signals()
        val q = StayQuery(LocalDate.of(2027, 1, 2), 1, Occupancy(2, 0))

        demand.record(id, DemandChannel.LIST, q, r1, listOf(pid(0)))
        demand.drain()

        assertThat(redis.getExpire(RedisDemandSignals.key(q))).isBetween(172_790L, 172_800L)
    }

    @Test
    fun `Y19 지역 숙소 4개에 지역 수요 2 숙소 수요 1이면 p1은 1점5 p2는 0점5`() {
        val demand = signals(cap = 100)
        val q = stay(10)

        demand.record(id, DemandChannel.LIST, q, r1, emptyList())
        demand.record("c2-$id", DemandChannel.LIST, q, r1, listOf(pid(0)))
        demand.drain()
        val read = demand.read(q)

        assertThat(read.byRegion.getValue(r1)).isCloseTo(2.0, within(1e-9))
        assertThat(read.demandOf(pid(0), catalog)).isCloseTo(1.5, within(1e-9))
        assertThat(read.demandOf(pid(1), catalog)).isCloseTo(0.5, within(1e-9))
        assertThat(read.demandOf(PropertyId("unknown"), catalog)).isEqualTo(0.0)
    }

    @Test
    fun `Y20 Redis에 닿지 않아도 record는 예외 없이 곧바로 돌아온다`() {
        val factory = LettuceConnectionFactory(RedisStandaloneConfiguration("localhost", 1)).apply { afterPropertiesSet() }
        val broken = StringRedisTemplate(factory).apply { afterPropertiesSet() }
        val demand = signals(template = broken)

        val started = System.nanoTime()
        repeat(100) { demand.record(id, DemandChannel.LIST, stay(11), r1, listOf(pid(0))) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(elapsedMs).isLessThan(200)
        demand.drain()
        factory.destroy()
    }

    @Test
    fun `큐가 차면 신호를 버리고 예외를 던지지 않는다`() {
        val demand = signals(queueSize = 1)

        repeat(1000) { demand.record(id, DemandChannel.LIST, stay(12), r1, listOf(pid(0))) }
        demand.drain()
    }
}
