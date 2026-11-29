package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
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
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

class RedisPriceStoreTest(
    @Autowired private val redis: StringRedisTemplate,
    @Autowired private val connectionFactory: RedisConnectionFactory,
) : IntegrationTestBase() {
    private val now = Instant.parse("2027-01-05T12:00:00Z")
    private val writer = RedisPriceStoreWriter(redis, Clock.fixed(now, ZoneOffset.UTC))
    private val store = RedisPriceStore(redis)
    private val s1 = SupplierId("S1")
    private val a = RateType("A")
    private val b = RateType("B")

    /** 테스트끼리 키가 겹치지 않게 숙소 ID를 새로 뽑는다. */
    private val pid = PropertyId("p-${UUID.randomUUID()}")
    private val stay = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0))

    private fun option(n: Int, rateType: RateType, total: Long, version: Long) =
        OptionPrice(RoomTypeId("r01"), OptionId("o0$n"), rateType, total, "KRW", version)

    private fun obs(
        version: Long,
        rateType: RateType = a,
        state: StockState = StockState.AVAILABLE,
        options: List<OptionPrice> = listOf(option(1, rateType, 100_000, version)),
        property: PropertyId = pid,
    ) = Observation(
        s1, property, stay, rateType, state, if (state == StockState.SOLD_OUT) emptyList() else options,
        version, Instant.ofEpochMilli(version * 1000), ObservationSource.SYNC,
    )

    private fun read(rateType: RateType = a) = store.get(pid, stay, listOf(s1))[s1]?.byRateType?.get(rateType)

    @Test
    fun `S1 버전 10을 쓴 뒤 버전 9를 쓰면 건너뛰고 값은 버전 10이다`() {
        writer.put(obs(10, options = listOf(option(1, a, 10_000, 10))))

        val applied = writer.put(obs(9, options = listOf(option(1, a, 9_000, 9))))

        assertThat(applied).isFalse()
        assertThat(read()!!.version).isEqualTo(10)
        assertThat(read()!!.options.single().totalMinor).isEqualTo(10_000)
    }

    @Test
    fun `S1 2의 53제곱을 넘는 버전도 정확히 비교한다`() {
        val high = 9_007_199_254_740_993L
        val low = 9_007_199_254_740_992L
        writer.put(obs(low))

        assertThat(writer.put(obs(high))).isTrue()
        assertThat(writer.put(obs(low))).isFalse()
        assertThat(read()!!.version).isEqualTo(high)
    }

    @Test
    fun `자릿수가 다른 버전은 숫자 크기로 비교한다`() {
        writer.put(obs(100))

        assertThat(writer.put(obs(99))).isFalse()
        assertThat(writer.put(obs(Long.MAX_VALUE))).isTrue()
    }

    @Test
    fun `음수 버전도 부호를 고려해 비교한다`() {
        writer.put(obs(-2))
        assertThat(writer.put(obs(0))).isTrue()

        val other = PropertyId("p-${UUID.randomUUID()}")
        writer.put(obs(-10, property = other))
        assertThat(writer.put(obs(-9, property = other))).isTrue()
        assertThat(writer.put(obs(-10, property = other))).isFalse()

        val same = PropertyId("p-${UUID.randomUUID()}")
        writer.put(obs(-1, property = same))
        assertThat(writer.put(obs(-1, property = same))).isFalse()
    }

    @Test
    fun `옵션을 쓰다 실패하면 상태 버전이 남지 않아 같은 버전의 재시도가 반영된다`() {
        val script = org.springframework.data.redis.core.script.DefaultRedisScript<Long>().apply {
            setLocation(org.springframework.core.io.ClassPathResource("lua/store_put.lua"))
            resultType = Long::class.java
        }
        val key = "obs:{${pid.value}}:S1:${stay.key}"

        // 옵션 둘째의 인자가 모자라 스크립트가 도중에 실패한다
        runCatching { redis.execute(script, listOf(key), "A", "AVAILABLE", "1", "1000", "3600", "o01", "r01", "100", "KRW", "o02") }

        assertThat(redis.opsForHash<String, String>().hasKey(key, "s:A")).isFalse()
        assertThat(writer.put(obs(1))).isTrue()
        assertThat(read()!!.options).hasSize(1)
    }

    @Test
    fun `S2 같은 버전을 두 번 쓰면 두 번째는 건너뛴다`() {
        val first = writer.put(obs(5))
        val second = writer.put(obs(5))

        assertThat(first).isTrue()
        assertThat(second).isFalse()
    }

    @Test
    fun `S11 같은 버전을 더 늦은 requestedAt으로 다시 쓰면 값은 그대로이고 확인 시각만 늦어진다`() {
        val first = obs(5, options = listOf(option(1, a, 10_000, 5), option(2, a, 20_000, 5)))
        writer.put(first)

        val applied = writer.put(first.copy(options = listOf(option(1, a, 99_000, 5)), requestedAt = Instant.ofEpochMilli(9_000)))

        assertThat(applied).isFalse()
        val stayOfRate = read()!!
        assertThat(stayOfRate.requestedAt).isEqualTo(Instant.ofEpochMilli(9_000))
        assertThat(stayOfRate.version).isEqualTo(5)
        assertThat(stayOfRate.options.map { it.totalMinor }).containsExactlyInAnyOrder(10_000L, 20_000L)
    }

    @Test
    fun `S12 같은 버전을 더 이른 requestedAt으로 쓰면 아무것도 바뀌지 않는다`() {
        writer.put(obs(5))
        redis.expire("obs:{${pid.value}}:S1:${stay.key}", java.time.Duration.ofSeconds(10))

        val applied = writer.put(obs(5).copy(requestedAt = Instant.ofEpochMilli(1_000)))

        assertThat(applied).isFalse()
        assertThat(read()!!.requestedAt).isEqualTo(Instant.ofEpochMilli(5_000))
        assertThat(ttlOf()).isBetween(1L, 10L)
    }

    @Test
    fun `S11 더 낮은 버전은 확인 시각을 늦추지 않는다`() {
        writer.put(obs(5))

        writer.put(obs(4).copy(requestedAt = Instant.ofEpochMilli(99_000)))

        assertThat(read()!!.requestedAt).isEqualTo(Instant.ofEpochMilli(5_000))
    }

    @Test
    fun `S3 옵션 3개를 쓴 뒤 더 높은 버전으로 옵션 1개를 쓰면 1개만 남는다`() {
        writer.put(obs(1, options = (1..3).map { option(it, a, 100_000L * it, 1) }))

        writer.put(obs(2, options = listOf(option(2, a, 120_000, 2))))

        assertThat(read()!!.options.map { it.optionId.value }).containsExactly("o02")
    }

    @Test
    fun `S4 요금 유형 A를 쓴 뒤 B를 쓰면 둘 다 남는다`() {
        writer.put(obs(1, rateType = a))
        writer.put(obs(1, rateType = b, options = listOf(option(1, b, 90_000, 1))))

        val stayOfSupplier = store.get(pid, stay, listOf(s1))[s1]!!

        assertThat(stayOfSupplier.byRateType.keys).containsExactlyInAnyOrder(a, b)
        assertThat(stayOfSupplier.cheapest!!.totalMinor).isEqualTo(90_000)
    }

    @Test
    fun `S5 AVAILABLE를 쓴 뒤 더 높은 버전으로 SOLD_OUT을 쓰면 품절이고 옵션이 없다`() {
        writer.put(obs(1))

        writer.put(obs(2, state = StockState.SOLD_OUT))

        assertThat(read()!!.state).isEqualTo(StockState.SOLD_OUT)
        assertThat(read()!!.options).isEmpty()
        assertThat(store.get(pid, stay, listOf(s1))[s1]!!.available).isFalse()
    }

    @Test
    fun `S6 숙소 200개를 getMany로 읽어도 Redis 연결 사용은 한 번이다`() {
        val pids = (1..200).map { PropertyId("p-${UUID.randomUUID()}") }
        pids.forEach { writer.put(obs(1, property = it)) }
        val spy = Mockito.spy(connectionFactory)
        val counted = RedisPriceStore(StringRedisTemplate(spy))

        val result = counted.getMany(pids, stay) { listOf(s1) }

        assertThat(result).hasSize(200)
        assertThat(result.values).allSatisfy { assertThat(it[s1]!!.available).isTrue() }
        Mockito.verify(spy, Mockito.times(1)).connection
    }

    @Test
    fun `값이 없는 공급사는 맵에 없고 숙소 키는 남는다`() {
        writer.put(obs(1))

        val result = store.getMany(listOf(pid), stay) { listOf(s1, SupplierId("S2")) }

        assertThat(result[pid]!!.keys).containsExactly(s1)
        assertThat(store.get(PropertyId("none-${UUID.randomUUID()}"), stay, listOf(s1))).isEmpty()
    }

    private fun ttlOf(stay: StayQuery = this.stay) = redis.getExpire("obs:{${pid.value}}:S1:${stay.key}")

    @Test
    fun `S7 체크인이 가까우면 TTL은 체크인 다음 날 0시까지다`() {
        writer.put(obs(1))

        // 체크인 2027-01-10, 만료 2027-01-11 00:00Z - 2027-01-05 12:00Z = 5.5일
        assertThat(ttlOf()).isBetween(475_195L, 475_200L)
    }

    @Test
    fun `S8 체크인이 멀면 TTL은 미사용 7일이다`() {
        val far = StayQuery(LocalDate.parse("2027-03-01"), 2, Occupancy(2, 0))

        writer.put(obs(1).copy(stay = far))

        assertThat(ttlOf(far)).isBetween(604_795L, 604_800L)
    }

    @Test
    fun `S9 쓴 뒤 다시 쓰지 않으면 idle TTL 이하이고 더 높은 버전으로 다시 쓰면 idle TTL로 늘어난다`() {
        val short = RedisPriceStoreWriter(redis, Clock.fixed(now, ZoneOffset.UTC), StoreProperties(idleTtlMs = 60_000))
        short.put(obs(1))
        assertThat(ttlOf()).isBetween(1L, 60L)

        redis.expire("obs:{${pid.value}}:S1:${stay.key}", java.time.Duration.ofSeconds(10))
        short.put(obs(2))

        assertThat(ttlOf()).isBetween(55L, 60L)
    }

    @Test
    fun `S10 더 낮은 버전을 써서 건너뛰면 TTL이 늘어나지 않는다`() {
        val short = RedisPriceStoreWriter(redis, Clock.fixed(now, ZoneOffset.UTC), StoreProperties(idleTtlMs = 60_000))
        short.put(obs(5))
        redis.expire("obs:{${pid.value}}:S1:${stay.key}", java.time.Duration.ofSeconds(10))

        val applied = short.put(obs(4))

        assertThat(applied).isFalse()
        assertThat(ttlOf()).isBetween(1L, 10L)
    }

    @Test
    fun `이미 지난 조합도 TTL 1초로 쓴다`() {
        val past = StayQuery(LocalDate.parse("2020-01-10"), 1, Occupancy(2, 0))

        writer.put(obs(1).copy(stay = past))

        assertThat(redis.getExpire("obs:{${pid.value}}:S1:${past.key}")).isBetween(0L, 1L)
    }
}
