package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.util.UUID

@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class RedisSeenStaysTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val clock = MutableClock(Instant.parse("2027-01-01T00:00:00Z"))
    private val seen = RedisSeenStays(redis, clock)
    private val region = RegionId("rg-${UUID.randomUUID()}")
    private val member = RedisSeenStays.member(region, STAY)

    @Test
    fun `touch한 조합을 all이 돌려준다`() {
        seen.touch(region, STAY)

        assertThat(seen.all()).contains(region to STAY)
        assertThat(redis.opsForZSet().score(RedisSeenStays.KEY, member)).isEqualTo(clock.millis().toDouble())
    }

    @Test
    fun `같은 값은 1초 안에 다시 쓰지 않고 1초가 지나면 시각을 갱신한다`() {
        seen.touch(region, STAY)
        val first = redis.opsForZSet().score(RedisSeenStays.KEY, member)

        clock.now = clock.now.plusMillis(999)
        seen.touch(region, STAY)
        val within = redis.opsForZSet().score(RedisSeenStays.KEY, member)
        clock.now = clock.now.plusMillis(1)
        seen.touch(region, STAY)
        val after = redis.opsForZSet().score(RedisSeenStays.KEY, member)

        assertThat(within).isEqualTo(first)
        assertThat(after).isEqualTo(first!! + 1000)
    }

    @Test
    fun `기준 크기를 넘으면 1초 지난 항목을 정리하고 1초 안의 항목은 남겨 쓰기 제한을 지킨다`() {
        val small = RedisSeenStays(redis, clock, pruneThreshold = 2)
        val stays = (1..3).map { StayQuery.parse("2027-02-0$it:1:2-0") }
        stays.forEach { small.touch(region, it) }
        assertThat(small.trackedSize()).isEqualTo(3)

        clock.now = clock.now.plusMillis(1000)
        small.touch(region, STAY)
        val fresh = redis.opsForZSet().score(RedisSeenStays.KEY, RedisSeenStays.member(region, STAY))
        clock.now = clock.now.plusMillis(500)
        small.touch(region, STAY)

        assertThat(small.trackedSize()).isEqualTo(1)
        assertThat(redis.opsForZSet().score(RedisSeenStays.KEY, RedisSeenStays.member(region, STAY))).isEqualTo(fresh)
    }

    @Test
    fun `쓰기가 실패한 뒤 바로 다음 touch가 다시 쓰기를 시도한다`() {
        val flaky = FlakyTemplate(redis)
        val s = RedisSeenStays(flaky, clock)
        flaky.fail = true
        s.touch(region, STAY)
        assertThat(seen.all()).doesNotContain(region to STAY)

        // 시계를 움직이지 않아 1초 안이다
        flaky.fail = false
        s.touch(region, STAY)

        assertThat(seen.all()).contains(region to STAY)
    }

    private class FlakyTemplate(real: StringRedisTemplate) : StringRedisTemplate(real.connectionFactory!!) {
        var fail = false

        init {
            afterPropertiesSet()
        }

        override fun opsForZSet(): org.springframework.data.redis.core.ZSetOperations<String, String> {
            if (fail) throw IllegalStateException("redis down")
            return super.opsForZSet()
        }
    }

    @Test
    fun `읽을 수 없는 항목은 건너뛴다`() {
        redis.opsForZSet().add(RedisSeenStays.KEY, "깨진-${UUID.randomUUID()}", 1.0)
        seen.touch(region, STAY)

        assertThat(seen.all()).contains(region to STAY)
    }

    @Test
    fun `Redis에 닿지 않아도 touch는 예외를 던지지 않는다`() {
        val factory = LettuceConnectionFactory(RedisStandaloneConfiguration("localhost", 1)).apply { afterPropertiesSet() }
        val broken = StringRedisTemplate(factory)

        RedisSeenStays(broken, clock).touch(region, STAY)

        factory.destroy()
    }
}
