package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class SyncWorkerTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private val clock = MutableClock(now)
    private val sid = SupplierId("S-${UUID.randomUUID()}")
    private val region = RegionId("rg-${UUID.randomUUID()}")
    private val gateway = FakeGateway()
    private val publisher = FakePublisher()
    private val meters = SimpleMeterRegistry()
    private val queue = SyncQueue(redis)
    private val fetcher = CellFetcher(gateway, publisher, meters, Duration.ofSeconds(5))

    private fun worker(props: SyncProperties = SyncProperties()) = SyncWorker(queue, fetcher, gateway, props, clock)

    /** 숙소 [count]개를 모두 지금 마감으로 items에 넣는다. 일정 계산 결과(Y1)와 같다. */
    private fun seedItems(count: Int, props: SyncProperties = SyncProperties()) {
        val catalog = FakeCatalog(mapOf(region to properties(region, count, listOf(sid))))
        UniformScheduler(
            redis, queue, FakeSeenStays(listOf(region to STAY)), catalog, FakePriceStore(), gateway,
            FakeBudgetReader(), FakeDemandSignals(), FakeChangeRates(), props, clock, "test",
        )
            .runOnce(sid)
    }

    private fun items() = redis.opsForZSet().rangeWithScores(SyncKeys.items(sid, STAY.key), 0, -1).orEmpty()
        .associate { PropertyId(it.value!!) to it.score!!.toLong() }

    private fun cellScore() = redis.opsForZSet().score(SyncKeys.cells(sid), STAY.key)?.toLong()

    @Test
    fun `Y2 묶음 채우기를 켜면 호출 한 번에 묶음 크기만큼의 숙소가 실린다`() {
        seedItems(600)

        worker().runOnce(sid)

        assertThat(gateway.calls).hasSize(1)
        assertThat(gateway.calls.single().propertyIds).hasSize(250)
        assertThat(publisher.published).hasSize(250)
        assertThat(items()).hasSize(350)
        assertThat(meters.summary("metasearchlayer_sync_items_per_call", "sid", sid.value).totalAmount()).isEqualTo(250.0)
    }

    @Test
    fun `Y3 묶음 채우기를 끄면 호출 한 번에 숙소 하나가 실린다`() {
        seedItems(600)

        worker(SyncProperties(packing = false)).runOnce(sid)

        assertThat(gateway.calls.single().propertyIds).hasSize(1)
        assertThat(items()).hasSize(599)
    }

    @Test
    fun `묶음에는 마감과 무관하게 이른 순으로 담긴다`() {
        seedItems(3)
        redis.opsForZSet().add(SyncKeys.items(sid, STAY.key), "p00000", now.plusSeconds(60).toEpochMilli().toDouble())
        gateway.caps = capabilities(batchSize = 2)

        worker().runOnce(sid)

        assertThat(gateway.calls.single().propertyIds.map { it.value }).containsExactly("p00001", "p00002")
        assertThat(items().keys.map { it.value }).containsExactly("p00000")
        assertThat(cellScore()).isEqualTo(now.plusSeconds(60).toEpochMilli())
    }

    @Test
    fun `마감이 지난 조합이 없으면 호출하지 않고 200ms 쉰다`() {
        seedItems(3)
        clock.now = now.minusSeconds(10)

        val pause = worker().runOnce(sid)

        assertThat(pause).isEqualTo(200)
        assertThat(gateway.calls).isEmpty()
        assertThat(items()).hasSize(3)
    }

    @Test
    fun `성공하면 꺼낸 숙소를 되돌리지 않고 마지막 숙소를 꺼내면 cells에서 조합이 사라진다`() {
        seedItems(3)

        val pause = worker().runOnce(sid)

        assertThat(pause).isEqualTo(0)
        assertThat(items()).isEmpty()
        assertThat(cellScore()).isNull()
    }

    @Test
    fun `Y5 예산이 없으면 꺼낸 숙소가 다시 마감 retry-delay 뒤로 items에 들어가고 500ms 쉰다`() {
        seedItems(3)
        gateway.respond = { GatewayResult.NoBudget }

        val pause = worker().runOnce(sid)

        assertThat(pause).isEqualTo(500)
        assertThat(items().values).containsOnly(now.toEpochMilli() + 5000)
        assertThat(items()).hasSize(3)
        assertThat(cellScore()).isEqualTo(now.toEpochMilli() + 5000)
    }

    @Test
    fun `한도 초과를 받으면 숙소를 되돌리고 2초 쉰다`() {
        seedItems(3)
        gateway.respond = { GatewayResult.Throttled(null) }

        val pause = worker().runOnce(sid)

        assertThat(pause).isEqualTo(2000)
        assertThat(items()).hasSize(3)
    }

    @Test
    fun `Y6 발행이 실패하면 꺼낸 숙소가 items에 다시 있다`() {
        seedItems(3)
        publisher.succeed = false

        worker().runOnce(sid)

        assertThat(items()).hasSize(3)
        assertThat(items().values).containsOnly(now.toEpochMilli() + 5000)
    }

    @Test
    fun `게이트웨이가 예외를 던져도 꺼낸 숙소를 되돌린다`() {
        seedItems(3)
        gateway.respond = { throw IllegalStateException("boom") }

        val pause = worker().runOnce(sid)

        assertThat(pause).isEqualTo(SyncWorker.ERROR_PAUSE_MS)
        assertThat(items()).hasSize(3)
    }

    @Test
    fun `되돌릴 때 이미 더 이른 마감으로 들어와 있는 숙소는 늦추지 않는다`() {
        seedItems(1)
        val ids = queue.pop(sid, STAY.key, 1)
        queue.schedule(sid, STAY.key, mapOf(ids.single() to now.toEpochMilli()))

        queue.requeue(sid, STAY.key, ids, now.toEpochMilli() + 5000)

        assertThat(items().getValue(ids.single())).isEqualTo(now.toEpochMilli())
    }

    @Test
    fun `Y7 숙소를 꺼낸 직후 워커가 죽어도 다음 일정 계산이 그 숙소를 다시 넣는다`() {
        seedItems(3)
        queue.pop(sid, STAY.key, 2)
        assertThat(items()).hasSize(1)

        seedItems(3)

        assertThat(items()).hasSize(3)
        assertThat(cellScore()).isEqualTo(now.toEpochMilli())
    }

    @Test
    fun `Y8 워커 넷이 동시에 같은 조합을 처리해도 같은 숙소가 두 번 꺼내지지 않는다`() {
        seedItems(600)
        val pool = Executors.newFixedThreadPool(4)

        val popped = (1..4).map {
            pool.submit(Callable {
                buildList {
                    while (true) {
                        val ids = queue.pop(sid, STAY.key, 7)
                        if (ids.isEmpty()) break
                        addAll(ids)
                    }
                }
            })
        }.flatMap { it.get() }
        pool.shutdown()

        assertThat(popped).hasSize(600)
        assertThat(popped.toSet()).hasSize(600)
        assertThat(items()).isEmpty()
        assertThat(cellScore()).isNull()
    }

    @Test
    fun `비어 있는 조합에서 꺼내면 빈 목록을 돌려준다`() {
        assertThat(queue.pop(sid, STAY.key, 5)).isEmpty()
    }
}
