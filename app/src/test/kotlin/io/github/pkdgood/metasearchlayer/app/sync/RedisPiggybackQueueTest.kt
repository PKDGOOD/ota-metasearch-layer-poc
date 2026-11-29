package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.util.UUID

/** 상세 재조회가 수집 대기열에서 숙소를 끼워 싣는 창구(09 문서 6절). */
@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class RedisPiggybackQueueTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private val clock = MutableClock(now)
    private val sid = SupplierId("S-${UUID.randomUUID()}")
    private val queue = SyncQueue(redis)
    private val props = SyncProperties(retryDelayMs = 5000)
    private val piggyback = RedisPiggybackQueue(queue, props, clock)

    private fun id(n: Int) = PropertyId("p%05d".format(n))

    /** 숙소 [count]개를 번호가 클수록 늦은 마감(지금 + 번호 초)으로 넣는다. */
    private fun fill(count: Int) =
        queue.schedule(sid, STAY.key, (0 until count).associate { id(it) to now.toEpochMilli() + it * 1000L })

    private fun items() = redis.opsForZSet().rangeWithScores(SyncKeys.items(sid, STAY.key), 0, -1).orEmpty()
        .associate { PropertyId(it.value!!) to it.score!!.toLong() }

    private fun cellScore(): Long? = redis.opsForZSet().score(SyncKeys.cells(sid), STAY.key)?.toLong()

    @Test
    fun `take는 마감이 이른 순으로 숙소를 꺼내고 대기열에서 뺀다`() {
        fill(100)

        val taken = piggyback.take(sid, STAY, 49, id(999))

        assertThat(taken).containsExactlyElementsOf((0 until 49).map(::id))
        assertThat(items()).hasSize(51)
        assertThat(items()).doesNotContainKeys(*taken.toTypedArray())
    }

    @Test
    fun `take 뒤 cells는 남은 숙소의 가장 이른 마감이다`() {
        fill(10)

        piggyback.take(sid, STAY, 4, id(999))

        assertThat(cellScore()).isEqualTo(now.toEpochMilli() + 4000)
    }

    @Test
    fun `대기열에 대상 숙소가 섞여 있으면 돌려주지 않고 하나 더 꺼내 개수를 채운다`() {
        fill(100)

        val taken = piggyback.take(sid, STAY, 49, id(3))

        assertThat(taken).hasSize(49)
        assertThat(taken).doesNotContain(id(3))
        assertThat(items()).doesNotContainKey(id(3))
        // 대상을 포함해 50개가 대기열을 떠났다. 대상은 이번 호출에 실리고 다음 일정 계산이 새 마감을 정한다
        assertThat(items()).hasSize(50)
    }

    @Test
    fun `대기열이 없으면 빈 목록이다`() {
        assertThat(piggyback.take(sid, STAY, 49, id(0))).isEmpty()
        assertThat(cellScore()).isNull()
    }

    @Test
    fun `대기열보다 많이 달라고 하면 있는 만큼만 꺼낸다`() {
        fill(3)

        assertThat(piggyback.take(sid, STAY, 49, id(999))).hasSize(3)
        assertThat(items()).isEmpty()
        assertThat(cellScore()).isNull()
    }

    @Test
    fun `개수가 0이면 대기열을 건드리지 않는다`() {
        fill(3)

        assertThat(piggyback.take(sid, STAY, 0, id(999))).isEmpty()
        assertThat(items()).hasSize(3)
    }

    @Test
    fun `끼워 싣기로 꺼낸 숙소는 수집 워커가 다시 꺼내지 않는다`() {
        fill(10)
        val taken = piggyback.take(sid, STAY, 4, id(999))

        val byWorker = queue.pop(sid, STAY.key, 250)

        assertThat(byWorker).doesNotContainAnyElementsOf(taken)
        assertThat(byWorker).hasSize(6)
    }

    @Test
    fun `giveBack은 꺼낸 숙소를 지금 더하기 retry-delay 마감으로 다시 넣는다`() {
        fill(10)
        val taken = piggyback.take(sid, STAY, 4, id(999))

        piggyback.giveBack(sid, STAY, taken)

        assertThat(items()).hasSize(10)
        taken.forEach { assertThat(items().getValue(it)).isEqualTo(now.toEpochMilli() + 5000) }
        assertThat(cellScore()).isEqualTo(now.toEpochMilli() + 4000)
    }

    @Test
    fun `giveBack은 이미 대기열에 돌아와 있는 숙소의 마감을 바꾸지 않는다`() {
        fill(3)
        val taken = piggyback.take(sid, STAY, 1, id(999))
        queue.requeue(sid, STAY.key, taken, now.toEpochMilli() + 1000)

        piggyback.giveBack(sid, STAY, taken)

        assertThat(items().getValue(taken.single())).isEqualTo(now.toEpochMilli() + 1000)
    }

    @Test
    fun `giveBack에 빈 목록을 주면 아무것도 하지 않는다`() {
        piggyback.giveBack(sid, STAY, emptyList())

        assertThat(items()).isEmpty()
    }
}
