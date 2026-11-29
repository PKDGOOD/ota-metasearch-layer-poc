package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 09 문서 4절 합치기(작업 2-16)의 K17 ~ K21, K34 ~ K37. 진짜 Redis와 `flight:` 키를 쓴다. */
@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class RefetchFlightTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val s1 = SUPPLIER_S1
    private val stale = Duration.ofHours(3)

    @BeforeEach
    fun cleanKeys() {
        redis.keys("flight:*").takeIf { it.isNotEmpty() }?.let(redis::delete)
    }

    /** 같은 Redis를 쓰는 인스턴스 하나. 인스턴스마다 게이트웨이와 저장소가 따로다. */
    private fun instance(
        waitCapMs: Long = 400,
        flightLeaseMs: Long = 2000,
        executor: Executor = ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS, ArrayBlockingQueue(2000)),
    ) = RefetchFixture(
        waitCapMs = waitCapMs,
        executor = executor,
        flightStore = RedisFlightStore(redis, DetailProperties(flightLeaseMs = flightLeaseMs)),
        flightLeaseMs = flightLeaseMs,
    ).also { it.seed(it.stored(s1, "A", 150_000, stale)) }

    private fun key(f: RefetchFixture) = flightKey(f.p, s1, f.query)

    private fun slowOk(f: RefetchFixture, ms: Long) {
        f.gateway.respond = { sid, req, _ ->
            Thread.sleep(ms)
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 100_000, version = 10) })
        }
    }

    @Test
    fun `K17 - 같은 대상에 동시 요청 1000개가 와도 게이트웨이 호출은 한 번이고 모두 같은 결과다`() {
        val f = instance(waitCapMs = 1500)
        slowOk(f, 400)

        val views = Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            (1..1000).map { pool.submit<DetailView> { f.detail() } }.map { it.get() }
        }

        assertThat(f.gateway.calls).hasSize(1)
        assertThat(views.map { f.refetchOf(it, s1) }).containsOnly(RefetchOutcome.REFRESHED)
        assertThat(views.map { f.priceOf(it, s1) }).containsOnly(100_000L)
    }

    @Test
    fun `K17 - 요금 유형이 둘이면 호출은 유형마다 한 번씩이다`() {
        val f = RefetchFixture(
            rateTypes = listOf("A", "B"), waitCapMs = 1500, flightStore = RedisFlightStore(redis, DetailProperties()),
        )
        f.seed(f.stored(s1, "A", 150_000, stale), f.stored(s1, "B", 150_000, stale))
        slowOk(f, 300)

        Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            (1..100).map { pool.submit<DetailView> { f.detail() } }.forEach { it.get() }
        }

        assertThat(f.gateway.calls.map { it.request.rateType.value }).containsExactlyInAnyOrder("A", "B")
    }

    @Test
    fun `K18 - 다른 인스턴스의 키가 DONE으로 바뀌면 게이트웨이를 부르지 않고 REFRESHED다`() {
        val f = instance()
        redis.opsForValue().set(key(f), "RUNNING|other|1|-|-", Duration.ofSeconds(5))
        Thread.startVirtualThread {
            Thread.sleep(100)
            redis.opsForValue().set(key(f), "DONE|other|1|2|-", Duration.ofSeconds(5))
        }

        val view = f.detail()

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
        assertThat(f.meters.get("metasearchlayer_detail_refetch_total").tag("joined", "true").counter().count()).isEqualTo(1.0)
    }

    @Test
    fun `K19 - 다른 인스턴스의 키가 FAILED NO_BUDGET이면 곧바로 NO_BUDGET으로 돌아온다`() {
        val f = instance(waitCapMs = 1000)
        redis.opsForValue().set(key(f), "FAILED|other|1|2|NO_BUDGET", Duration.ofSeconds(5))

        val started = System.nanoTime()
        val view = f.detail()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
        assertThat(elapsedMs).isLessThan(200)
    }

    @Test
    fun `K19 - 키가 RUNNING에서 FAILED THROTTLED로 바뀌면 그 이유로 돌아온다`() {
        val f = instance(waitCapMs = 1000)
        redis.opsForValue().set(key(f), "RUNNING|other|1|-|-", Duration.ofSeconds(5))
        Thread.startVirtualThread {
            Thread.sleep(100)
            redis.opsForValue().set(key(f), "FAILED|other|1|2|THROTTLED", Duration.ofSeconds(5))
        }

        val view = f.detail()

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.THROTTLED)
    }

    @Test
    fun `합류한 키가 상한까지 RUNNING이면 TIMED_OUT, 끝나기 전에 사라지면 FAILED다`() {
        val f = instance(waitCapMs = 200)
        redis.opsForValue().set(key(f), "RUNNING|other|1|-|-", Duration.ofSeconds(5))

        assertThat(f.refetchOf(f.detail(), s1)).isEqualTo(RefetchOutcome.TIMED_OUT)

        redis.opsForValue().set(key(f), "RUNNING|other|1|-|-", Duration.ofMillis(100))
        assertThat(f.refetchOf(f.detail(), s1)).isEqualTo(RefetchOutcome.FAILED)
        assertThat(f.gateway.calls).isEmpty()
    }

    @Test
    fun `K20 - DONE 키가 남았고 저장값이 아직 반영 전이면 게이트웨이를 부르지 않고 REFRESHED다`() {
        val f = instance()
        redis.opsForValue().set(key(f), "DONE|other|1|2|-", Duration.ofSeconds(5))

        val view = f.detail()

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
    }

    @Test
    fun `소유자가 끝내면 flight 키는 DONE으로 짧게 남는다`() {
        val f = instance(waitCapMs = 1000)

        f.detail()

        val record = FlightRecord.parse(redis.opsForValue().get(key(f))!!)!!
        assertThat(record.state).isEqualTo(FlightState.DONE)
        assertThat(redis.getExpire(key(f), TimeUnit.MILLISECONDS)).isBetween(1L, 1000L)
    }

    @Test
    fun `소유자의 재조회가 NO_BUDGET으로 끝나면 키는 FAILED와 그 이유를 남긴다`() {
        val f = instance(waitCapMs = 1000)
        f.gateway.respond = { _, _, _ -> GatewayResult.NoBudget }

        f.detail()

        // 기다리는 요청은 이른 결과로 먼저 돌아오므로 키가 FAILED로 바뀌는 것은 그 뒤다(09 문서 4절)
        assertThat(eventually { redis.opsForValue().get(key(f))?.startsWith("FAILED|") == true }).isTrue()
        val record = FlightRecord.parse(redis.opsForValue().get(key(f))!!)!!
        assertThat(record.state).isEqualTo(FlightState.FAILED)
        assertThat(record.reason).isEqualTo(RefetchOutcome.NO_BUDGET)
    }

    @Test
    fun `K21 - 상세 재조회 중에 같은 대상의 refreshAll은 호출을 늘리지 않고 합류한다`() {
        val f = instance(waitCapMs = 1500)
        slowOk(f, 400)
        val detail = Thread.startVirtualThread { f.detail() }
        assertThat(eventually { redis.hasKey(key(f)) }).isTrue()

        val view = f.service.refreshAll(f.p, f.query)
        detail.join()

        assertThat(f.gateway.calls).hasSize(1)
        assertThat(f.gateway.calls[0].budgetClass).isEqualTo(BudgetClass.DETAIL)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
    }

    @Test
    fun `K21 - 결제 확인의 재조회가 진행 중이면 상세가 합류한다`() {
        val f = instance(waitCapMs = 1500)
        slowOk(f, 400)
        val refresh = Thread.startVirtualThread { f.service.refreshAll(f.p, f.query) }
        assertThat(eventually { redis.hasKey(key(f)) }).isTrue()

        val view = f.detail()
        refresh.join()

        assertThat(f.gateway.calls).hasSize(1)
        assertThat(f.gateway.calls[0].budgetClass).isEqualTo(BudgetClass.CHECKOUT)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
    }

    @Test
    fun `K34 - 실행이 임대 시간의 몇 배 걸려도 키가 남아 다른 인스턴스가 새로 부르지 않는다`() {
        val owner = instance(waitCapMs = 1500, flightLeaseMs = 150)
        val other = instance(waitCapMs = 200, flightLeaseMs = 150)
        slowOk(owner, 700)
        val running = Thread.startVirtualThread { owner.detail() }
        assertThat(eventually { redis.hasKey(key(owner)) }).isTrue()
        Thread.sleep(400)

        val view = other.detail()
        running.join()

        assertThat(other.gateway.calls).isEmpty()
        assertThat(other.refetchOf(view, s1)).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(owner.gateway.calls).hasSize(1)
    }

    @Test
    fun `소유 인스턴스가 연장을 멈추면 임대 시간 뒤 키가 사라진다`() {
        val store = RedisFlightStore(redis, DetailProperties(flightLeaseMs = 100))
        val key = "flight:{pLease}:S1:2026-12-10:2:2-0"
        assertThat(store.tryStart(key, FlightRecord(FlightState.RUNNING, "t", 1, null, null))).isTrue()

        assertThat(eventually { !redis.hasKey(key) }).isTrue()
    }

    @Test
    fun `K35 - 연장이 끊긴 뒤 다른 실행이 키를 다시 잡으면 원래 실행의 finish와 renew는 0이고 새 키가 그대로다`() {
        val store = RedisFlightStore(redis, DetailProperties(flightLeaseMs = 2000))
        val key = "flight:{pK35}:S1:2026-12-10:2:2-0"
        redis.delete(key)
        assertThat(store.tryStart(key, FlightRecord(FlightState.RUNNING, "old", 1, null, null))).isTrue()
        redis.delete(key)
        val fresh = FlightRecord(FlightState.RUNNING, "new", 2, null, null)
        assertThat(store.tryStart(key, fresh)).isTrue()

        val finished = store.finish(key, "old", FlightRecord(FlightState.DONE, "old", 1, 3, null), 1000)
        val renewed = store.renew(key, "old")

        assertThat(finished).isFalse()
        assertThat(renewed).isFalse()
        assertThat(redis.opsForValue().get(key)).isEqualTo(fresh.encode())
        assertThat(store.finish(key, "new", FlightRecord(FlightState.DONE, "new", 2, 3, null), 1000)).isTrue()
    }

    @Test
    fun `K36 - 대기열에서 꺼냈을 때 연장에 실패하면 게이트웨이를 부르지 않고 FAILED다`() {
        val queue = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(8))
        val block = CountDownLatch(1)
        queue.execute { block.await() }
        val f = instance(waitCapMs = 1000, executor = queue)
        Thread.startVirtualThread {
            eventually { redis.hasKey(key(f)) }
            redis.delete(key(f))
            block.countDown()
        }

        val view = f.detail()

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)
        queue.shutdown()
    }

    @Test
    fun `K37 - 재조회한 요청 하나만 called true고 합류와 NO_BUDGET은 false다 refreshAll은 세지 않는다`() {
        val f = instance(waitCapMs = 1500)
        val stayX = f.query
        val stayY = StayQuery.parse("2026-12-11:2:2-0")
        f.gateway.respond = { sid, req, _ ->
            if (req.stay == stayY) {
                GatewayResult.NoBudget
            } else {
                Thread.sleep(400)
                GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 100_000, version = 10) })
            }
        }
        val first = Thread.startVirtualThread { f.service.detail(f.p, stayX, "c-1") }
        assertThat(eventually { redis.hasKey(key(f)) }).isTrue()
        val second = Thread.startVirtualThread { f.service.detail(f.p, stayX, "c-2") }
        val third = Thread.startVirtualThread { f.service.detail(f.p, stayY, "c-3") }
        listOf(first, second, third).forEach { it.join() }
        f.service.refreshAll(f.p, stayX)

        fun requests(called: String) =
            f.meters.find("metasearchlayer_detail_requests_total").tag("called", called).counter()?.count() ?: 0.0
        assertThat(requests("true")).isEqualTo(1.0)
        assertThat(requests("false")).isEqualTo(2.0)
    }

    @Test
    fun `요금 유형 A는 NoBudget이고 B는 느린 호출이면 곧바로 NO_BUDGET이고 그 사이 새 요청은 새 호출 없이 합류한다`() {
        val f = RefetchFixture(
            rateTypes = listOf("A", "B"), waitCapMs = 1500, flightStore = RedisFlightStore(redis, DetailProperties()),
        )
        f.seed(f.stored(s1, "A", 150_000, stale), f.stored(s1, "B", 150_000, stale))
        f.gateway.respond = { sid, req, _ ->
            if (req.rateType.value == "A") {
                GatewayResult.NoBudget
            } else {
                Thread.sleep(700)
                GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 100_000, version = 10) })
            }
        }

        val started = System.nanoTime()
        val first = f.detail()
        val firstMs = (System.nanoTime() - started) / 1_000_000
        // 키 갱신은 기다리는 요청을 깨운 뒤에 한다
        assertThat(eventually { redis.opsForValue().get(key(f))?.endsWith("|NO_BUDGET") == true }).isTrue()
        val running = FlightRecord.parse(redis.opsForValue().get(key(f))!!)!!
        val secondStarted = System.nanoTime()
        val second = f.detail()
        val secondMs = (System.nanoTime() - secondStarted) / 1_000_000

        assertThat(f.refetchOf(first, s1)).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(firstMs).isLessThan(400)
        assertThat(running.state).isEqualTo(FlightState.RUNNING)
        assertThat(running.reason).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(redis.getExpire(key(f), TimeUnit.MILLISECONDS)).isGreaterThan(0)
        assertThat(f.refetchOf(second, s1)).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(secondMs).isLessThan(400)
        assertThat(f.gateway.calls.map { it.request.rateType.value }).containsExactlyInAnyOrder("A", "B")

        // 나간 호출은 끝까지 가서 발행되고, 끝나면 키가 FAILED NO_BUDGET으로 바뀐다
        assertThat(eventually(3000) { f.publisher.published.any { it.rateType.value == "B" } }).isTrue()
        assertThat(
            eventually {
                FlightRecord.parse(redis.opsForValue().get(key(f)) ?: "")?.let { it.state == FlightState.FAILED && it.reason == RefetchOutcome.NO_BUDGET } == true
            },
        ).isTrue()
    }

    @Test
    fun `원격 합류자는 RUNNING 키의 reason이 NO_BUDGET이면 키가 끝나기를 기다리지 않고 NO_BUDGET으로 돌아온다`() {
        val f = instance(waitCapMs = 1000)
        redis.opsForValue().set(key(f), "RUNNING|other|1|-|NO_BUDGET", Duration.ofSeconds(5))

        val started = System.nanoTime()
        val view = f.detail()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
        assertThat(elapsedMs).isLessThan(200)
    }

    @Test
    fun `renew 스크립트는 earlyReason이 있으면 RUNNING인 채로 reason만 바꾸고 없으면 reason을 그대로 둔다`() {
        val store = RedisFlightStore(redis, DetailProperties(flightLeaseMs = 3000))
        val key = "flight:{pEarly}:S1:2026-12-10:2:2-0"
        redis.delete(key)
        assertThat(store.tryStart(key, FlightRecord(FlightState.RUNNING, "t", 7, null, null))).isTrue()

        assertThat(store.renew(key, "other", RefetchOutcome.NO_BUDGET)).isFalse()
        assertThat(FlightRecord.parse(redis.opsForValue().get(key)!!)!!.reason).isNull()
        assertThat(store.renew(key, "t", RefetchOutcome.NO_BUDGET)).isTrue()
        assertThat(redis.opsForValue().get(key)).isEqualTo("RUNNING|t|7|-|NO_BUDGET")
        assertThat(store.renew(key, "t")).isTrue()

        assertThat(redis.opsForValue().get(key)).isEqualTo("RUNNING|t|7|-|NO_BUDGET")
        assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isBetween(1L, 3000L)
    }

    @Test
    fun `find가 읽은 RUNNING NO_BUDGET 이른 결과는 그 사이 키가 사라져도 FAILED로 바뀌지 않는다`() {
        val real = RedisFlightStore(redis, DetailProperties())
        var reads = 0
        val expiring = object : FlightStore by real {
            override fun read(key: String) = if (reads++ == 0) real.read(key) else null
        }
        val f = RefetchFixture(waitCapMs = 400, flightStore = expiring)
        f.seed(f.stored(s1, "A", 150_000, stale))
        redis.opsForValue().set(key(f), "RUNNING|other|1|-|NO_BUDGET", Duration.ofSeconds(5))

        val view = f.detail()

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.NO_BUDGET)
    }

    @Test
    fun `find가 읽은 DONE 결과는 그 사이 키가 사라져도 FAILED로 바뀌지 않는다`() {
        val real = RedisFlightStore(redis, DetailProperties())
        var reads = 0
        val expiring = object : FlightStore by real {
            override fun read(key: String) = if (reads++ == 0) real.read(key) else null
        }
        val f = RefetchFixture(waitCapMs = 400, flightStore = expiring)
        f.seed(f.stored(s1, "A", 150_000, stale))
        redis.opsForValue().set(key(f), "DONE|other|1|2|-", Duration.ofSeconds(5))

        val view = f.detail()

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
    }
}
