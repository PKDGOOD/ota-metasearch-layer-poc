package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@Import(FakeAdapterRegistryConfig::class)
class RedisBudgetReporterTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val acquirer = RedisBudgetAcquirer(redis)
    private val reporter = RedisBudgetReporter(redis)

    /** S1: 600 / 60초, windowAligned. burst 10, 바닥 30, 회복 한 번에 30 */
    private val s1 = BudgetParams.from(LimitSpec.Rate(600, Duration.ofSeconds(60), windowAligned = true), checkoutFloor = 2)

    private fun newSupplier() = SupplierId("S-${UUID.randomUUID()}")

    private fun withAdapt(base: BudgetParams = s1, adapt: AdaptParams) = base.copy(adapt = adapt)

    private fun fieldsOf(sid: SupplierId): Map<String, String> =
        redis.opsForHash<String, String>().entries(RedisBudgetAcquirer.budgetKey(sid))

    private fun grantedByClass(sid: SupplierId, params: BudgetParams): List<Int> =
        BudgetClass.entries.map { acquirer.acquire(sid, it, 1, params) }

    @Test
    fun `R1 빈 키에 THROTTLED를 보고하면 실효 한도가 절반이 되고 모든 칸이 0이다`() {
        val sid = newSupplier()

        val result = reporter.report(sid, LimitSignal.Throttled, 0, s1)

        assertThat(result.effectivePermits).isEqualTo(300)
        assertThat(result.lowered).isTrue()
        val fields = fieldsOf(sid)
        listOf("c:CHECKOUT", "c:DETAIL", "c:LIST_WAIT", "c:BACKGROUND", "pool").forEach {
            assertThat(fields.getValue(it).toDouble()).isZero()
        }
    }

    @Test
    fun `R2 cooldown 안에 THROTTLED를 다시 보고하면 실효 한도를 다시 낮추지 않는다`() {
        val sid = newSupplier()
        reporter.report(sid, LimitSignal.Throttled, 0, s1)

        val second = reporter.report(sid, LimitSignal.Throttled, 0, s1)

        assertThat(second.effectivePermits).isEqualTo(300)
        assertThat(second.lowered).isFalse()
    }

    @Test
    fun `R3 cooldown이 지날 때마다 계속 보고해도 실효 한도는 바닥 아래로 내려가지 않는다`() {
        val sid = newSupplier()
        val params = withAdapt(adapt = AdaptParams(cooldownMs = 0))

        val results = (1..12).map { reporter.report(sid, LimitSignal.Throttled, 0, params) }

        assertThat(results.map { it.effectivePermits }.take(5)).containsExactly(300, 150, 75, 37, 30)
        assertThat(results.map { it.effectivePermits }.min()).isEqualTo(s1.minPermits()).isEqualTo(30)
        assertThat(results.last().lowered).isTrue()
    }

    @Test
    fun `바닥은 S2에서 2다`() {
        val s2 = BudgetParams.from(LimitSpec.Rate(10, Duration.ofSeconds(1), windowAligned = true), checkoutFloor = 1)
        val params = withAdapt(s2, AdaptParams(cooldownMs = 0))

        val sid = newSupplier()

        val results = (1..4).map { reporter.report(sid, LimitSignal.Throttled, 0, params) }

        assertThat(params.minPermits()).isEqualTo(2)
        assertThat(results.map { it.effectivePermits }).containsExactly(5, 2, 2, 2)
    }

    @Test
    fun `실효 한도가 바닥보다 낮게 저장돼 있어도 cooldown이 지나면 바닥으로 올리고 lowered는 1이다`() {
        val sid = newSupplier()
        redis.opsForHash<String, String>().put(RedisBudgetAcquirer.budgetKey(sid), "effectivePermits", "10")

        val result = reporter.report(sid, LimitSignal.Throttled, 0, s1)

        assertThat(result.effectivePermits).isEqualTo(30)
        assertThat(result.lowered).isTrue()
    }

    @Test
    fun `채워지는 양이 0인 설정에서도 키의 TTL은 유한한 값이다`() {
        val sid = newSupplier()
        redis.opsForHash<String, String>().put(RedisBudgetAcquirer.budgetKey(sid), "effectivePermits", "1")

        val result = acquirer.acquireAt(sid, BudgetClass.CHECKOUT, 1, s1)

        assertThat(result.effectivePermits).isEqualTo(1)
        assertThat(redis.getExpire(RedisBudgetAcquirer.budgetKey(sid))).isBetween(3000L, 100_000L)
    }

    @Test
    fun `R4 보고 없이 recoverIntervalMs의 3배가 흐르면 step의 3배만큼 오르고 상한을 넘지 않는다`() {
        val sid = newSupplier()
        val capped = newSupplier()
        val params = withAdapt(adapt = AdaptParams(recoverIntervalMs = 400))
        val fast = withAdapt(adapt = AdaptParams(recoverIntervalMs = 50))
        reporter.report(sid, LimitSignal.Throttled, 0, params)
        reporter.report(capped, LimitSignal.Throttled, 0, fast)

        Thread.sleep(1300)
        val recovered = acquirer.acquireAt(sid, BudgetClass.CHECKOUT, 1, params)
        Thread.sleep(1200)
        val atLimit = acquirer.acquireAt(capped, BudgetClass.CHECKOUT, 1, fast)

        assertThat(recovered.effectivePermits).isEqualTo(300 + 3 * 30)
        assertThat(atLimit.effectivePermits).isEqualTo(600)
    }

    @Test
    fun `R5 한도를 낮춘 뒤에는 받은 합이 낮춘 한도의 ratePerSec을 따른다`() {
        val sid = newSupplier()
        reporter.report(sid, LimitSignal.Throttled, 0, s1)
        val total = AtomicInteger()
        val pool = Executors.newFixedThreadPool(4)
        val startedAt = System.nanoTime()
        val deadline = startedAt + 3_000_000_000L

        pool.invokeAll((1..4).map {
            Callable { while (System.nanoTime() < deadline) total.addAndGet(acquirer.acquire(sid, BudgetClass.BACKGROUND, 1, s1)) }
        }).forEach { it.get() }
        pool.shutdown()
        val elapsedSec = (System.nanoTime() - startedAt) / 1e9

        assertThat(total.get().toDouble()).isLessThanOrEqualTo(s1.burst(300) + s1.ratePerSec(300) * elapsedSec)
        assertThat(total.get().toDouble()).isGreaterThan(s1.ratePerSec(300) * elapsedSec * 0.5)
    }

    @Test
    fun `R6 차단 시간 동안은 네 등급 모두 0이고 풀린 뒤에는 다시 받는다`() {
        val sid = newSupplier()
        val params = withAdapt(adapt = AdaptParams(recoverIntervalMs = 60_000))
        reporter.report(sid, LimitSignal.Blocked(Instant.now().plusSeconds(1)), System.currentTimeMillis() + 1000, params)

        val during = grantedByClass(sid, params)
        Thread.sleep(1200)
        val after = acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, params)

        assertThat(during).containsOnly(0)
        assertThat(after).isEqualTo(1)
    }

    @Test
    fun `R7 BLOCKED인데 풀리는 시각을 모르면 기본 차단 시간을 쓴다`() {
        val sid = newSupplier()

        val result = reporter.report(sid, LimitSignal.Blocked(null), 0, s1)

        assertThat(result.blockedUntilMs - result.nowMs).isEqualTo(s1.adapt.defaultBlockMs)
    }

    @Test
    fun `R8 BLOCKED를 두 번 보고하면 풀리는 시각은 늦은 쪽이다`() {
        val sid = newSupplier()
        val now = System.currentTimeMillis()
        reporter.report(sid, LimitSignal.Blocked(Instant.ofEpochMilli(now + 30_000)), now + 30_000, s1)

        val earlier = reporter.report(sid, LimitSignal.Blocked(Instant.ofEpochMilli(now + 10_000)), now + 10_000, s1)
        val later = reporter.report(sid, LimitSignal.Blocked(Instant.ofEpochMilli(now + 50_000)), now + 50_000, s1)

        assertThat(earlier.blockedUntilMs).isEqualTo(now + 30_000)
        assertThat(later.blockedUntilMs).isEqualTo(now + 50_000)
    }

    @Test
    fun `R9 차단이 풀린 뒤 recoverIntervalMs가 흐르기 전에는 회복하지 않는다`() {
        val sid = newSupplier()
        val params = withAdapt(adapt = AdaptParams(recoverIntervalMs = 800))
        val until = System.currentTimeMillis() + 800
        val reported = reporter.report(sid, LimitSignal.Blocked(Instant.ofEpochMilli(until)), until, params)

        Thread.sleep(1200) // 풀린 지 400ms
        val early = acquirer.acquireAt(sid, BudgetClass.CHECKOUT, 1, params)
        Thread.sleep(700) // 풀린 지 1100ms
        val late = acquirer.acquireAt(sid, BudgetClass.CHECKOUT, 1, params)

        assertThat(fieldsOf(sid).getValue("cleanSinceMs").toLong()).isGreaterThanOrEqualTo(reported.blockedUntilMs)
        assertThat(early.effectivePermits).isEqualTo(300)
        assertThat(late.effectivePermits).isEqualTo(330)
    }

    @Test
    fun `R10 차단 시간이 1시간보다 길면 키의 TTL이 남은 차단 시간에 60초를 더한 값 이상이다`() {
        val sid = newSupplier()
        val until = System.currentTimeMillis() + 2 * 3600 * 1000L

        reporter.report(sid, LimitSignal.Blocked(Instant.ofEpochMilli(until)), until, s1)

        val ttl = redis.getExpire(RedisBudgetAcquirer.budgetKey(sid))
        assertThat(ttl).isGreaterThanOrEqualTo(2 * 3600 + 60 - 5)
    }
}
