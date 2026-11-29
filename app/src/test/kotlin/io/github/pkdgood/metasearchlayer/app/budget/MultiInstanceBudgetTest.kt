package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * RP3, RP4(10 문서 7절). 앱이 여러 대여도 받은 토큰의 합이 한도를 넘지 않는다.
 * 임대 클라이언트 셋이 같은 Redis의 같은 버킷을 쓰고, 받은 양은 Redis 시각의 구간별로 센다.
 */
@Tag("slow")
@Import(FakeAdapterRegistryConfig::class)
class MultiInstanceBudgetTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private class Run(val grantedByWindow: Map<Long, Int>, val total: Int, val elapsedSec: Double)

    /** Redis가 내준 양을 Redis 시각의 [windowMs] 구간별로 모으는 획득기 */
    private class RecordingAcquirer(private val delegate: BudgetAcquirer, private val windowMs: Long) : BudgetAcquirer {
        val byWindow = ConcurrentHashMap<Long, AtomicInteger>()

        override fun acquireAt(supplierId: SupplierId, budgetClass: BudgetClass, want: Int, params: BudgetParams): Acquired =
            delegate.acquireAt(supplierId, budgetClass, want, params).also {
                if (it.granted > 0) byWindow.computeIfAbsent(it.nowMs / windowMs) { AtomicInteger() }.addAndGet(it.granted)
            }
    }

    private fun run(limit: LimitSpec.Rate, seconds: Long, windowMs: Long): Run {
        val sid = SupplierId("S-${UUID.randomUUID()}")
        val params = BudgetParams.from(limit, checkoutFloor = 2, rateTypes = 2)
        val acquirer = RecordingAcquirer(RedisBudgetAcquirer(redis), windowMs)
        val clients = (1..3).map {
            LeasingBudgetClient(acquirer, RedisBudgetReporter(redis), { params }, leaseTtlMs = 2000, meters = SimpleMeterRegistry())
        }
        val stop = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(clients.size * 2)
        val startedAt = System.nanoTime()
        clients.forEach { client ->
            pool.execute { while (!stop.get()) client.tryAcquire(sid, BudgetClass.BACKGROUND) }
            pool.execute {
                while (!stop.get()) {
                    client.tryAcquire(sid, BudgetClass.CHECKOUT)
                    Thread.sleep(1000)
                }
            }
        }

        Thread.sleep(Duration.ofSeconds(seconds).toMillis())
        stop.set(true)
        pool.shutdown()
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue()
        val elapsedSec = (System.nanoTime() - startedAt) / 1e9
        val byWindow = acquirer.byWindow.mapValues { it.value.get() }
        return Run(byWindow, byWindow.values.sum(), elapsedSec)
    }

    @Test
    fun `RP3 인스턴스 셋이 3분간 BACKGROUND를 쉬지 않고 요청해도 어느 1분 구간에서도 합이 600 이하이고 burst 더하기 rate 곱하기 경과초 이하다`() {
        val limit = LimitSpec.Rate(permits = 600, per = Duration.ofSeconds(60), windowAligned = true)
        val params = BudgetParams.from(limit, checkoutFloor = 2, rateTypes = 2)

        val result = run(limit, seconds = 180, windowMs = 60_000)

        assertThat(result.grantedByWindow.size).isGreaterThanOrEqualTo(3)
        assertThat(result.grantedByWindow.values).allMatch { it <= limit.permits }
        assertThat(result.total).isLessThanOrEqualTo((params.burst() + params.ratePerSec() * result.elapsedSec).toInt())
        assertThat(result.total).isGreaterThan(limit.permits)
    }

    @Test
    fun `RP4 S2 설정으로 30초간 돌려도 어느 1초 구간에서도 합이 10 이하다`() {
        val limit = LimitSpec.Rate(permits = 10, per = Duration.ofSeconds(1), windowAligned = true)

        val result = run(limit, seconds = 30, windowMs = 1000)

        assertThat(result.grantedByWindow.size).isGreaterThanOrEqualTo(20)
        assertThat(result.grantedByWindow.values).allMatch { it <= limit.permits }
    }
}
