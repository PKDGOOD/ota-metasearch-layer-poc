package io.github.pkdgood.metasearchlayer.app.detail

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.github.pkdgood.metasearchlayer.app.catalog.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.sync.ChangeRates
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 09 문서 3절 "요청 하나의 마감"(작업 2-15). 느린 Redis 단계가 있어도 응답은 `wait-cap + tail` 안에 나간다. */
class RequestDeadlineTest {
    private val s1 = SUPPLIER_S1
    private val p = pid(1)
    private val query = DetailApiFixture.STAY

    private val logger = LoggerFactory.getLogger(RequestDeadline::class.java) as Logger
    private val logs = ListAppender<ILoggingEvent>()

    @BeforeEach
    fun attach() {
        logs.start()
        logger.addAppender(logs)
    }

    @AfterEach
    fun detach() {
        logger.detachAppender(logs)
    }

    private class SlowRates(private val delayMs: Long) : ChangeRates {
        override fun perSec(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): Double {
            Thread.sleep(delayMs)
            return perHour(0.05)
        }

        override fun perSecMany(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>) =
            propertyIds.associateWith { perSec(supplierId, it, stay) }
    }

    /** 요청 스레드 쪽(가상 스레드) 두 번째 읽기부터 늦다. 재조회 실행기(플랫폼 스레드)의 반영 확인은 늦지 않다. */
    private class SlowSecondRead(private val base: MapPriceStore, private val delayMs: Long) : PriceStore by base {
        private val stageReads = AtomicInteger()

