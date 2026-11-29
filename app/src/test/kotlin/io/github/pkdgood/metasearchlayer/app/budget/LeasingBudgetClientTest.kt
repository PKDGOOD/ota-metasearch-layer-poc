package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LeasingBudgetClientTest {
    private val sid = SupplierId("S1")
    private val params = BudgetParams(permits = 3, perMs = 1000, windowAligned = false, checkoutFloor = 1)
    private val meters = SimpleMeterRegistry()
    private var nowNanos = 0L
    private var redisCalls = mutableListOf<Pair<BudgetClass, Int>>()
    private var redisReplies = ArrayDeque<Int>()

    private var redisNowMs = 0L

    private val acquirer = BudgetAcquirer { _, budgetClass, want, _ ->
        redisCalls.add(budgetClass to want)
        Acquired(redisReplies.removeFirst(), redisNowMs)
    }

    private fun client(ttlMs: Long = 2000, acquirer: BudgetAcquirer = this.acquirer, params: BudgetParams = this.params) =
        LeasingBudgetClient(acquirer, { params }, ttlMs, meters) { nowNanos }

    @Test
    fun `L1 임대를 받은 뒤 lease-ttl-ms가 지나면 남은 임대를 버리고 Lua를 다시 실행한다`() {
        redisReplies.addAll(listOf(3, 3))
        val client = client(ttlMs = 2000)
        assertThat(client.tryAcquire(sid, BudgetClass.BACKGROUND)).isTrue()
        assertThat(redisCalls).hasSize(1)

        nowNanos += 2_000_000_000L
        val result = client.tryAcquire(sid, BudgetClass.BACKGROUND)

        assertThat(result).isTrue()
        assertThat(redisCalls).hasSize(2)
    }

    @Test
    fun `L5 windowAligned에서 구간 경계 직전에 임대를 받으면 경계가 지난 뒤 남은 임대를 버리고 Lua를 다시 실행한다`() {
        redisReplies.addAll(listOf(3, 3))
        redisNowMs = 59_000L // 60초 구간의 끝까지 1초
        val client = client(ttlMs = 2000, params = params.copy(windowAligned = true, perMs = 60_000, permits = 200))
        assertThat(client.tryAcquire(sid, BudgetClass.BACKGROUND)).isTrue()

        nowNanos += 999_000_000L
        assertThat(client.tryAcquire(sid, BudgetClass.BACKGROUND)).isTrue()
        assertThat(redisCalls).hasSize(1)

        nowNanos += 1_000_000L
        val result = client.tryAcquire(sid, BudgetClass.BACKGROUND)

        assertThat(result).isTrue()
        assertThat(redisCalls).hasSize(2)
    }

    @Test
    fun `windowAligned에서 응답이 늦어 받은 시점에 이미 경계를 지났으면 임대를 두지 않고 false이다`() {
        redisReplies.addAll(listOf(3, 3))
        redisNowMs = 59_900L
        val slow = BudgetAcquirer { _, budgetClass, want, _ ->
            redisCalls.add(budgetClass to want)
            nowNanos += 150_000_000L // 응답이 150ms 늦게 도착
            Acquired(redisReplies.removeFirst(), redisNowMs)
        }
        val client = client(acquirer = slow, params = params.copy(windowAligned = true, perMs = 60_000, permits = 200))

        val first = client.tryAcquire(sid, BudgetClass.BACKGROUND)
        redisNowMs = 60_200L
        val second = client.tryAcquire(sid, BudgetClass.BACKGROUND)

        assertThat(first).isFalse()
        assertThat(second).isTrue()
        assertThat(redisCalls).hasSize(2)
    }

    @Test
    fun `windowAligned라도 경계가 lease-ttl-ms보다 멀면 ttl까지 임대를 쓴다`() {
        redisReplies.addAll(listOf(3, 3))
        redisNowMs = 10_000L
        val client = client(ttlMs = 2000, params = params.copy(windowAligned = true, perMs = 60_000, permits = 200))
        client.tryAcquire(sid, BudgetClass.BACKGROUND)

        nowNanos += 1_999_000_000L
        client.tryAcquire(sid, BudgetClass.BACKGROUND)
        assertThat(redisCalls).hasSize(1)

        nowNanos += 1_000_000L
        client.tryAcquire(sid, BudgetClass.BACKGROUND)
        assertThat(redisCalls).hasSize(2)
    }

    @Test
    fun `windowAligned가 아니면 구간 경계와 상관없이 ttl까지 임대를 쓴다`() {
        redisReplies.addAll(listOf(3))
        redisNowMs = 59_900L
        val client = client(ttlMs = 2000)
        client.tryAcquire(sid, BudgetClass.BACKGROUND)

        nowNanos += 1_000_000_000L
        client.tryAcquire(sid, BudgetClass.BACKGROUND)

        assertThat(redisCalls).hasSize(1)
    }

    @Test
    fun `임대가 만료 전이면 Lua를 다시 실행하지 않는다`() {
        redisReplies.addAll(listOf(3))
        val client = client(ttlMs = 2000)

        repeat(3) { assertThat(client.tryAcquire(sid, BudgetClass.BACKGROUND)).isTrue() }

        assertThat(redisCalls).hasSize(1)
        assertThat(redisCalls[0]).isEqualTo(BudgetClass.BACKGROUND to 3)
    }

    @Test
    fun `L2 임대를 다 쓰면 다음 호출이 Lua를 다시 실행한다`() {
        redisReplies.addAll(listOf(2, 2))
        val client = client()

        val results = (1..3).map { client.tryAcquire(sid, BudgetClass.BACKGROUND) }

        assertThat(results).containsOnly(true)
        assertThat(redisCalls).hasSize(2)
    }

    @Test
    fun `L3 Lua가 0을 돌려주면 false이고 다시 시도하지 않는다`() {
        redisReplies.addAll(listOf(0))
        val client = client()

        val result = client.tryAcquire(sid, BudgetClass.BACKGROUND)

        assertThat(result).isFalse()
        assertThat(redisCalls).hasSize(1)
    }

    @Test
    fun `L4 Redis에 닿지 않으면 예외 없이 false이다`() {
        val failing = BudgetAcquirer { _, _, _, _ -> throw IllegalStateException("connection refused") }
        val client = client(acquirer = failing)

        val background = client.tryAcquire(sid, BudgetClass.BACKGROUND)
        val checkout = client.tryAcquire(sid, BudgetClass.CHECKOUT)

        assertThat(background).isFalse()
        assertThat(checkout).isFalse()
    }

    @Test
    fun `CHECKOUT은 부를 때마다 want 1로 Lua를 실행한다`() {
        redisReplies.addAll(listOf(1, 1))
        val client = client()

        client.tryAcquire(sid, BudgetClass.CHECKOUT)
        client.tryAcquire(sid, BudgetClass.CHECKOUT)

        assertThat(redisCalls).containsExactly(BudgetClass.CHECKOUT to 1, BudgetClass.CHECKOUT to 1)
    }

    @Test
    fun `받은 토큰 수가 지표로 올라간다`() {
        redisReplies.addAll(listOf(3, 1))
        val client = client()

        client.tryAcquire(sid, BudgetClass.BACKGROUND)
        client.tryAcquire(sid, BudgetClass.CHECKOUT)

        val background = meters.counter("metasearchlayer_budget_granted_total", "sid", "S1", "class", "BACKGROUND")
        val checkout = meters.counter("metasearchlayer_budget_granted_total", "sid", "S1", "class", "CHECKOUT")
        assertThat(background.count()).isEqualTo(3.0)
        assertThat(checkout.count()).isEqualTo(1.0)
    }

    @Test
    fun `L8 DETAIL과 LIST_WAIT은 부를 때마다 want 1로 Lua를 실행하고 예외가 없다`() {
        redisReplies.addAll(listOf(1, 1, 1, 0))
        val client = client()

        val results = listOf(
            client.tryAcquire(sid, BudgetClass.DETAIL),
            client.tryAcquire(sid, BudgetClass.DETAIL),
            client.tryAcquire(sid, BudgetClass.LIST_WAIT),
            client.tryAcquire(sid, BudgetClass.LIST_WAIT),
        )

        assertThat(results).containsExactly(true, true, true, false)
        assertThat(redisCalls).containsExactly(
            BudgetClass.DETAIL to 1, BudgetClass.DETAIL to 1, BudgetClass.LIST_WAIT to 1, BudgetClass.LIST_WAIT to 1,
        )
    }
}
