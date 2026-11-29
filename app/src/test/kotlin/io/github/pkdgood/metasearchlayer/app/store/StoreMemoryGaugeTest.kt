package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.RedisCallback
import org.springframework.data.redis.core.StringRedisTemplate
import java.util.concurrent.ScheduledExecutorService

class StoreMemoryGaugeTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val scheduler = Mockito.mock(ScheduledExecutorService::class.java)

    private fun value(meters: SimpleMeterRegistry) = meters.get(StoreMemoryGauge.METRIC).gauge().value()

    private fun brokenRedis(): StringRedisTemplate {
        val broken = Mockito.mock(StringRedisTemplate::class.java)
        Mockito.`when`(broken.execute(Mockito.any<RedisCallback<*>>())).thenThrow(IllegalStateException("redis down"))
        return broken
    }

    @Test
    fun `Redis를 읽으면 used_memory가 0보다 큰 값으로 노출된다`() {
        val meters = SimpleMeterRegistry()
        val gauge = StoreMemoryGauge(redis, meters, scheduler, 10_000)

        gauge.refresh()

        assertThat(value(meters)).isGreaterThan(0.0)
    }

    @Test
    fun `Redis 장애 때 예외를 던지지 않고 읽기 전의 값 0을 유지한다`() {
        val meters = SimpleMeterRegistry()
        val gauge = StoreMemoryGauge(brokenRedis(), meters, scheduler, 10_000)

        gauge.refresh()

        assertThat(value(meters)).isEqualTo(0.0)
    }
}
