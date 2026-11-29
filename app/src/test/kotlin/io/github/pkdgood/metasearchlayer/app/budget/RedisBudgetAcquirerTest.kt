package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@Import(FakeAdapterRegistryConfig::class)
class RedisBudgetAcquirerTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val acquirer = RedisBudgetAcquirer(redis)

    /** burst 10, ratePerSec 10, 칸 2 / 1 / 1 / 6 */
    private val params = BudgetParams(permits = 10, perMs = 1000, windowAligned = false, checkoutFloor = 2)
    private val s1 = BudgetParams.from(LimitSpec.Rate(600, Duration.ofSeconds(60), windowAligned = true), checkoutFloor = 2)
    private val s2 = BudgetParams.from(LimitSpec.Rate(10, Duration.ofSeconds(1), windowAligned = true), checkoutFloor = 2)

    private fun newSupplier() = SupplierId("S-${UUID.randomUUID()}")

    private fun fieldsOf(sid: SupplierId): Map<String, String> =
        redis.opsForHash<String, String>().entries(RedisBudgetAcquirer.budgetKey(sid))

    private fun cellsOf(sid: SupplierId): List<Double> =
        listOf("c:CHECKOUT", "c:DETAIL", "c:LIST_WAIT", "c:BACKGROUND", "pool").map { fieldsOf(sid).getValue(it).toDouble() }

    @Test
    fun `B1 빈 키에 CHECKOUT 1을 요청하면 1을 받고 칸 다섯의 합은 burst에서 1을 뺀 값이다`() {
        val sid = newSupplier()

        val granted = acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, params)

        assertThat(granted).isEqualTo(1)
        assertThat(cellsOf(sid).sum()).isCloseTo(9.0, within(0.1))
    }

    @Test
    fun `B1a rateTypes가 2인 S1은 DETAIL, LIST_WAIT 칸이 2, 2로 잘리고 rateTypes가 1이면 1과 1_5로 잘린다`() {
        fun capsAfterOversized(rateTypes: Int): List<Double> {
            val sid = newSupplier()
            val withTypes = BudgetParams.from(LimitSpec.Rate(600, Duration.ofSeconds(60), windowAligned = true), checkoutFloor = 2, rateTypes = rateTypes)
            acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, withTypes)
            redis.opsForHash<String, String>().putAll(RedisBudgetAcquirer.budgetKey(sid), mapOf("c:DETAIL" to "5", "c:LIST_WAIT" to "5"))
            acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, withTypes)
            return cellsOf(sid).subList(1, 3)
        }

        val two = capsAfterOversized(2)
        val one = capsAfterOversized(1)
        assertThat(two[0]).isCloseTo(2.0, within(0.05))
        assertThat(two[1]).isCloseTo(2.0, within(0.05))
        assertThat(one[0]).isCloseTo(1.0, within(0.05))
        assertThat(one[1]).isCloseTo(1.5, within(0.05))
    }

    @Test
    fun `B2 BACKGROUND가 burst만큼 요청하면 결제 최소치를 뺀 만큼만 받는다`() {
        val sid = newSupplier()

        val granted = acquirer.acquire(sid, BudgetClass.BACKGROUND, params.burst(), params)

        assertThat(granted).isEqualTo(params.burst() - params.checkoutFloor)
    }

    @Test
    fun `B3 BACKGROUND가 가져간 직후에도 CHECKOUT은 최소치만큼 받는다`() {
        val sid = newSupplier()
        acquirer.acquire(sid, BudgetClass.BACKGROUND, params.burst(), params)

        val granted = (1..5).count { acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, params) == 1 }

        assertThat(granted).isEqualTo(params.checkoutFloor)
    }

    @Test
    fun `B4 토큰이 0이면 아무 등급도 받지 못한다`() {
        val sid = newSupplier()
        acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst(), params)

        val results = BudgetClass.entries.map { acquirer.acquire(sid, it, 1, params) }

        assertThat(results).containsOnly(0)
    }

    @Test
    fun `B5 0_55초 뒤에 ratePerSec만큼 다시 차고 오래 두어도 burst를 넘지 않는다`() {
        val sid = newSupplier()
        acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst(), params)

        Thread.sleep(550)
        val refilled = acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst(), params)
        Thread.sleep(1500)
        val capped = acquirer.acquire(sid, BudgetClass.CHECKOUT, params.burst() * 2, params)

        assertThat(refilled).isBetween(5, 6)
        assertThat(capped).isEqualTo(params.burst())
    }

    @Test
    @Tag("slow")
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

        val limit = params.burst() + params.ratePerSec() * elapsedSec
        assertThat(total.get().toDouble()).isLessThanOrEqualTo(limit)
        assertThat(total.get()).isGreaterThan(params.burst())
    }

    /** [classes] 각각에 스레드를 [threadsPerClass]개씩 두고 [seconds]초 동안 쉬지 않고 1개씩 요청한다. 등급별로 받은 합을 돌려준다. */
    private fun hammer(
        sid: SupplierId,
        params: BudgetParams,
        seconds: Long,
        classes: List<BudgetClass>,
        threadsPerClass: Int = 2,
        perWindowMs: Long? = null,
    ): Pair<Map<BudgetClass, Int>, Map<Long, Int>> {
        val totals = classes.associateWith { AtomicInteger() }
        val windows = ConcurrentHashMap<Long, Int>()
        val pool = Executors.newFixedThreadPool(classes.size * threadsPerClass)
        val deadline = System.nanoTime() + seconds * 1_000_000_000L
        val tasks = classes.flatMap { budgetClass ->
            (1..threadsPerClass).map {
                Callable {
                    while (System.nanoTime() < deadline) {
                        val result = acquirer.acquireAt(sid, budgetClass, 1, params)
                        totals.getValue(budgetClass).addAndGet(result.granted)
                        if (perWindowMs != null && result.granted > 0) windows.merge(result.nowMs / perWindowMs, result.granted, Int::plus)
                    }
                }
            }
        }
        pool.invokeAll(tasks).forEach { it.get() }
        pool.shutdown()
        return totals.mapValues { it.value.get() } to windows
    }

    @Test
    @Tag("slow")
    fun `B8 BACKGROUND와 DETAIL이 함께 쉬지 않고 요청해도 DETAIL은 자기 몫을, BACKGROUND는 나머지 몫을 받는다`() {
        val sid = newSupplier()
        val rate = s1.ratePerSec()

        val (totals, _) = hammer(sid, s1, 10, listOf(BudgetClass.BACKGROUND, BudgetClass.DETAIL))

        val detail = totals.getValue(BudgetClass.DETAIL)
        val background = totals.getValue(BudgetClass.BACKGROUND)
        assertThat(detail.toDouble()).isGreaterThanOrEqualTo(s1.detailShare * rate * 10)
        assertThat(detail.toDouble()).isLessThanOrEqualTo(s1.detailShare * rate * 10 * 1.5 + s1.burst())
        assertThat(background.toDouble()).isGreaterThanOrEqualTo(s1.backgroundShare * rate * 10 - s1.burst())
    }

    @Test
    @Tag("slow")
    fun `B9 다른 등급이 쉬면 DETAIL이 남는 몫을 쓴다`() {
        val sid = newSupplier()

        val (totals, _) = hammer(sid, s1, 10, listOf(BudgetClass.DETAIL))

        assertThat(totals.getValue(BudgetClass.DETAIL).toDouble()).isGreaterThanOrEqualTo(0.9 * s1.ratePerSec() * 10)
    }

    @Test
    @Tag("slow")
    fun `B10 BACKGROUND와 DETAIL이 쉬지 않고 요청해도 CHECKOUT은 ratePerSec만큼 요청하면 거절이 10퍼센트 이하다`() {
        val sid = newSupplier()
        val pool = Executors.newFixedThreadPool(6)
        val startedAt = System.nanoTime()
        val deadline = startedAt + 11_000_000_000L
        val background = (1..2).map {
            Callable { while (System.nanoTime() < deadline) acquirer.acquire(sid, BudgetClass.BACKGROUND, 1, s1) }
        }
        val detail = (1..2).map {
            Callable { while (System.nanoTime() < deadline) acquirer.acquire(sid, BudgetClass.DETAIL, 1, s1) }
        }
        val intervalNanos = (1e9 / s1.ratePerSec()).toLong()
        val checkout = Callable {
            var sent = 0
            var denied = 0
            var next = startedAt + 1_000_000_000L // 처음 1초는 뺀다
            while (next < deadline) {
                val wait = next - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                sent++
                if (acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, s1) == 0) denied++
                next += intervalNanos
            }
            sent to denied
        }
        val checkoutFuture = pool.submit(checkout)
        val others = pool.invokeAll(background + detail)
        val (sent, denied) = checkoutFuture.get()
        others.forEach { it.get() }
        pool.shutdown()

        assertThat(sent).isGreaterThan(50)
        assertThat(denied.toDouble() / sent).isLessThanOrEqualTo(0.1)
    }

    @Test
    fun `B11 DETAIL 칸이 가득 찬 뒤 BACKGROUND가 버킷을 비워도 DETAIL은 1을 받는다`() {
        val sid = newSupplier()
        acquirer.acquire(sid, BudgetClass.BACKGROUND, 1, s1)
        Thread.sleep(1300)
        while (acquirer.acquire(sid, BudgetClass.BACKGROUND, s1.burst(), s1) > 0) Unit

        val granted = acquirer.acquire(sid, BudgetClass.DETAIL, 1, s1)

        assertThat(granted).isEqualTo(1)
    }

    @Test
    fun `B12 빈 키에 S2 설정을 쓰면 칸 크기가 문서의 표와 같고 BACKGROUND가 1 이상 받는다`() {
        val floor2 = newSupplier()
        val floor1 = newSupplier()
        val s2Floor1 = BudgetParams.from(LimitSpec.Rate(10, Duration.ofSeconds(1), windowAligned = true), checkoutFloor = 1)
        val background = acquirer.acquire(newSupplier(), BudgetClass.BACKGROUND, 1, s2)

        acquirer.acquire(floor2, BudgetClass.LIST_WAIT, 1, s2)
        acquirer.acquire(floor1, BudgetClass.LIST_WAIT, 1, s2Floor1)
        Thread.sleep(1500) // 버킷이 가득 차고 넘친 양은 버려진다
        acquirer.acquire(floor2, BudgetClass.LIST_WAIT, 1, s2)
        acquirer.acquire(floor1, BudgetClass.LIST_WAIT, 1, s2Floor1)

        assertThat(background).isGreaterThanOrEqualTo(1)
        assertThat(cellsOf(floor2)).containsExactly(2.0, 0.0, 0.0, 1.0, 0.0)
        assertThat(cellsOf(floor1)).containsExactly(1.0, 1.0, 0.0, 1.0, 0.0)
    }

    @Test
    @Tag("slow")
    fun `B13 S2 설정으로 30초간 네 등급이 섞여 쉬지 않고 요청해도 어느 1초 구간에서도 받은 합이 10 이하다`() {
        val sid = newSupplier()

        val (_, windows) = hammer(sid, s2, 30, BudgetClass.entries, threadsPerClass = 1, perWindowMs = 1000)

        assertThat(windows.size).isGreaterThanOrEqualTo(25)
        assertThat(windows.values).allMatch { it <= 10 }
    }

    @Test
    fun `B14 1단계 형식의 해시가 있는 키는 2단계 형식으로 새로 만들고 B1과 같은 결과를 낸다`() {
        val sid = newSupplier()
        redis.opsForHash<String, String>().putAll(
            RedisBudgetAcquirer.budgetKey(sid),
            mapOf("tokens" to "0.5", "updatedAtMs" to "1", "ratePerSec" to "5.0", "burst" to "10", "checkoutFloor" to "2"),
        )

        val granted = acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, params)

        assertThat(granted).isEqualTo(1)
        assertThat(cellsOf(sid).sum()).isCloseTo(9.0, within(0.1))
        assertThat(fieldsOf(sid)).doesNotContainKey("tokens").containsKey("effectivePermits")
    }

    @Test
    fun `B15 하루에 10건인 느린 한도는 키의 TTL이 버킷이 두 번 차는 시간 이상이다`() {
        val sid = newSupplier()
        val slow = BudgetParams.from(LimitSpec.Rate(10, Duration.ofDays(1), windowAligned = false), checkoutFloor = 0)

        acquirer.acquire(sid, BudgetClass.CHECKOUT, 1, slow)

        val ttl = redis.getExpire(RedisBudgetAcquirer.budgetKey(sid))
        assertThat(ttl).isGreaterThanOrEqualTo((2 * slow.burst() / slow.ratePerSec()).toLong() - 5)
    }
}
