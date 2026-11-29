package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

class MutableClock(@Volatile var now: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneId.of("UTC")

    override fun withZone(zone: ZoneId?): Clock = this

    override fun instant(): Instant = now
}

/** 09 문서 5절 클라이언트별 상한(작업 2-18)의 K27 ~ K33. 진짜 Redis와 `refetch-cap:` 키를 쓴다. */
@TestPropertySource(properties = ["metasearchlayer.sync.enabled=false"])
class ClientCapTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val s1 = SUPPLIER_S1
    private val stale = Duration.ofHours(3)
    private val clock = MutableClock(NOW)

    @BeforeEach
    fun cleanKeys() {
        redis.keys("flight:*").takeIf { it.isNotEmpty() }?.let(redis::delete)
    }

    private fun fixture(
        limit: Int,
        suppliers: List<SupplierId> = listOf(s1),
        waitCapMs: Long = 400,
    ) = RefetchFixture(
        suppliers = suppliers,
        waitCapMs = waitCapMs,
        flightStore = RedisFlightStore(redis, DetailProperties()),
        cap = RedisClientRefetchCap(redis, DetailProperties(clientRefetchPerMinute = limit), clock),
        clock = clock,
    ).also { reseed(it) }

    private fun reseed(f: RefetchFixture) =
        f.seed(*f.suppliers.map { f.stored(it, "A", 150_000, stale) }.toTypedArray())

    private fun client() = "c-${UUID.randomUUID()}"

    /** 요청마다 조합이 달라 `flight:` 키가 겹치지 않는다. 저장값은 매번 낡게 되돌린다. */
    private fun request(f: RefetchFixture, client: String, day: Int): DetailView {
        reseed(f)
        return f.service.detail(f.p, StayQuery.parse("2026-12-%02d:2:2-0".format(day)), client)
    }

    private fun capKey(client: String) = "refetch-cap:$client:${clock.millis() / 60_000}"

    private fun counter(f: RefetchFixture) =
        f.meters.find("metasearchlayer_detail_client_capped_total").counter()?.count() ?: 0.0

    @Test
    fun `K27 - 상한 3에서 새 재조회를 일으키는 요청 넷째는 CLIENT_CAP이고 저장값으로 답한다`() {
        val f = fixture(limit = 3)
        val c = client()

        val views = (1..4).map { request(f, c, 10 + it) }

        assertThat(views.map { f.refetchOf(it, s1) })
            .containsExactly(RefetchOutcome.REFRESHED, RefetchOutcome.REFRESHED, RefetchOutcome.REFRESHED, RefetchOutcome.CLIENT_CAP)
        assertThat(f.gateway.calls).hasSize(3)
        assertThat(f.priceOf(views[3], s1)).isEqualTo(150_000)
        assertThat(counter(f)).isEqualTo(1.0)
    }

    @Test
    fun `K28 - 막힌 클라이언트가 있어도 다른 클라이언트는 영향이 없다`() {
        val f = fixture(limit = 1)
        val blocked = client()
        request(f, blocked, 11)
        assertThat(f.refetchOf(request(f, blocked, 12), s1)).isEqualTo(RefetchOutcome.CLIENT_CAP)

        val view = request(f, client(), 13)

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
    }

    @Test
    fun `K29 - 다음 분이 되면 다시 재조회한다`() {
        val f = fixture(limit = 1)
        val c = client()
        request(f, c, 11)
        assertThat(f.refetchOf(request(f, c, 12), s1)).isEqualTo(RefetchOutcome.CLIENT_CAP)

        clock.now = NOW.plusSeconds(60)
        val view = request(f, c, 13)

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(redis.getExpire(capKey(c), TimeUnit.SECONDS)).isBetween(1L, 120L)
        clock.now = NOW
    }

    @Test
    fun `K30 - 상한에 닿은 클라이언트가 진행 중인 재조회의 대상을 요청하면 합류한다`() {
        val f = fixture(limit = 1, waitCapMs = 1500)
        val capped = client()
        request(f, capped, 11)
        assertThat(f.refetchOf(request(f, capped, 12), s1)).isEqualTo(RefetchOutcome.CLIENT_CAP)
        val callsBefore = f.gateway.calls.size
        f.gateway.respond = { sid, req, _ ->
            Thread.sleep(400)
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 100_000, version = 10) })
        }
        reseed(f)
        val stay = StayQuery.parse("2026-12-20:2:2-0")
        val other = Thread.startVirtualThread { f.service.detail(f.p, stay, client()) }
        assertThat(eventually { redis.hasKey(flightKey(f.p, s1, stay)) }).isTrue()

        val view = f.service.detail(f.p, stay, capped)
        other.join()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(f.gateway.calls.size - callsBefore).isEqualTo(1)
    }

    @Test
    fun `K31 - 공급사 셋이 낡은 상세를 한 번 요청하면 카운터는 1만 오른다`() {
        val f = fixture(limit = 20, suppliers = listOf(s1, SUPPLIER_S2, SupplierId("S3")))
        val c = client()

        request(f, c, 11)

        assertThat(f.gateway.calls).hasSize(3)
        assertThat(redis.opsForValue().get(capKey(c))).isEqualTo("1")
    }

    @Test
    fun `K32 - NOT_NEEDED만 나오는 요청은 카운터를 올리지 않는다`() {
        val f = fixture(limit = 20)
        f.seed(f.stored(s1, "A", 150_000, Duration.ofSeconds(10)))
        val c = client()

        val view = f.service.detail(f.p, f.query, c)

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.NOT_NEEDED)
        assertThat(redis.hasKey(capKey(c))).isFalse()
    }

    @Test
    fun `합류만 하는 요청도 카운터를 올리지 않는다`() {
        val f = fixture(limit = 20)
        redis.opsForValue().set(flightKey(f.p, s1, f.query), "DONE|other|1|2|-", Duration.ofSeconds(5))
        val c = client()

        val view = f.service.detail(f.p, f.query, c)

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.REFRESHED)
        assertThat(redis.hasKey(capKey(c))).isFalse()
    }

    @Test
    fun `K33 - refreshAll은 상한과 판단을 건너뛰고 모든 공급사를 CHECKOUT 등급으로 부르며 카운터를 올리지 않는다`() {
        val f = fixture(limit = 0, suppliers = listOf(s1, SUPPLIER_S2))
        f.seed(f.stored(s1, "A", 150_000, Duration.ofSeconds(10)), f.stored(SUPPLIER_S2, "A", 150_000, Duration.ofSeconds(10)))

        val view = f.service.refreshAll(f.p, f.query)

        assertThat(f.gateway.calls.map { it.supplierId }).containsExactlyInAnyOrder(s1, SUPPLIER_S2)
        assertThat(f.gateway.calls.map { it.budgetClass }.toSet()).containsExactly(BudgetClass.CHECKOUT)
        assertThat(view.suppliers.map { it.refetch }).containsOnly(RefetchOutcome.REFRESHED)
        assertThat(counter(f)).isEqualTo(0.0)
    }

    @Test
    fun `상한이 0이면 새 재조회는 모두 CLIENT_CAP이다`() {
        val f = fixture(limit = 0)

        val view = request(f, client(), 11)

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.CLIENT_CAP)
        assertThat(f.gateway.calls).isEmpty()
    }

    @Test
    fun `clientId는 앞 64자만 키에 쓴다`() {
        val f = fixture(limit = 20)
        val long = "x".repeat(70) + UUID.randomUUID()

        request(f, long, 11)

        assertThat(redis.opsForValue().get("refetch-cap:${long.take(64)}:${clock.millis() / 60_000}")).isEqualTo("1")
    }

    @Test
    fun `Redis에 닿지 않으면 상한을 넘은 것으로 보고 호출하지 않는다`() {
        val broken = object : ClientRefetchCap {
            override fun tryAcquire(clientId: String): Boolean = throw IllegalStateException("redis down")
        }
        val f = RefetchFixture(cap = broken).also { it.seed(it.stored(s1, "A", 150_000, stale)) }

        val view = f.detail()

        assertThat(f.refetchOf(view, s1)).isEqualTo(RefetchOutcome.CLIENT_CAP)
        assertThat(f.gateway.calls).isEmpty()
    }
}
