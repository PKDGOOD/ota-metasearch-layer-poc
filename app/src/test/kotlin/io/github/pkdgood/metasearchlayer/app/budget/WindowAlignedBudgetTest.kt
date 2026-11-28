package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.util.UUID

/** 실제 Redis 시각으로 3분을 돈다. 느린 테스트라 -PincludeSlow일 때만 돈다. */
@Tag("slow")
@Import(FakeAdapterRegistryConfig::class)
class WindowAlignedBudgetTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    @Test
    fun `B7 windowAligned 설정으로 3분간 쉬지 않고 요청해도 시계에 맞춘 어느 1분 구간에서도 permits 이하다`() {
        val limit = LimitSpec.Rate(permits = 600, per = Duration.ofSeconds(60), windowAligned = true)
        val params = BudgetParams.from(limit, checkoutFloor = 0)
        val acquirer = RedisBudgetAcquirer(redis)
        val sid = SupplierId("S-${UUID.randomUUID()}")
        val perWindow = HashMap<Long, Int>()
        val startedAt = System.nanoTime()

        while (System.nanoTime() - startedAt < 180_000_000_000L) {
            val result = acquirer.acquireAt(sid, BudgetClass.BACKGROUND, 1, params)
            if (result.granted > 0) perWindow.merge(result.nowMs / 60_000, result.granted, Int::plus)
        }

        assertThat(perWindow).hasSizeGreaterThanOrEqualTo(3)
        assertThat(perWindow.values).allMatch { it <= limit.permits }
        assertThat(perWindow.values.max()).isGreaterThan(limit.permits / 2)
    }
}
