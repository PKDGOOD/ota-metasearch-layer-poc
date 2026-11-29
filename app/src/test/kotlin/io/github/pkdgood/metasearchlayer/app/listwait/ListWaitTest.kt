package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.app.catalog.Cursor
import io.github.pkdgood.metasearchlayer.app.catalog.S1
import io.github.pkdgood.metasearchlayer.app.catalog.S2
import io.github.pkdgood.metasearchlayer.app.catalog.available
import io.github.pkdgood.metasearchlayer.app.catalog.option
import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 리스트 대기(06 문서 1.2)의 W1 ~ W13, W15. 진짜 Redis와 진짜 [RedisListWait]을 쓴다. */
@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class ListWaitTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val region = RegionId("rg-${UUID.randomUUID().toString().take(8)}")
    private val harnesses = mutableListOf<ListWaitHarness>()

    @AfterEach
    fun closeAll() = harnesses.forEach { it.close() }

    private fun harness(
        properties: List<PropertyInfo> = (0 until 5).map { property(it, region = region) },
        capabilities: Map<io.github.pkdgood.metasearchlayer.core.model.SupplierId, io.github.pkdgood.metasearchlayer.core.supplier.Capabilities> =
            mapOf(S1 to caps()),
        props: ListWaitProperties = ListWaitProperties(reflectPollMs = 10),
        queueCapacity: Int = RedisListWait.QUEUE_CAPACITY,
        publishTimeoutMs: Long = RedisListWait.DEFAULT_PUBLISH_TIMEOUT_MS,
    ) = ListWaitHarness(redis, properties, capabilities, props, queueCapacity, publishTimeoutMs).also { harnesses += it }

    private fun ListWaitHarness.get(region: RegionId = this@ListWaitTest.region, extra: String = ""): Pair<List<String>, Long> {
        val started = System.nanoTime()
        val body = fixture.list(query(region, extra)).andReturn().response.contentAsString
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        return Regex("\"propertyId\":\"([^\"]*)\"").findAll(body).map { it.groupValues[1] }.toList() to elapsedMs
    }

    /** MockMvc와 JIT의 첫 호출 비용이 시간 단언에 섞이지 않게 모르는 지역으로 한 번 부른다. */
    private fun ListWaitHarness.warmUp() {
        fixture.list(query(RegionId("rg-warm"))).andReturn()
    }

    private fun awaitTrue(timeoutMs: Long = 5000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "조건이 ${timeoutMs}ms 안에 참이 되지 않았다" }
            Thread.sleep(5)
        }
    }

    @Test
    fun `W1 빈 저장소의 첫 페이지는 200ms 뒤 Ok인 채우기를 기다려 채운 숙소를 싣는다`() {
        val h = harness()
        h.gateway.reply = { _, _ -> Reply(delayMs = 200) }

        val (items, _) = h.get()

        assertThat(items).isNotEmpty().isSubsetOf((0 until 5).map { pid(it).value })
        assertThat(h.listWait.outcomes).containsExactly(ListWaitOutcome.FILLED)
        assertThat(h.gateway.calls.map { it.supplierId }).containsExactly(S1)
    }

    @Test
    fun `W2 가짜 게이트웨이가 상한보다 늦으면 상한까지만 기다리고 TIMED_OUT, 늦게 온 결과는 나중에 반영된다`() {
        val h = harness(props = ListWaitProperties(waitCapMs = 300, reflectPollMs = 10))
        h.gateway.reply = { _, _ -> Reply(delayMs = 1200) }
        h.warmUp()

        val (items, elapsedMs) = h.get()

        assertThat(items).isEmpty()
        assertThat(h.listWait.outcomes).containsExactly(ListWaitOutcome.TIMED_OUT)
        assertThat(elapsedMs).isLessThanOrEqualTo(300 + 100)
        awaitTrue { h.store.get(pid(0), ListWaitHarness.STAY, listOf(S1)).isNotEmpty() }
    }

    @Test
    fun `W3 몫이 없으면 NO_BUDGET으로 기다리지 않고 어댑터를 부르지 않으며 빈 items다`() {
        val h = harness()
        h.gateway.reply = { _, _ -> Reply(kind = Reply.Kind.NO_BUDGET) }
        h.warmUp()

        val (items, elapsedMs) = h.get()
        val (_, recentMs) = h.get()

        assertThat(items).isEmpty()
        assertThat(h.listWait.outcomes).containsExactly(ListWaitOutcome.NO_BUDGET, ListWaitOutcome.RECENT)
        assertThat(h.gateway.adapterCalls).isZero()
        assertThat(elapsedMs).isLessThanOrEqualTo(recentMs + 50)
    }

    @Test
    fun `W4 저장소에 값이 있어 첫 페이지가 비지 않으면 ListWait을 부르지 않는다`() {
        val h = harness()
        h.store.apply(observationOf(h, pid(0)))

        val (items, _) = h.get()

        assertThat(items).containsExactly(pid(0).value)
        assertThat(h.listWait.calls).isEmpty()
        assertThat(h.gateway.calls).isEmpty()
    }

    @Test
    fun `W5 커서를 준 요청의 페이지가 비어도 ListWait을 부르지 않는다`() {
        val h = harness(properties = (0 until 50).map { property(it, region = region) })
        h.store.apply(observationOf(h, pid(0)))

        val (items, _) = h.get(extra = "&cursor=${Cursor.encode(10)}")

        assertThat(items).isEmpty()
        assertThat(h.listWait.calls).isEmpty()
        assertThat(h.gateway.calls).isEmpty()
    }

    @Test
    fun `W6 같은 조합의 첫 페이지 요청 100개가 동시에 와도 호출은 공급사 곱하기 요금 유형 수만큼이고 모두 같은 숙소를 싣는다`() {
        val h = harness(capabilities = mapOf(S1 to caps(250, "A", "B")))
        h.gateway.reply = { _, _ -> Reply(delayMs = 200) }
        h.warmUp()
        val pool = Executors.newFixedThreadPool(100)
        val gate = CountDownLatch(1)

        val results = (1..100).map { pool.submit<List<String>> { gate.await(); h.get().first } }
        gate.countDown()
        val items = results.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()

        assertThat(h.gateway.calls).hasSize(2)
        assertThat(items.first()).isNotEmpty()
        assertThat(items.toSet()).hasSize(1)
    }

    @Test
    fun `W7 DONE 기록이 남은 조합의 첫 페이지가 또 비면 RECENT이고 호출하지 않는다`() {
        val h = harness()
        h.get()
        h.store.clear()
        val callsBefore = h.gateway.calls.size

        val (items, _) = h.get()

        assertThat(items).isEmpty()
        assertThat(h.listWait.outcomes).containsExactly(ListWaitOutcome.FILLED, ListWaitOutcome.RECENT)
        assertThat(h.gateway.calls).hasSize(callsBefore)
    }

    @Test
    fun `W8 Failed면 FAILED가 곧바로 돌아오고 retry-after 안에서는 RECENT, 지나면 다시 채운다`() {
        val h = harness(props = ListWaitProperties(reflectPollMs = 10, retryAfterMs = 400))
        h.gateway.reply = { _, _ -> Reply(kind = Reply.Kind.FAILED) }
        h.warmUp()

        val (_, failedMs) = h.get()
        h.get()
        val callsInWindow = h.gateway.calls.size
        awaitTrue { redis.hasKey(h.key(region)) != true }
        h.get()

        assertThat(failedMs).isLessThan(200)
        assertThat(h.listWait.outcomes)
            .containsExactly(ListWaitOutcome.FAILED, ListWaitOutcome.RECENT, ListWaitOutcome.FAILED)
        assertThat(callsInWindow).isEqualTo(1)
        assertThat(h.gateway.calls).hasSize(2)
    }

    @Test
    fun `W9 게이트웨이는 요청 스레드가 아닌 스레드에서, 탐색 표시 없이 불린다`() {
        val h = harness()
        h.gateway.reply = { _, _ -> Reply(delayMs = 50) }

        h.get()

        assertThat(h.gateway.calls).isNotEmpty()
        assertThat(h.gateway.calls.map { it.thread }).doesNotContain(Thread.currentThread())
        assertThat(h.gateway.calls.map { it.marker }).containsOnlyNulls()
    }

    @Test
    fun `W10 묶음 250에 요금 유형 둘인 공급사와 묶음 1에 요금 유형 하나인 공급사면 호출 3번에 상위 250개와 상위 1개다`() {
        // 숙소 300개를 S1이 모두 팔고, S2는 순위 5 이상의 숙소만 판다.
        val properties = (0 until 300).map { property(it, if (it >= 5) listOf(S1, S2) else listOf(S1), region) }
        val h = harness(
            properties = properties,
            capabilities = mapOf(S1 to caps(250, "A", "B"), S2 to caps(1, "A")),
        )

        h.get()

        assertThat(h.gateway.calls).hasSize(3)
        val s1 = h.gateway.calls.filter { it.supplierId == S1 }
        assertThat(s1.map { it.request.rateType.value }).containsExactlyInAnyOrder("A", "B")
        s1.forEach { assertThat(it.request.propertyIds).isEqualTo((0 until 250).map { i -> pid(i) }) }
        assertThat(h.gateway.calls.single { it.supplierId == S2 }.request.propertyIds).containsExactly(pid(5))
    }

    @Test
    fun `W11 요금 유형 A는 100ms, B는 상한보다 늦으면 A로 채운 숙소가 실리고 TIMED_OUT이다`() {
        val h = harness(
            capabilities = mapOf(S1 to caps(250, "A", "B")),
            props = ListWaitProperties(waitCapMs = 500, reflectPollMs = 10),
        )
        h.gateway.reply = { _, r -> if (r.rateType.value == "A") Reply(delayMs = 100) else Reply(delayMs = 3000) }

        val (items, _) = h.get()

        assertThat(items).isNotEmpty()
        assertThat(h.listWait.outcomes).containsExactly(ListWaitOutcome.TIMED_OUT)
    }

    @Test
    fun `W12 stars=5 필터로 첫 페이지가 비면 5성 숙소 중 상위를 채운다`() {
        val properties = (0 until 30).map { property(it, region = region, stars = 3 + it % 3) }
        val h = harness(properties = properties)

        val (items, _) = h.get(extra = "&stars=5")

        assertThat(h.gateway.calls.single().request.propertyIds)
            .isEqualTo((0 until 30).filter { it % 3 == 2 }.map { pid(it) })
        assertThat(items).isNotEmpty().allMatch { it.removePrefix("p").toInt() % 3 == 2 }
        assertThat(h.listWait.calls.single().filter.stars).containsExactly(5)
    }

    @Test
    fun `W13 채우기의 호출은 LIST_WAIT 등급이고 관측의 source는 SYNC다`() {
        val h = harness()

        h.get()

        assertThat(h.gateway.calls.map { it.budgetClass }).containsOnly(BudgetClass.LIST_WAIT)
        assertThat(h.gateway.calls.map { it.request.source }).containsOnly(ObservationSource.SYNC)
        assertThat(h.store.published.map { it.source }).containsOnly(ObservationSource.SYNC)
    }

    @Test
    fun `W15 실행기 대기열이 가득 차면 FAILED가 곧바로 돌아온다`() {
        val regions = (1..3).map { RegionId("$region-$it") }
        val properties = regions.flatMap { r -> (0 until 3).map { property(it, region = r) } }
        val h = harness(
            properties = properties,
            props = ListWaitProperties(waitCapMs = 500, reflectPollMs = 10, threads = 1),
            queueCapacity = 1,
        )
        h.gateway.reply = { _, _ -> Reply(delayMs = 1500) }
        val pool = Executors.newFixedThreadPool(2)
        // 작업자 하나가 첫 지역을 채우는 중이고, 둘째 지역이 대기열을 채운다.
        val first = pool.submit { h.get(regions[0]) }
        awaitTrue { h.gateway.calls.isNotEmpty() }
        val second = pool.submit { h.get(regions[1]) }
        awaitTrue { redis.hasKey(h.key(regions[1])) == true }
        Thread.sleep(100)

        val (_, rejectedMs) = h.get(regions[2])

        assertThat(h.listWait.outcomes).contains(ListWaitOutcome.FAILED)
        assertThat(rejectedMs).isLessThan(300)
        first.get(5, TimeUnit.SECONDS)
        second.get(5, TimeUnit.SECONDS)
        pool.shutdown()
    }

    @Test
    fun `listwait enabled=false면 DISABLED이고 호출 없이 1단계처럼 빈 items를 돌려준다`() {
        val h = harness(props = ListWaitProperties(enabled = false))

        val (items, _) = h.get()

        assertThat(items).isEmpty()
        assertThat(h.listWait.outcomes).containsExactly(ListWaitOutcome.DISABLED)
        assertThat(h.gateway.calls).isEmpty()
    }

    @Test
    fun `대기한 요청은 리스트 대기 지표를 남기고 기다리지 않은 요청은 대기 시간 지표를 남기지 않는다`() {
        val h = harness()

        h.get()
        h.store.clear()
        h.get()

        assertThat(h.meters.get("metasearchlayer_list_wait_total").tag("outcome", "FILLED").counter().count()).isEqualTo(1.0)
        assertThat(h.meters.get("metasearchlayer_list_wait_total").tag("outcome", "RECENT").counter().count()).isEqualTo(1.0)
        assertThat(h.meters.get("metasearchlayer.list.wait").timer().count()).isEqualTo(1)
        assertThat(h.fixture.meters.get("metasearchlayer.list").timer().count()).isEqualTo(2)
        assertThat(h.fixture.meters.get("metasearchlayer.list.nowait").timer().count()).isEqualTo(1)
    }

    @Test
    fun `지표는 Prometheus에서 list_wait_total과 list_wait_seconds라는 이름으로 나온다`() {
        val h = harness()

        h.get()

        val scrape = h.meters.scrape()
        assertThat(scrape).contains("metasearchlayer_list_wait_total{outcome=\"FILLED\"")
        assertThat(scrape).contains("metasearchlayer_list_wait_seconds_count")
    }

    @Test
    fun `느린 호출과 느린 발행이 각자 한도 안이면 합쳐서 호출 시한을 넘어도 채우기는 성공한다`() {
        val h = harness(props = ListWaitProperties(waitCapMs = 300, fetchTimeoutMs = 300, reflectPollMs = 10))
        h.gateway.reply = { _, _ -> Reply(delayMs = 200) }
        h.store.publishDelayMs = 700

        val outcome = h.impl.await(region, ListWaitHarness.STAY, ListFilter.NONE, java.time.Duration.ofSeconds(5))

        assertThat(outcome).isEqualTo(ListWaitOutcome.FILLED)
    }

    @Test
    fun `호출 셋이 모두 멈춰도 작업자는 한 번의 허용 시간 안에 끝나고 FAILED다`() {
        val h = harness(
            capabilities = mapOf(S1 to caps(250, "A", "B", "C")),
            props = ListWaitProperties(waitCapMs = 100, fetchTimeoutMs = 200, reflectPollMs = 10),
            publishTimeoutMs = 100,
        )
        h.gateway.reply = { _, _ -> Reply(delayMs = 5000) }
        val started = System.nanoTime()

        val outcome = h.impl.await(region, ListWaitHarness.STAY, ListFilter.NONE, java.time.Duration.ofSeconds(5))

        // 허용 시간은 200 + 100 + 100 = 400ms. 호출마다 새 시한을 잡으면 1200ms가 걸린다.
        assertThat(outcome).isEqualTo(ListWaitOutcome.FAILED)
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(800)
    }

    private fun observationOf(h: ListWaitHarness, id: io.github.pkdgood.metasearchlayer.core.model.PropertyId) =
        io.github.pkdgood.metasearchlayer.core.model.Observation(
            S1, id, ListWaitHarness.STAY, io.github.pkdgood.metasearchlayer.core.model.RateType("A"),
            io.github.pkdgood.metasearchlayer.core.model.StockState.AVAILABLE,
            listOf(option(id, 100_000)), 1, java.time.Instant.EPOCH, ObservationSource.SYNC,
        )
}
