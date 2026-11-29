package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.sync.PiggybackQueue
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** 같은 조합의 대기열을 흉내 내는 가짜. [items] 앞에서부터 꺼낸다. 꺼낸 것에 exclude가 섞여도 그대로 돌려준다(호출 쪽이 거른다). */
class FakePiggybackQueue(items: List<PropertyId>, private val failure: RuntimeException? = null) : PiggybackQueue {
    private val queue = ArrayDeque(items)
    val takes = CopyOnWriteArrayList<Triple<SupplierId, Int, PropertyId>>()
    val givenBack = CopyOnWriteArrayList<List<PropertyId>>()

    @Synchronized
    override fun take(supplierId: SupplierId, stay: StayQuery, count: Int, exclude: PropertyId): List<PropertyId> {
        takes += Triple(supplierId, count, exclude)
        failure?.let { throw it }
        return (1..minOf(count, queue.size)).map { queue.removeFirst() }
    }

    override fun giveBack(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>) {
        givenBack += propertyIds
    }
}

/** 09 문서 6절 끼워 싣기(작업 2-17)의 K22 ~ K26 */
class PiggybackTest {
    private val s1 = SUPPLIER_S1
    private val stale = Duration.ofHours(3)
    private val others = (2..101).map { pid(it) }

    private fun fixture(
        queue: PiggybackQueue,
        rateTypes: List<String> = listOf("A"),
        batchSize: Int = 250,
        piggybackMax: Int = 49,
        executor: java.util.concurrent.Executor = java.util.concurrent.ThreadPoolExecutor(
            8, 8, 0, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.ArrayBlockingQueue(64),
        ),
    ) = RefetchFixture(
        rateTypes = rateTypes, batchSize = batchSize, piggybackMax = piggybackMax, piggyback = queue, executor = executor,
    ).also { f ->
        f.seed(*rateTypes.map { f.stored(s1, it, 150_000, stale) }.toTypedArray())
    }

    @Test
    fun `K22 - 묶음 250에 대기열이 100개면 호출 하나에 대상과 49개가 실리고 끼워 실은 관측이 저장소에 반영된다`() {
        val queue = FakePiggybackQueue(others)
        val f = fixture(queue)

        val view = f.detail()

        assertThat(f.gateway.calls).hasSize(1)
        val ids = f.gateway.calls[0].request.propertyIds
        assertThat(ids).hasSize(50)
        assertThat(ids.first()).isEqualTo(f.p)
        assertThat(ids.drop(1)).containsExactlyElementsOf(others.take(49))
        assertThat(queue.takes.single()).isEqualTo(Triple(s1, 49, f.p))
        assertThat(f.store.get(others[0], f.query, listOf(s1))).isNotEmpty
        assertThat(f.store.get(others[48], f.query, listOf(s1))).isNotEmpty
        assertThat(f.store.get(others[49], f.query, listOf(s1))).isEmpty()
        assertThat(f.publisher.published.map { it.source }.toSet()).containsExactly(ObservationSource.DETAIL)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(queue.givenBack).isEmpty()
        assertThat(f.meters.get("metasearchlayer_detail_piggyback_items").tag("sid", "S1").summary().max()).isEqualTo(49.0)
    }

    @Test
    fun `끼워 싣는 수는 묶음 크기 - 1과 piggyback-max 중 작은 쪽이다`() {
        val smallBatch = fixture(FakePiggybackQueue(others), batchSize = 5)
        val smallMax = fixture(FakePiggybackQueue(others), piggybackMax = 3)

        smallBatch.detail()
        smallMax.detail()

        assertThat(smallBatch.gateway.calls[0].request.propertyIds).hasSize(5)
        assertThat(smallMax.gateway.calls[0].request.propertyIds).hasSize(4)
    }

