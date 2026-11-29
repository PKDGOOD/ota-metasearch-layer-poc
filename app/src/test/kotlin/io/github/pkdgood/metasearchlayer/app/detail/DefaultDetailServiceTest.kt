package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 09 문서 2, 3절의 K1 ~ K16, K38 ~ K40. 합치기, 끼워 싣기, 클라이언트 상한은 WP DETAIL2의 일이다. */
class DefaultDetailServiceTest {
    private val s1 = SUPPLIER_S1
    private val s2 = SUPPLIER_S2
    private val fresh = Duration.ofSeconds(10)
    private val stale = Duration.ofHours(3)

    // 판단 (2-14)

    @Test
    fun `K1 - 새 값이면 게이트웨이를 부르지 않고 NOT_NEEDED로 저장값을 돌려준다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, fresh))

        val view = f.detail()

        assertThat(f.gateway.calls).isEmpty()
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.NOT_NEEDED)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
    }

    @Test
    fun `K2 - 낡은 값이면 DETAIL 등급으로 게이트웨이를 부른다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale))

        f.detail()

        assertThat(f.gateway.calls).hasSize(1)
        assertThat(f.gateway.calls[0].budgetClass).isEqualTo(BudgetClass.DETAIL)
        assertThat(f.gateway.calls[0].request.propertyIds).containsExactly(f.p)
    }

    @Test
    fun `K3 - 저장값이 없으면 재조회하고 받은 값이 응답에 실린다`() {
        val f = RefetchFixture()

        val view = f.detail()

        assertThat(f.gateway.calls).hasSize(1)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(f.priceOf(view, s1)).isEqualTo(100_000)
    }

    @Test
    fun `K4 - 요금 유형 A, B 중 B만 저장돼 있으면 A와 B를 모두 부른다`() {
        val f = RefetchFixture(rateTypes = listOf("A", "B"))
        f.seed(f.stored(s1, "B", 150_000, fresh))

        f.detail()

        assertThat(f.gateway.calls.map { it.request.rateType.value }).containsExactlyInAnyOrder("A", "B")
    }

    @Test
    fun `K6 - 저장값이 품절이어도 낡았으면 재조회한다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale, state = StockState.SOLD_OUT))

        val view = f.detail()

        assertThat(f.gateway.calls).hasSize(1)
        assertThat(f.priceOf(view, s1)).isEqualTo(100_000)
    }

    @Test
    fun `K7 - 공급사 둘 중 낡은 쪽만 부르고 다른 쪽은 NOT_NEEDED다`() {
        val f = RefetchFixture(suppliers = listOf(s1, s2))
        f.seed(f.stored(s1, "A", 150_000, stale), f.stored(s2, "A", 160_000, fresh))

        val view = f.detail()

        assertThat(f.gateway.calls.map { it.supplierId }).containsExactly(s1)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(f.refetchOf(view, s2)).isEqualTo(RefetchOutcome.NOT_NEEDED)
        assertThat(f.priceOf(view, s2)).isEqualTo(160_000)
    }

    @Test
    fun `K38 - 같은 버전으로 답해도 확인 시각이 늦춰져 같은 상세를 곧바로 또 묻지 않는다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale, version = 5))
        f.gateway.respond = { sid, req, _ ->
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 150_000, version = 5, requestedAt = NOW) })
        }

        val first = f.detail()
        val second = f.detail()

        assertThat(f.refetchOf(first, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(first.suppliers.single().stay.confirmedAt).isEqualTo(NOW)
        assertThat(f.gateway.calls).hasSize(1)
        assertThat(f.refetchOf(second, s1)).isEqualTo(RefetchOutcome.NOT_NEEDED)
    }

    @Test
    fun `K39 - 재조회가 Failed이거나 발행이 실패하면 확인 시각이 그대로라 다시 재조회 대상이다`() {
        val failed = RefetchFixture()
        failed.seed(failed.stored(s1, "A", 150_000, stale))
        failed.gateway.respond = { _, _, _ -> GatewayResult.Failed(FailureKind.SERVER_ERROR, "500") }

        failed.detail()
        failed.detail()

        assertThat(failed.gateway.calls).hasSize(2)

        val unpublished = RefetchFixture()
        unpublished.seed(unpublished.stored(s1, "A", 150_000, stale))
        unpublished.publisher.succeed = false

        unpublished.detail()
        unpublished.detail()

        assertThat(unpublished.gateway.calls).hasSize(2)
    }

    // 실행 (2-15)

    @Test
    fun `K8 - 100ms 뒤 Ok면 REFRESHED이고 응답이 새 값이며 관측의 source는 DETAIL이다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale))
        f.gateway.respond = { sid, req, _ ->
            Thread.sleep(100)
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 99_000, version = 6) })
        }

        val view = f.detail()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(f.priceOf(view, s1)).isEqualTo(99_000)
        assertThat(f.publisher.published.map { it.source }).containsOnly(ObservationSource.DETAIL)
        assertThat(f.gateway.calls.single().budgetClass).isEqualTo(BudgetClass.DETAIL)
    }

    @Test
    fun `K9 - 공급사가 상한보다 늦으면 상한 더하기 100ms 안에 TIMED_OUT 저장값으로 답하고 늦은 관측은 그 뒤 발행된다`() {
        val f = RefetchFixture(waitCapMs = 200)
        f.seed(f.stored(s1, "A", 150_000, stale))
        val release = CountDownLatch(1)
        f.gateway.respond = { sid, req, _ ->
            release.await(5, TimeUnit.SECONDS)
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 99_000, version = 6) })
        }

        val started = System.nanoTime()
        val view = f.detail()
        val elapsed = Duration.ofNanos(System.nanoTime() - started)

        assertThat(elapsed).isLessThanOrEqualTo(Duration.ofMillis(300))
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.TIMED_OUT)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
        assertThat(f.publisher.published).isEmpty()

        release.countDown()

        assertThat(eventually { f.publisher.published.size == 1 }).isTrue()
    }

    @Test
    fun `K10 - NoBudget이면 기다리지 않고 NO_BUDGET 저장값으로 답한다`() {
        val f = RefetchFixture(waitCapMs = 1000)
        f.seed(f.stored(s1, "A", 150_000, stale))
        f.gateway.respond = { _, _, _ -> GatewayResult.NoBudget }

        val started = System.nanoTime()
        val view = f.detail()
        val elapsed = Duration.ofNanos(System.nanoTime() - started)

        assertThat(elapsed).isLessThan(Duration.ofMillis(300))
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
        assertThat(f.publisher.published).isEmpty()
    }

    @Test
    fun `K11 - Throttled는 THROTTLED, Failed는 FAILED로 저장값을 돌려준다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale))

        f.gateway.respond = { _, _, _ -> GatewayResult.Throttled(null) }
        val throttled = f.detail()
        f.gateway.respond = { _, _, _ -> GatewayResult.Failed(FailureKind.TIMEOUT, "느림") }
        val failed = f.detail()

        assertThat(f.refetchOf(throttled, s1)).isEqualTo(RefetchOutcome.THROTTLED)
        assertThat(f.refetchOf(failed, s1)).isEqualTo(RefetchOutcome.FAILED)
        assertThat(f.priceOf(throttled, s1)).isEqualTo(150_000)
        assertThat(f.priceOf(failed, s1)).isEqualTo(150_000)
    }

    @Test
    fun `K12 - 저장값이 없고 재조회가 실패하면 그 공급사는 응답에 없다`() {
        val f = RefetchFixture(suppliers = listOf(s1, s2))
        f.seed(f.stored(s2, "A", 160_000, fresh))
        f.gateway.respond = { _, _, _ -> GatewayResult.Failed(FailureKind.CONNECT, "연결 실패") }

        val view = f.detail()

        assertThat(view.suppliers.map { it.stay.supplierId }).containsExactly(s2)
    }

    @Test
    fun `K13 - 발행이 실패하면 FAILED이고 받은 값을 응답에 싣지 않는다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale))
        f.publisher.succeed = false
        f.gateway.respond = { sid, req, _ -> GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 99_000, version = 6) }) }

        val view = f.detail()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
    }

    @Test
    fun `K14 - 실행기 대기열이 가득 차면 곧바로 FAILED다`() {
        val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(1))
        val block = CountDownLatch(1)
        executor.execute { block.await() }
        executor.execute { block.await() }
        val f = RefetchFixture(waitCapMs = 1000, executor = executor)
        f.seed(f.stored(s1, "A", 150_000, stale))

        val started = System.nanoTime()
        val view = f.detail()
        val elapsed = Duration.ofNanos(System.nanoTime() - started)
        block.countDown()

        assertThat(elapsed).isLessThan(Duration.ofMillis(300))
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
        assertThat(f.gateway.calls).isEmpty()
        executor.shutdown()
    }

    @Test
    fun `K15 - Ok인데 대상 숙소의 관측이 없으면 FAILED이고 저장값은 바뀌지 않는다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale))
        f.gateway.respond = { sid, req, _ -> GatewayResult.Ok(listOf(observed(sid, pid(2), req, 1_000, version = 99))) }

        val view = f.detail()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)
        assertThat(f.priceOf(view, s1)).isEqualTo(150_000)
    }

    @Test
    fun `K16 - 게이트웨이를 부르는 스레드는 요청 스레드가 아니다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale))

        f.detail()

        assertThat(f.gateway.calls.single().thread).isNotSameAs(Thread.currentThread())
    }

    @Test
    fun `K40 - 같은 버전을 발행했는데 반영이 안 되면 기다리다 TIMED_OUT, 반영기가 처리하면 REFRESHED다`() {
        val late = RefetchFixture(waitCapMs = 200)
        late.seed(late.stored(s1, "A", 150_000, stale, version = 5))
        late.publisher.apply = false
        // 호출이 50ms 걸려야 반영 확인의 상한(발행 뒤 200ms)이 요청의 상한(받은 뒤 200ms)보다 확실히 늦다
        late.gateway.respond = { sid, req, _ ->
            Thread.sleep(50)
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 150_000, 5) })
        }

        val timedOut = late.detail()

        assertThat(late.refetchOf(timedOut, s1)).isEqualTo(RefetchOutcome.TIMED_OUT)

        val reflected = RefetchFixture(waitCapMs = 1000)
        reflected.seed(reflected.stored(s1, "A", 150_000, stale, version = 5))
        reflected.publisher.apply = false
        reflected.gateway.respond = { sid, req, _ ->
            val observations = req.propertyIds.map { observed(sid, it, req, 150_000, 5) }
            Thread { Thread.sleep(100); observations.forEach(reflected.store::apply) }.start()
            GatewayResult.Ok(observations)
        }

        val view = reflected.detail()

        assertThat(reflected.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(view.suppliers.single().stay.confirmedAt).isEqualTo(NOW)
    }

    // 2-15에서 함께 정하는 것

    @Test
    fun `요금 유형별 호출은 동시에 나간다`() {
        val f = RefetchFixture(rateTypes = listOf("A", "B"), waitCapMs = 1000)
        val barrier = CyclicBarrier(2)
        f.gateway.respond = { sid, req, _ ->
            barrier.await(2, TimeUnit.SECONDS)
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 99_000, version = 6) })
        }

        val view = f.detail()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(f.gateway.calls).hasSize(2)
    }

    @Test
    fun `요금 유형 중 하나라도 실패하면 NO_BUDGET, THROTTLED, FAILED 순으로 앞선 이유를 적고 성공한 유형은 반영된다`() {
        val f = RefetchFixture(rateTypes = listOf("A", "B"))
        f.gateway.respond = { sid, req, _ ->
            when (req.rateType.value) {
                "A" -> GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 99_000, version = 6) })
                else -> {
                    // NoBudget은 이른 결과로 곧바로 돌아가므로, A의 반영을 보려면 A가 반영된 뒤에 NoBudget을 돌려준다
                    eventually { f.store.get(f.p, f.query, listOf(s1)).containsKey(s1) }
                    GatewayResult.NoBudget
                }
            }
        }

        val view = f.detail()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.NO_BUDGET)
        assertThat(view.suppliers.single().stay.byRateType.keys).containsExactly(RateType("A"))
    }

    @Test
    fun `refreshAll은 판단을 건너뛰고 모든 공급사를 CHECKOUT 등급으로 부른다`() {
        val f = RefetchFixture(suppliers = listOf(s1, s2))
        f.seed(f.stored(s1, "A", 150_000, fresh), f.stored(s2, "A", 160_000, fresh))

        val view = f.service.refreshAll(f.p, f.query)

        assertThat(f.gateway.calls.map { it.supplierId }).containsExactlyInAnyOrder(s1, s2)
        assertThat(f.gateway.calls.map { it.budgetClass }).containsOnly(BudgetClass.CHECKOUT)
        assertThat(f.publisher.published.map { it.source }).containsOnly(ObservationSource.CHECKOUT)
        assertThat(view.suppliers.map { it.refetch }).containsOnly(RefetchOutcome.REFRESHED)
        assertThat(f.meters.find("metasearchlayer_detail_requests_total").counters()).isEmpty()
        assertThat(f.demand.entries).isEmpty()
    }

    @Test
    fun `모르는 숙소는 UnknownProperty다`() {
        val f = RefetchFixture()

        org.junit.jupiter.api.assertThrows<UnknownProperty> { f.service.detail(pid(99), f.query, "c") }
        org.junit.jupiter.api.assertThrows<UnknownProperty> { f.service.refreshAll(pid(99), f.query) }
    }

    @Test
    fun `재조회 후 저장소를 다시 읽지 못하면 StoreUnavailable이다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, stale))
        f.gateway.respond = { sid, req, _ ->
            f.store.failure = IllegalStateException("redis down")
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 99_000, 6) })
        }

        org.junit.jupiter.api.assertThrows<StoreUnavailable> { f.detail() }
    }

    // 지표 (09 문서 8절)

    @Test
    fun `상세 요청 지표는 어댑터까지 간 요청만 called true로 센다`() {
        val f = RefetchFixture()
        f.seed(f.stored(s1, "A", 150_000, fresh))
        f.detail()
        f.seed(f.stored(s1, "A", 150_000, stale))
        f.detail()
        f.seed(f.stored(s1, "A", 150_000, stale))
        f.gateway.respond = { _, _, _ -> GatewayResult.NoBudget }
        f.detail()

        fun count(called: String) = f.meters.get("metasearchlayer_detail_requests_total").tag("called", called).counter().count()
        assertThat(count("true")).isEqualTo(1.0)
        assertThat(count("false")).isEqualTo(2.0)
    }

    @Test
    fun `공급사별 재조회 지표에 등급과 결과가 라벨로 붙고 재조회가 있었던 요청의 대기 시간이 쌓인다`() {
        val f = RefetchFixture(suppliers = listOf(s1, s2))
        f.seed(f.stored(s1, "A", 150_000, stale), f.stored(s2, "A", 160_000, fresh))

        f.detail()

        fun count(sid: String, outcome: String) = f.meters.get("metasearchlayer_detail_refetch_total")
            .tags("sid", sid, "class", "DETAIL", "outcome", outcome, "joined", "false").counter().count()
        assertThat(count("S1", "REFRESHED")).isEqualTo(1.0)
        assertThat(count("S2", "NOT_NEEDED")).isEqualTo(1.0)
        assertThat(f.meters.get("metasearchlayer.detail.refetch.wait").timer().count()).isEqualTo(1)
    }

    @Test
    fun `관측의 확인 시각이 나노초를 가져도 밀리초로 담긴 저장값으로 반영을 확인해 곧바로 끝난다`() {
        val f = RefetchFixture(waitCapMs = 2000)
        f.seed(f.stored(s1, "A", 150_000, stale, version = 5))
        f.gateway.respond = { sid, req, _ ->
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 150_000, 5, requestedAt = NOW.plusNanos(123_456)) })
        }

        val started = System.nanoTime()
        val view = f.detail()
        val elapsed = Duration.ofNanos(System.nanoTime() - started)

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(elapsed).isLessThan(Duration.ofMillis(500))
    }

    @Test
    fun `저장값이 없는 공급사의 재조회가 실패해 응답에서 빠져도 응답 시간 지표는 refetched true다`() {
        val f = RefetchFixture()
        f.gateway.respond = { _, _, _ -> GatewayResult.Failed(FailureKind.CONNECT, "연결 실패") }

        val view = f.detail()

        assertThat(view.suppliers).isEmpty()
        assertThat(f.meters.get("metasearchlayer.detail").tag("refetched", "true").timer().count()).isEqualTo(1)
        assertThat(f.meters.find("metasearchlayer.detail").tag("refetched", "false").timer()?.count() ?: 0).isEqualTo(0)
    }

    @Test
    fun `요금 유형이 여럿일 때 제출 하나가 거절되면 곧바로 FAILED이고 받은 호출은 끝까지 가서 발행한다`() {
        val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(1))
        val block = CountDownLatch(1)
        executor.execute { block.await() }
        val f = RefetchFixture(rateTypes = listOf("A", "B"), waitCapMs = 1000, executor = executor)
        f.seed(f.stored(s1, "A", 150_000, stale), f.stored(s1, "B", 150_000, stale))

        val started = System.nanoTime()
        val view = f.detail()
        val elapsed = Duration.ofNanos(System.nanoTime() - started)

        assertThat(elapsed).isLessThan(Duration.ofMillis(300))
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)

        block.countDown()

        assertThat(eventually { f.publisher.published.size == 1 }).isTrue()
        executor.shutdown()
    }

    @Test
    fun `제출이 거절돼 곧바로 FAILED여도 앞서 받은 호출이 어댑터에 닿았으면 called true다`() {
        val pool = ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, ArrayBlockingQueue(8))
        lateinit var f: RefetchFixture
        var submitted = 0
        // 셋째 제출은 앞의 호출이 어댑터에 닿은 뒤에 거절한다
        val rejecting = java.util.concurrent.Executor { task ->
            if (++submitted == 3) {
                eventually { f.gateway.calls.isNotEmpty() }
                Thread.sleep(50)
                throw java.util.concurrent.RejectedExecutionException()
            }
            pool.execute(task)
        }
        f = RefetchFixture(rateTypes = listOf("A", "B", "C"), waitCapMs = 1000, executor = rejecting)
        f.gateway.respond = { _, _, _ -> GatewayResult.Failed(FailureKind.SERVER_ERROR, "500") }
        f.seed(f.stored(s1, "A", 150_000, stale))

        val view = f.detail()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)
        assertThat(f.meters.get("metasearchlayer_detail_requests_total").tag("called", "true").counter().count()).isEqualTo(1.0)
        pool.shutdown()
    }
}
