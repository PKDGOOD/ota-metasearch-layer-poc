package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@Import(FakeAdapterRegistryConfig::class)
class RedisBudgetAcquirerTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val acquirer = RedisBudgetAcquirer(redis)
    private val params = BudgetParams(ratePerSec = 5.0, burst = 10, checkoutFloor = 2)

    private fun newSupplier() = SupplierId("S-${UUID.randomUUID()}")

    private fun tokensOf(sid: SupplierId): Double =
        redis.opsForHash<String, String>().get(RedisBudgetAcquirer.budgetKey(sid), "tokens")!!.toDouble()

    @Test
    fun `B1 빈 키에 CHECKOUT 1을 요청하면 1을 받고 tokens는 burst에서 1을 뺀 값이다`() {
        val sid = newSupplier()

        val granted = acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, params)

        assertThat(granted).isEqualTo(1)
        assertThat(tokensOf(sid)).isCloseTo(9.0, within(0.1))
    }

    @Test
    fun `B2 BACKGROUND가 burst만큼 요청하면 결제 최소치를 뺀 만큼만 받는다`() {
        val sid = newSupplier()

        val granted = acquirer.acquire(sid, BudgetClass.BACKGROUND, params.burst, params)

        assertThat(granted).isEqualTo(params.burst - params.checkoutFloor)
    }

    @Test
    fun `B3 BACKGROUND가 가져간 직후에도 CHECKOUT은 최소치만큼 받는다`() {
        val sid = newSupplier()
        acquirer.acquire(sid, BudgetClass.BACKGROUND, params.burst, params)

        val granted = (1..5).count { acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, params) == 1 }

        assertThat(granted).isEqualTo(params.checkoutFloor)
    }

    @Test
    fun `B4 토큰이 0이면 아무 등급도 받지 못한다`() {
        val sid = newSupplier()
        acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst, params)

        val checkout = acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, params)
        val background = acquirer.acquire(sid, BudgetClass.BACKGROUND, 1, params)

        assertThat(checkout).isZero()
        assertThat(background).isZero()
    }

    @Test
    fun `B5 1초 뒤에 ratePerSec만큼 다시 차고 burst를 넘지 않는다`() {
        val sid = newSupplier()
        acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst, params)

        Thread.sleep(1100)
        val refilled = acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst, params)
        Thread.sleep(4000)
        val capped = acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst * 2, params)

        assertThat(refilled).isBetween(5, 6)
        assertThat(capped).isLessThanOrEqualTo(params.burst)
    }

    @Test
    fun `B6 스레드 50개가 동시에 10초간 BACKGROUND를 요청해도 받은 합이 burst와 채워진 양을 넘지 않는다`() {
        val sid = newSupplier()
        val total = AtomicInteger()
        val pool = Executors.newFixedThreadPool(50)
        val startedAt = System.nanoTime()
        val deadline = startedAt + 10_000_000_000L

        val tasks = (1..50).map {
            Callable {
                while (System.nanoTime() < deadline) {
                    total.addAndGet(acquirer.acquire(sid, BudgetClass.BACKGROUND, 1, params))
                }
            }
        }
        pool.invokeAll(tasks).forEach { it.get() }
        pool.shutdown()
        val elapsedSec = (System.nanoTime() - startedAt) / 1e9

        val limit = params.burst + params.ratePerSec * elapsedSec
        assertThat(total.get().toDouble()).isLessThanOrEqualTo(limit)
        assertThat(total.get()).isGreaterThan(params.burst)
    }
}