    @Test
    fun `K23 - 묶음 1이면 대기열을 건드리지 않고 호출에 대상만 실린다`() {
        val queue = FakePiggybackQueue(others)
        val f = fixture(queue, batchSize = 1)

        f.detail()

        assertThat(queue.takes).isEmpty()
        assertThat(f.gateway.calls.single().request.propertyIds).containsExactly(f.p)
    }

    @Test
    fun `K24 - 대기열에 대상 숙소가 섞여 있어도 대상은 호출에 한 번만 실린다`() {
        val f = fixture(FakePiggybackQueue(listOf(pid(2), pid(1), pid(3), pid(3))))

        f.detail()

        assertThat(f.gateway.calls.single().request.propertyIds).containsExactly(pid(1), pid(2), pid(3))
    }

    @Test
    fun `K25 - 요금 유형 B가 Failed면 꺼낸 숙소를 모두 되돌린다`() {
        val queue = FakePiggybackQueue(others.take(10))
        val f = fixture(queue, rateTypes = listOf("A", "B"))
        f.gateway.respond = { sid, req, _ ->
            if (req.rateType.value == "B") {
                GatewayResult.Failed(FailureKind.CONNECT, "연결 실패")
            } else {
                GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 100_000, version = 10) })
            }
        }

        val view = f.detail()

        assertThat(queue.takes).hasSize(1)
        assertThat(queue.givenBack.single()).containsExactlyElementsOf(others.take(10))
        assertThat(f.gateway.calls.map { it.request.propertyIds }.toSet()).hasSize(1)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)
    }

    @Test
    fun `NoBudget이면 꺼낸 숙소를 되돌리고 발행이 실패해도 되돌린다`() {
        val noBudgetQueue = FakePiggybackQueue(others.take(5))
        val noBudget = fixture(noBudgetQueue)
        noBudget.gateway.respond = { _, _, _ -> GatewayResult.NoBudget }
        val failedPublishQueue = FakePiggybackQueue(others.take(5))
        val failedPublish = fixture(failedPublishQueue)
        failedPublish.publisher.succeed = false

        noBudget.detail()
        failedPublish.detail()

        assertThat(noBudgetQueue.givenBack.single()).hasSize(5)
        assertThat(failedPublishQueue.givenBack.single()).hasSize(5)
    }

    @Test
    fun `모두 Ok면 되돌리지 않는다`() {
        val queue = FakePiggybackQueue(others.take(10))
        val f = fixture(queue, rateTypes = listOf("A", "B"))

        f.detail()

        assertThat(queue.givenBack).isEmpty()
        assertThat(f.gateway.calls).hasSize(2)
    }

    @Test
    fun `K26 - 대기열이 없으면 대상만 싣고 정상 진행한다`() {
        val queue = FakePiggybackQueue(emptyList())
        val f = fixture(queue)

        val view = f.detail()

        assertThat(f.gateway.calls.single().request.propertyIds).containsExactly(f.p)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(queue.givenBack).isEmpty()
    }

    @Test
    fun `대기열을 읽다 실패해도 대상만 싣고 재조회한다`() {
        val queue = FakePiggybackQueue(others, failure = IllegalStateException("redis down"))
        val f = fixture(queue)

        val view = f.detail()

        assertThat(f.gateway.calls.single().request.propertyIds).containsExactly(f.p)
        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
    }

    @Test
    fun `요금 유형 B의 제출이 거절되면 A가 Ok여도 꺼낸 숙소를 모두 되돌린다`() {
        val executor = java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.ArrayBlockingQueue(1))
        val block = java.util.concurrent.CountDownLatch(1)
        executor.execute { block.await() }
        val queue = FakePiggybackQueue(others.take(10))
        val f = fixture(queue, rateTypes = listOf("A", "B"), executor = executor)

        val view = f.detail()
        block.countDown()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.FAILED)
        assertThat(eventually { queue.givenBack.size == 1 && queue.givenBack[0].size == 10 }).isTrue()
        assertThat(f.gateway.calls.map { it.request.rateType.value }).containsExactly("A")
        executor.shutdown()
    }
}
