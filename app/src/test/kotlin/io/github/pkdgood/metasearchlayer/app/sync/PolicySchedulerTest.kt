package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.util.UUID

/** 정책이 정한 갱신 빈도로 마감을 정하는 일정 계산(07 문서 9 ~ 10절, 12절의 Y40, Y43, Y44). */
@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class PolicySchedulerTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private val clock = MutableClock(now)
    private val sid = SupplierId("S-${UUID.randomUUID()}")
    private val region = RegionId("rg-${UUID.randomUUID()}")
    private val gateway = FakeGateway(capabilities(batchSize = 1))
    private val queue = SyncQueue(redis)
    private val budget = FakeBudgetReader()
    private val demand = FakeDemandSignals()
    private val rates = FakeChangeRates()
    private val meters = SimpleMeterRegistry()
    private val p0 = PropertyId("p00000")
    private val p1 = PropertyId("p00001")

    private fun scheduler(
        policy: String,
        store: FakePriceStore = FakePriceStore(),
        seen: SeenStays = FakeSeenStays(listOf(region to STAY)),
        count: Int = 2,
        minPeriodMs: Long = 1,
    ) = UniformScheduler(
        redis, queue, seen, FakeCatalog(mapOf(region to properties(region, count, listOf(sid)))), store, gateway,
        budget, demand, rates, SyncProperties(policy = policy, minPeriodMs = minPeriodMs), clock, "i-1", meters = meters,
    )

    private fun items(stay: StayQuery = STAY) =
        redis.opsForZSet().rangeWithScores(SyncKeys.items(sid, stay.key), 0, -1).orEmpty()
            .associate { PropertyId(it.value!!) to it.score!! }

    private fun cellScore(stay: StayQuery = STAY): Double? = redis.opsForZSet().score(SyncKeys.cells(sid), stay.key)

    private fun demandOf(vararg pairs: Pair<PropertyId, Double>, stay: StayQuery = STAY) {
        demand.byStay = demand.byStay + (stay.key to StayDemand(mapOf(*pairs), emptyMap()))
    }

    @Test
    fun `정책이 정한 빈도의 역수만큼 confirmedAt에서 떨어진 시각이 마감이다`() {
        // R = 0.4/s, demand-only, 수요 3:1이면 ρ = 0.3/s, 0.1/s
        budget.ratePerSec = 0.4
        demandOf(p0 to 3.0, p1 to 1.0)
        val store = FakePriceStore(mapOf(p0 to now, p1 to now))

        scheduler("demand-only", store).runOnce(sid)

        assertThat(items().getValue(p0)).isEqualTo(now.toEpochMilli() + 3333.0)
        assertThat(items().getValue(p1)).isEqualTo(now.toEpochMilli() + 10_000.0)
    }

    @Test
    fun `ρ가 상한을 넘으면 마감 간격은 min-period 이상이다`() {
        budget.ratePerSec = 100.0
        val store = FakePriceStore(mapOf(p0 to now, p1 to now))

        scheduler("uniform", store, minPeriodMs = 10_000).runOnce(sid)

        assertThat(items().getValue(p0)).isEqualTo(now.toEpochMilli() + 10_000.0)
    }

    @Test
    fun `Y40 binary-optimal이 ρ 0을 준 대상은 값이 있으면 오지 않는 마감이고 값이 없으면 지금이다`() {
        budget.ratePerSec = 1.0
        demandOf(p1 to 1.0)
        val withValue = FakePriceStore(mapOf(p0 to now, p1 to now))
        scheduler("binary-optimal", withValue).runOnce(sid)

        assertThat(items().getValue(p0)).isEqualTo(Double.POSITIVE_INFINITY)
        assertThat(items().getValue(p1)).isLessThan(Double.POSITIVE_INFINITY)

        redis.delete(SyncKeys.items(sid, STAY.key))
        redis.delete(SyncKeys.cells(sid))
        scheduler("binary-optimal", FakePriceStore(mapOf(p1 to now))).runOnce(sid)

        assertThat(items().getValue(p0)).isEqualTo(now.toEpochMilli().toDouble())
    }

    @Test
    fun `Y43 모든 숙소의 마감이 오지 않는 조합은 cells 값도 무한대라 워커가 고르지 않는다`() {
        val quiet = StayQuery.parse("2027-02-01:1:2-0")
        budget.ratePerSec = 1.0
        demandOf(p0 to 1.0, stay = STAY)
        val store = FakePriceStore(mapOf(p0 to now, p1 to now))
        val seen = FakeSeenStays(listOf(region to STAY, region to quiet))

        scheduler("demand-only", store, seen).runOnce(sid)

        assertThat(cellScore(quiet)).isEqualTo(Double.POSITIVE_INFINITY)
        assertThat(items(quiet).values).containsOnly(Double.POSITIVE_INFINITY)
        assertThat(queue.dueCell(sid, now.toEpochMilli() + 10L * 365 * 24 * 3600 * 1000)).isEqualTo(STAY.key)
    }

    @Test
    fun `Y44 마지막 조회가 seen-ttl보다 오래된 조합은 seen stays, items, cells에서 사라진다`() {
        val old = StayQuery.parse("2027-02-01:1:2-0")
        val seen = RedisSeenStays(redis, clock)
        clock.now = now.minusSeconds(8 * 24 * 3600)
        seen.touch(region, old)
        val sched = scheduler("uniform", seen = seen)
        sched.runOnce(sid)
        assertThat(items(old)).isNotEmpty()

        clock.now = now
        seen.touch(region, STAY)
        sched.runOnce(sid)

        assertThat(seen.all()).doesNotContain(region to old)
        assertThat(seen.all()).contains(region to STAY)
        assertThat(items(old)).isEmpty()
        assertThat(cellScore(old)).isNull()
        assertThat(items()).isNotEmpty()
    }

    @Test
    fun `마지막 조회가 seen-ttl 안이면 조합을 남긴다`() {
        val seen = RedisSeenStays(redis, clock)
        clock.now = now.minusSeconds(6 * 24 * 3600)
        seen.touch(region, STAY)
        clock.now = now

        scheduler("uniform", seen = seen).runOnce(sid)

        assertThat(seen.all()).contains(region to STAY)
        assertThat(items()).hasSize(2)
    }

    @Test
    fun `지표 sync_targets와 sync_observation_rate는 마지막 일정 계산의 N과 R이다`() {
        budget.ratePerSec = 2.0
        gateway.caps = capabilities(batchSize = 250, rateTypes = listOf("A", "B"))

        scheduler("uniform", count = 5).runOnce(sid)

        assertThat(meters.get("metasearchlayer_sync_targets").tag("sid", sid.value).gauge().value()).isEqualTo(5.0)
        // R = 2 x 250 ÷ 2
        assertThat(meters.get("metasearchlayer_sync_observation_rate").tag("sid", sid.value).gauge().value()).isEqualTo(250.0)
    }

    @Test
    fun `BACKGROUND 몫이 0이면 일정을 계산하지 않는다`() {
        budget.ratePerSec = 0.0

        scheduler("uniform").runOnce(sid)

        assertThat(items()).isEmpty()
    }

    @Test
    fun `Y39 설정의 정책이 다섯 이름 밖이면 설정 객체를 만들 때 실패한다`() {
        assertThatThrownBy { SyncProperties(policy = "unknown") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
