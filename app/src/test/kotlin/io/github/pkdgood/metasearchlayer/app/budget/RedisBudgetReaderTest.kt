package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Import(FakeAdapterRegistryConfig::class)
class RedisBudgetReaderTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val s1 = BudgetParams.from(LimitSpec.Rate(600, Duration.ofSeconds(60), windowAligned = true), checkoutFloor = 2)
    private val nowMs = 1_800_000_000_000L
    private val clock = Clock.fixed(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC)
    private val reader = RedisBudgetReader(redis, { s1 }, clock)

    private fun newSupplier() = SupplierId("S-${UUID.randomUUID()}")

    @Test
    fun `L10 빈 키면 상한 한도로 계산한 BACKGROUND 몫을 돌려준다`() {
        val rate = reader.backgroundRatePerSec(newSupplier())

        assertThat(rate).isCloseTo(9.83 * 0.85, within(0.01))
    }

    @Test
    fun `L10 실효 한도를 반으로 낮춘 키면 낮춘 한도로 계산한 몫을 돌려준다`() {
        val sid = newSupplier()
        RedisBudgetReporter(redis).report(sid, LimitSignal.Throttled, 0, s1)

        val rate = reader.backgroundRatePerSec(sid)

        assertThat(rate).isCloseTo(s1.ratePerSec(300) * 0.85, within(1e-9))
    }

    @Test
    fun `L10 차단 중인 키면 0이고 차단이 풀리면 다시 몫을 돌려준다`() {
        val sid = newSupplier()
        val key = RedisBudgetAcquirer.budgetKey(sid)
        redis.opsForHash<String, String>().putAll(key, mapOf("effectivePermits" to "600", "blockedUntilMs" to (nowMs + 1).toString()))
        val afterBlock = RedisBudgetReader(redis, { s1 }, Clock.fixed(Instant.ofEpochMilli(nowMs + 1), ZoneOffset.UTC))

        assertThat(reader.backgroundRatePerSec(sid)).isZero()
        assertThat(afterBlock.backgroundRatePerSec(sid)).isCloseTo(9.83 * 0.85, within(0.01))
    }

    @Test
    fun `L10 Redis에 닿지 않으면 예외 없이 상한 한도로 계산한 몫을 돌려준다`() {
        val factory = LettuceConnectionFactory(RedisStandaloneConfiguration("localhost", 1)).also { it.afterPropertiesSet() }
        val unreachable = RedisBudgetReader(StringRedisTemplate(factory).also { it.afterPropertiesSet() }, { s1 }, clock)

        val rate = unreachable.backgroundRatePerSec(newSupplier())

        assertThat(rate).isCloseTo(9.83 * 0.85, within(0.01))
        factory.destroy()
    }
}
