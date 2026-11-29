package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.event.OptionPayload
import io.github.pkdgood.metasearchlayer.core.event.PriceObservedEvent
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

const val BASE_AT = 1_800_000_000_000L
const val QUARTER_HOUR_MS = 900_000L

val RATE_STAY = StayQuery(LocalDate.parse("2099-01-10"), 2, Occupancy(2, 0))

fun rateEvent(
    sid: String,
    pid: String,
    at: Long,
    total: Long = 100_000,
    rateType: String = "A",
    state: String = "AVAILABLE",
    source: String = "SYNC",
    stay: StayQuery = RATE_STAY,
    version: Long = at,
) = PriceObservedEvent(
    UUID.randomUUID().toString(), sid, pid, stay.key, rateType, state,
    if (state == "SOLD_OUT") emptyList() else listOf(OptionPayload("r1", "o1", total, "KRW", version)),
    version, at, source,
)

class RedisRateStatsTest(
    @Autowired private val redis: StringRedisTemplate,
    @Autowired private val connectionFactory: RedisConnectionFactory,
) : IntegrationTestBase() {
    private val run = UUID.randomUUID().toString().take(8)
    private val sid = "S-$run"
    private val pid = "p-$run"
    private val supplier = SupplierId(sid)
    private val now = Instant.parse("2027-01-05T12:00:00Z")
    private val stats = RedisRateStats(redis, Clock.fixed(Instant.ofEpochMilli(BASE_AT), ZoneOffset.UTC), 50, Duration.ofDays(7))
    private val targetKey = RateKeys.target(supplier, PropertyId(pid), RATE_STAY)
    private val sumKey = RateKeys.supplierSum(supplier)

    private fun hash(key: String): Map<String, String> =
        redis.opsForHash<String, String>().entries(key)

    @Test
    fun `Y25 첫 관측은 1, 같은 지문은 changed 0, 다른 지문은 changed 1로 간격을 센다`() {
        val first = stats.observe(rateEvent(sid, pid, BASE_AT))
        val same = stats.observe(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS))
        val changed = stats.observe(rateEvent(sid, pid, BASE_AT + 2 * QUARTER_HOUR_MS, total = 120_000))

        assertThat(first).isEqualTo(RateObservation.First)
        assertThat(same).isEqualTo(RateObservation.Interval(false, QUARTER_HOUR_MS))
        assertThat(changed).isEqualTo(RateObservation.Interval(true, QUARTER_HOUR_MS))
        val h = hash(targetKey)
        assertThat(h.getValue("n").toDouble()).isEqualTo(2.0)
        assertThat(h.getValue("c").toDouble()).isEqualTo(1.0)
        assertThat(h.getValue("t").toDouble()).isEqualTo(2.0 * QUARTER_HOUR_MS)
    }

    @Test
    fun `Y26 같거나 이른 requestedAtMs는 건너뛰고 통계와 마지막 관측은 그대로다`() {
        stats.observe(rateEvent(sid, pid, BASE_AT))
        stats.observe(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, total = 1))
        val before = hash(targetKey)

        val same = stats.observe(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, total = 2))
        val earlier = stats.observe(rateEvent(sid, pid, BASE_AT, total = 3))

        assertThat(same).isEqualTo(RateObservation.Skipped)
        assertThat(earlier).isEqualTo(RateObservation.Skipped)
        assertThat(hash(targetKey)).isEqualTo(before)
    }

    @Test
    fun `Y27 max-intervals 50에서 51번째 간격은 n이 50이 되고 c와 t도 같은 비율로 줄어든다`() {
        stats.observe(rateEvent(sid, pid, BASE_AT))
        (1..50).forEach { stats.observe(rateEvent(sid, pid, BASE_AT + it * QUARTER_HOUR_MS, total = 100_000L + it)) }
        val h50 = hash(targetKey)
        assertThat(h50.getValue("n").toDouble()).isEqualTo(50.0)

        stats.observe(rateEvent(sid, pid, BASE_AT + 51 * QUARTER_HOUR_MS, total = 200_000))

        val h = hash(targetKey)
        assertThat(h.getValue("n").toDouble()).isCloseTo(50.0, within(1e-9))
        assertThat(h.getValue("c").toDouble()).isCloseTo(51.0 * 50 / 51, within(1e-9))
        assertThat(h.getValue("t").toDouble()).isCloseTo(51.0 * QUARTER_HOUR_MS * 50 / 51, within(1e-3))
    }

    @Test
    fun `요금 유형마다 마지막 관측을 따로 두고 간격은 한 통계에 모은다`() {
        stats.observe(rateEvent(sid, pid, BASE_AT, rateType = "A"))
        stats.observe(rateEvent(sid, pid, BASE_AT + 1, rateType = "B"))

        val a = stats.observe(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS, rateType = "A"))
        val b = stats.observe(rateEvent(sid, pid, BASE_AT + QUARTER_HOUR_MS + 1, rateType = "B"))

        assertThat(a).isEqualTo(RateObservation.Interval(false, QUARTER_HOUR_MS))
        assertThat(b).isEqualTo(RateObservation.Interval(false, QUARTER_HOUR_MS))
        assertThat(hash(targetKey).getValue("n").toDouble()).isEqualTo(2.0)
    }

    @Test
    fun `Y50 rate_sum_add는 n c t를 함께 올린다`() {
        stats.addToSupplierSum(supplier, RateObservation.Interval(true, 1000))
        stats.addToSupplierSum(supplier, RateObservation.Interval(false, 500))

        assertThat(hash(sumKey)).containsEntry("n", "2").containsEntry("c", "1").containsEntry("t", "1500")
    }

    @Test
    fun `TTL은 체크인 다음 날 0시와 seen-ttl 중 이른 쪽이다`() {
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val short = RedisRateStats(redis, clock, 50, Duration.ofDays(7))
        val near = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0))
        val far = StayQuery(LocalDate.parse("2027-03-01"), 2, Occupancy(2, 0))
        val capped = RedisRateStats(redis, clock, 50, Duration.ofSeconds(60))

        short.observe(rateEvent(sid, "near-$run", BASE_AT, stay = near))
        short.observe(rateEvent(sid, "far-$run", BASE_AT, stay = far))
        capped.observe(rateEvent(sid, "capped-$run", BASE_AT, stay = far))

        val nearTtl = redis.getExpire(RateKeys.target(sid, "near-$run", near.key))
        val farTtl = redis.getExpire(RateKeys.target(sid, "far-$run", far.key))
        val cappedTtl = redis.getExpire(RateKeys.target(sid, "capped-$run", far.key))
        assertThat(nearTtl).isBetween(5 * 86400L + 43000, 5 * 86400L + 43200)
        assertThat(farTtl).isBetween(7 * 86400L - 5, 7 * 86400L)
        assertThat(cappedTtl).isBetween(55L, 60L)
    }

    @Test
    fun `Y28 숙소 200개의 perSecMany는 Redis 연결 사용이 한 번이다`() {
        val pids = (1..200).map { PropertyId("m$it-$run") }
        pids.forEach { stats.observe(rateEvent(sid, it.value, BASE_AT)) }
        val spy = Mockito.spy(connectionFactory)
        val rates = RedisChangeRates(StringRedisTemplate(spy), RateMath(1.0, 5.0)) { 2 }

        val result = rates.perSecMany(supplier, RATE_STAY, pids)

        assertThat(result).hasSize(200)
        Mockito.verify(spy, Mockito.times(1)).connection
    }

    @Test
    fun `통계가 없는 대상은 요금 유형 수 곱하기 initial-per-hour이고 항상 0보다 크다`() {
        val rates = RedisChangeRates(redis, RateMath(1.0, 5.0)) { 2 }

        val perSec = rates.perSec(supplier, PropertyId("none-$run"), RATE_STAY)

        assertThat(perSec * 3600).isCloseTo(2.0, within(1e-9))
    }

    @Test
    fun `통계가 쌓인 대상은 대상 통계와 공급사 통계로 Δ를 구한다`() {
        val math = RateMath(1.0, 5.0)
        val rates = RedisChangeRates(redis, math) { 2 }
        stats.observe(rateEvent(sid, pid, BASE_AT))
        (1..10).forEach {
            val result = stats.observe(rateEvent(sid, pid, BASE_AT + it * QUARTER_HOUR_MS, total = if (it <= 4) 100_000L + it else 100_004L))
            stats.addToSupplierSum(supplier, result as RateObservation.Interval)
        }

        val perSec = rates.perSec(supplier, PropertyId(pid), RATE_STAY)

        val deltaS = math.supplier(10.0, 4.0, 10.0 * QUARTER_HOUR_MS)
        assertThat(perSec).isCloseTo(2 * math.shrunk(10.0, 4.0, 10.0 * QUARTER_HOUR_MS, deltaS), within(1e-12))
    }
}