        override fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>) =
            base.get(propertyId, stay, suppliers).also {
                if (Thread.currentThread().isVirtual && stageReads.incrementAndGet() >= 2) Thread.sleep(delayMs)
            }
    }

    private inner class Rig(
        waitCapMs: Long = 200,
        tailMs: Long = 50,
        rates: ChangeRates = FixedRates(perHour(0.05)),
        slowSecondReadMs: Long = 0,
        flightStore: FlightStore = MemoryFlightStore(),
        cap: ClientRefetchCap = UnlimitedCap,
    ) {
        val base = MapPriceStore()
        val gateway = FakeDetailGateway()
        val props = DetailProperties(waitCapMs = waitCapMs, tailMs = tailMs, reflectPollMs = 10)
        private val store: PriceStore = if (slowSecondReadMs > 0) SlowSecondRead(base, slowSecondReadMs) else base
        val service = buildDetailService(
            FakeCatalog(listOf(property(1, listOf(s1)))), store, RecordingDemand(), gateway, ApplyingPublisher(base), rates, props,
            fixedClock(), SimpleMeterRegistry(), ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, ArrayBlockingQueue(16)),
            flightStore, EmptyPiggybackQueue, cap,
        ).also {
            base.put(p, stay(s1, "A" to rate(opt(p, 1, 1, "A", 150_000).copy(version = 5), version = 5, requestedAt = NOW.minus(Duration.ofHours(3)))))
        }

        /** (응답, 걸린 시간 ms) */
        fun detail(): Pair<DetailView, Long> {
            val begin = System.nanoTime()
            val view = service.detail(p, query, "c-1")
            return view to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
        }
    }

    private fun DetailView.outcome() = suppliers.single().refetch

    private fun DetailView.price() = suppliers.single().stay.byRateType.values.single().options.single().totalMinor

    private val limitMs = 200 + 50 + 150L

    @Test
    fun `ChangeRates 읽기가 느리면 그 공급사는 재조회를 시작하지 않고 TIMED_OUT으로 저장값을 돌려준다`() {
        val rig = Rig(rates = SlowRates(2000))

        val (view, elapsedMs) = rig.detail()

        assertThat(rig.gateway.calls).isEmpty()
        assertThat(view.outcome()).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(view.price()).isEqualTo(150_000)
        assertThat(elapsedMs).isLessThan(limitMs)
    }

    @Test
    fun `flight 키 읽기가 느리면 재조회를 시작하지 않고 TIMED_OUT이다`() {
        val real = MemoryFlightStore()
        val slow = object : FlightStore by real {
            override fun read(key: String): FlightRecord? {
                Thread.sleep(2000)
                return real.read(key)
            }
        }
        val rig = Rig(flightStore = slow)

        val (view, elapsedMs) = rig.detail()

        assertThat(rig.gateway.calls).isEmpty()
        assertThat(view.outcome()).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(elapsedMs).isLessThan(limitMs)
    }

    @Test
    fun `클라이언트 상한 INCR이 느리면 재조회를 시작하지 않고 TIMED_OUT이다`() {
        val slowCap = object : ClientRefetchCap {
            override fun tryAcquire(clientId: String): Boolean {
                Thread.sleep(2000)
                return true
            }
        }
        val rig = Rig(cap = slowCap)

        val (view, elapsedMs) = rig.detail()

        assertThat(rig.gateway.calls).isEmpty()
        assertThat(view.outcome()).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(elapsedMs).isLessThan(limitMs)
    }

    @Test
    fun `flight 키 잡기가 느리면 TIMED_OUT으로 응답하고 응답은 마감 안에 나간다`() {
        val real = MemoryFlightStore()
        val slow = object : FlightStore by real {
            override fun tryStart(key: String, record: FlightRecord): Boolean {
                Thread.sleep(2000)
                return real.tryStart(key, record)
            }
        }
        val rig = Rig(flightStore = slow)

        val (view, elapsedMs) = rig.detail()

        assertThat(view.outcome()).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(elapsedMs).isLessThan(limitMs)
    }

    @Test
    fun `마감을 넘긴 뒤에야 flight 키를 잡으면 공급사를 부르지 않고 키를 FAILED로 끝낸다`() {
        val real = MemoryFlightStore()
        val acquired = java.util.concurrent.CountDownLatch(1)
        val slow = object : FlightStore by real {
            override fun tryStart(key: String, record: FlightRecord): Boolean {
                Thread.sleep(500)
                return real.tryStart(key, record).also { acquired.countDown() }
            }
        }
        val rig = Rig(flightStore = slow)

        val (view, elapsedMs) = rig.detail()
        assertThat(view.outcome()).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(elapsedMs).isLessThan(limitMs)
        assertThat(acquired.await(3, TimeUnit.SECONDS)).isTrue()

        assertThat(eventually { real.read(flightKey(p, s1, query)) == null }).isTrue()
        Thread.sleep(100)
        assertThat(rig.gateway.calls).isEmpty()
    }

    @Test
    fun `이른 NO_BUDGET은 키 갱신이 느려도 기다리는 요청을 먼저 깨운다`() {
        val real = MemoryFlightStore()
        val slowEarlyRenew = object : FlightStore by real {
            override fun renew(key: String, token: String, earlyReason: RefetchOutcome?): Boolean {
                if (earlyReason != null) Thread.sleep(1500)
                return real.renew(key, token, earlyReason)
            }
        }
        val rig = Rig(flightStore = slowEarlyRenew)
        rig.gateway.respond = { _, _, _ -> io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult.NoBudget }

        val (view, elapsedMs) = rig.detail()

        assertThat(view.outcome()).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(elapsedMs).isLessThan(120)
    }

    @Test
    fun `실행기가 가득 차 재조회가 곧바로 끝나도 느린 finish가 start의 반환을 막지 않는다`() {
        val real = MemoryFlightStore()
        val slowFinish = object : FlightStore by real {
            override fun finish(key: String, token: String, record: FlightRecord, ttlMs: Long): Boolean {
                Thread.sleep(1500)
                return real.finish(key, token, record, ttlMs)
            }
        }
        val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(1))
        val block = java.util.concurrent.CountDownLatch(1)
        repeat(2) { executor.execute { block.await() } }
        val base = MapPriceStore()
        val props = DetailProperties(waitCapMs = 200, reflectPollMs = 10)
        val gateway = FakeDetailGateway()
        val flights = RefetchFlights(
            slowFinish,
            Refetcher(gateway, ApplyingPublisher(base), base, props, executor, EmptyPiggybackQueue, SimpleMeterRegistry()),
            props, fixedClock(),
        )

        val begin = System.nanoTime()
        val flight = flights.start(s1, p, query, io.github.pkdgood.metasearchlayer.core.model.BudgetClass.DETAIL)
        val startMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
        block.countDown()
        executor.shutdown()
        flights.close()

        assertThat(startMs).isLessThan(300)
        assertThat(flight.joined).isFalse()
    }

    @Test
    fun `두 번째 읽기가 늦으면 첫 읽기 값으로 응답한다`() {
        val rig = Rig(slowSecondReadMs = 2000)

        val (view, elapsedMs) = rig.detail()

        assertThat(rig.gateway.calls).hasSize(1)
        assertThat(view.outcome()).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(view.price()).isEqualTo(150_000)
        assertThat(elapsedMs).isLessThan(limitMs)
    }

    @Test
    fun `재조회가 늦어도 기다림은 상한 D까지고 응답은 wait-cap과 tail 안에 나간다`() {
        val rig = Rig()
        rig.gateway.respond = { _, _, _ ->
            Thread.sleep(2000)
            io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult.NoBudget
        }

        val (view, elapsedMs) = rig.detail()

        assertThat(view.outcome()).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(elapsedMs).isBetween(190L, limitMs)
    }

    @Test
    fun `상한을 넘은 요청은 요청 ID와 단계별 경과 시간을 경고 로그로 남긴다`() {
        val rig = Rig(waitCapMs = 100, tailMs = 400, rates = SlowRates(3000))

        MDC.putCloseable(DefaultDetailService.REQUEST_ID_KEY, "req-77").use { rig.detail() }

        val warns = logs.list.filter { it.level.toString() == "WARN" }.map { it.formattedMessage }
        assertThat(warns).hasSize(1)
        assertThat(warns.single()).startsWith("[detail] 상한 초과: requestId=req-77 elapsedMs=")
        assertThat(warns.single()).contains("stages=").contains("read1=").contains("judge:S1=")
    }

    @Test
    fun `상한 안에 끝난 요청은 경고 로그를 남기지 않는다`() {
        val rig = Rig()

        rig.detail()

        assertThat(logs.list.filter { it.level.toString() == "WARN" }).isEmpty()
    }
}
