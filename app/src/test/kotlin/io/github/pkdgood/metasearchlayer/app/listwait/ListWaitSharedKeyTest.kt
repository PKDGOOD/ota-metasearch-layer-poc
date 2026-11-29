package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.app.catalog.S1
import io.github.pkdgood.metasearchlayer.app.catalog.S2
import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 리스트 대기의 `listwait:` 키를 인스턴스끼리 나눠 쓰는 경우(06 문서 1.2)의 W14, W16 ~ W19.
 * 다른 인스턴스는 같은 Redis에 직접 쓰는 키 값이나 두 번째 [RedisListWait]으로 흉내 낸다.
 */
@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class ListWaitSharedKeyTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val region = RegionId("rg-${UUID.randomUUID().toString().take(8)}")
    private val harnesses = mutableListOf<ListWaitHarness>()
    private val pool = Executors.newFixedThreadPool(4)

    @AfterEach
    fun closeAll() {
        pool.shutdownNow()
        harnesses.forEach { it.close() }
    }

    private fun harness(
        properties: List<PropertyInfo> = (0 until 5).map { property(it, region = region) },
        props: ListWaitProperties = ListWaitProperties(reflectPollMs = 10),
    ) = ListWaitHarness(redis, properties, mapOf(S1 to caps(), S2 to caps()), props).also { harnesses += it }

    private fun awaitTrue(timeoutMs: Long = 5000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "조건이 ${timeoutMs}ms 안에 참이 되지 않았다" }
            Thread.sleep(5)
        }
    }

    private fun other(state: String, outcome: String) = "$state|other-token|1|2|$outcome"

    private fun ListWaitHarness.await(listWait: ListWait = impl, maxWait: Duration = Duration.ofSeconds(3), region: RegionId = this@ListWaitSharedKeyTest.region) =
        listWait.await(region, ListWaitHarness.STAY, ListFilter.NONE, maxWait)

    @Test
    fun `W14 다른 인스턴스가 잡은 RUNNING 키에는 합류해 호출하지 않고, 키가 끝나면 키의 outcome으로 돌아온다`() {
        val h = harness()
        redis.opsForValue().set(h.key(region), other("RUNNING", "-"), Duration.ofSeconds(10))
        val waiting = pool.submit(Callable { h.await() })
        Thread.sleep(150)
        assertThat(waiting.isDone).isFalse()

        redis.opsForValue().set(h.key(region), other("DONE", "PARTIAL"), Duration.ofSeconds(10))

        assertThat(waiting.get(3, TimeUnit.SECONDS)).isEqualTo(ListWaitOutcome.PARTIAL)
        assertThat(h.gateway.calls).isEmpty()
    }

    @Test
    fun `W14 합류한 요청의 상한이 먼저 오면 TIMED_OUT이다`() {
        val h = harness()
        redis.opsForValue().set(h.key(region), other("RUNNING", "-"), Duration.ofSeconds(10))

        val outcome = h.await(maxWait = Duration.ofMillis(200))

        assertThat(outcome).isEqualTo(ListWaitOutcome.TIMED_OUT)
        assertThat(h.gateway.calls).isEmpty()
    }

    @Test
    fun `W14 합류하는 동안 키가 사라지면 FAILED다`() {
        val h = harness()
        redis.opsForValue().set(h.key(region), other("RUNNING", "-"), Duration.ofMillis(150))

        val outcome = h.await(maxWait = Duration.ofSeconds(3))

        assertThat(outcome).isEqualTo(ListWaitOutcome.FAILED)
        assertThat(h.gateway.calls).isEmpty()
    }

    @Test
    fun `W19 다른 인스턴스의 채우기가 NO_BUDGET으로 끝나면 합류한 요청도 NO_BUDGET을 돌려받는다`() {
        val h = harness()
        redis.opsForValue().set(h.key(region), other("RUNNING", "-"), Duration.ofSeconds(10))
        val waiting = pool.submit(Callable { h.await() })
        Thread.sleep(100)

        redis.opsForValue().set(h.key(region), other("FAILED", "NO_BUDGET"), Duration.ofSeconds(10))

        assertThat(waiting.get(3, TimeUnit.SECONDS)).isEqualTo(ListWaitOutcome.NO_BUDGET)
        assertThat(h.gateway.calls).isEmpty()
    }

    @Test
    fun `W16 소유자가 TTL을 여러 번 넘기는 느린 채우기 동안 키를 연장해, 다른 인스턴스가 새로 부르지 않는다`() {
        val h = harness(props = ListWaitProperties(reflectPollMs = 10, leaseMs = 300))
        h.gateway.reply = { _, _ -> Reply(delayMs = 1200) }
        val second = h.newInstance()

        val owner = pool.submit(Callable { h.await(maxWait = Duration.ofSeconds(5)) })
        awaitTrue { redis.hasKey(h.key(region)) == true }
        val joiner = pool.submit(Callable { h.await(second, Duration.ofSeconds(5)) })
        var vanished = false
        val deadline = System.nanoTime() + 1_100_000_000L
        while (System.nanoTime() < deadline) {
            if (redis.opsForValue().get(h.key(region))?.startsWith("RUNNING|") != true) vanished = true
            Thread.sleep(20)
        }

        assertThat(vanished).isFalse()
        assertThat(owner.get(5, TimeUnit.SECONDS)).isEqualTo(ListWaitOutcome.FILLED)
        assertThat(joiner.get(5, TimeUnit.SECONDS)).isEqualTo(ListWaitOutcome.FILLED)
        assertThat(h.gateway.calls).hasSize(1)
    }

    @Test
    fun `W17 연장에 실패한 실행이 끝나도 남이 다시 잡은 키의 상태를 바꾸지 않는다`() {
        val h = harness(props = ListWaitProperties(reflectPollMs = 10, leaseMs = 300))
        h.gateway.reply = { _, _ -> Reply(delayMs = 800) }
        val thief = "RUNNING|thief|1|-|-"

        val owner = pool.submit(Callable { h.await(maxWait = Duration.ofSeconds(5)) })
        awaitTrue { redis.hasKey(h.key(region)) == true }
        redis.opsForValue().set(h.key(region), thief, Duration.ofSeconds(30))

        assertThat(owner.get(5, TimeUnit.SECONDS)).isEqualTo(ListWaitOutcome.FAILED)
        assertThat(redis.opsForValue().get(h.key(region))).isEqualTo(thief)
    }

    @Test
    fun `W17 임대를 잃은 실행이 아직 공급사를 부르기 전이면 부르지 않는다`() {
        val busy = RegionId("$region-busy")
        val queued = RegionId("$region-queued")
        val properties = listOf(busy to S1, queued to S2).flatMap { (r, s) -> (0 until 3).map { property(it, listOf(s), r) } }
        val h = harness(properties = properties, props = ListWaitProperties(reflectPollMs = 10, leaseMs = 300, threads = 1))
        h.gateway.reply = { s, _ -> if (s == S1) Reply(delayMs = 700) else Reply() }
        val thief = "RUNNING|thief|1|-|-"

        val first = pool.submit(Callable { h.await(region = busy, maxWait = Duration.ofSeconds(5)) })
        awaitTrue { h.gateway.calls.isNotEmpty() }
        val second = pool.submit(Callable { h.await(region = queued, maxWait = Duration.ofSeconds(5)) })
        awaitTrue { redis.hasKey(h.key(queued)) == true }
        redis.opsForValue().set(h.key(queued), thief, Duration.ofSeconds(30))

        first.get(5, TimeUnit.SECONDS)
        assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(ListWaitOutcome.FAILED)
        assertThat(h.gateway.calls.map { it.supplierId }).containsOnly(S1)
        assertThat(redis.opsForValue().get(h.key(queued))).isEqualTo(thief)
    }

    @Test
    fun `W18 발행은 됐는데 반영기가 멈추면 상한 뒤 TIMED_OUT으로 끝나 키가 DONE이 되고 실행기 스레드가 풀린다`() {
        val other = RegionId("$region-other")
        val properties = listOf(region, other).flatMap { r -> (0 until 3).map { property(it, region = r) } }
        val h = harness(properties = properties, props = ListWaitProperties(waitCapMs = 300, reflectPollMs = 10, threads = 1))
        h.store.frozen = true

        val outcome = h.await(maxWait = Duration.ofSeconds(3))
        awaitTrue { redis.opsForValue().get(h.key(region))?.startsWith("DONE|") == true }

        assertThat(outcome).isEqualTo(ListWaitOutcome.TIMED_OUT)
        assertThat(redis.opsForValue().get(h.key(region))).endsWith("|TIMED_OUT")
        // 스레드가 하나뿐이므로 풀렸다면 다른 지역의 채우기가 호출까지 간다
        h.await(region = other, maxWait = Duration.ofSeconds(3))
        assertThat(h.gateway.calls).hasSize(2)
        h.store.thaw()
        assertThat(h.store.get(pid(0), ListWaitHarness.STAY, listOf(S1))).isNotEmpty()
    }

    @Test
    fun `합류한 요청은 폴링 간격이 남은 시간보다 길어도 상한에 깨어나고 상한 뒤의 완료는 받아들이지 않는다`() {
        val h = harness(props = ListWaitProperties(waitCapMs = 100, reflectPollMs = 1000))
        redis.opsForValue().set(h.key(region), other("RUNNING", "-"), Duration.ofSeconds(10))
        pool.submit {
            Thread.sleep(50)
            redis.opsForValue().set(h.key(region), other("DONE", "FILLED"), Duration.ofSeconds(10))
        }
        val started = System.nanoTime()

        val outcome = h.await(maxWait = Duration.ofMillis(100))

        assertThat(outcome).isEqualTo(ListWaitOutcome.TIMED_OUT)
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(400)
    }
}
