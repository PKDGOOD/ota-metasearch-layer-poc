package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.catalog.property
import io.github.pkdgood.metasearchlayer.app.detail.DetailService
import io.github.pkdgood.metasearchlayer.app.detail.DetailView
import io.github.pkdgood.metasearchlayer.app.detail.RefetchFixture
import io.github.pkdgood.metasearchlayer.app.detail.RefetchOutcome
import io.github.pkdgood.metasearchlayer.app.detail.SUPPLIER_S1
import io.github.pkdgood.metasearchlayer.app.detail.SUPPLIER_S2
import io.github.pkdgood.metasearchlayer.app.detail.SupplierDetail
import io.github.pkdgood.metasearchlayer.app.detail.observed
import io.github.pkdgood.metasearchlayer.app.detail.opt
import io.github.pkdgood.metasearchlayer.app.detail.rate
import io.github.pkdgood.metasearchlayer.app.detail.stay
import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** 가짜 [DetailService]. refreshAll이 불린 (숙소, 조합)을 기록한다. */
class FakeDetailService(var view: () -> DetailView = { QuoteRefreshFixtures.view(RefetchOutcome.REFRESHED) }) : DetailService {
    val refreshed = CopyOnWriteArrayList<Pair<PropertyId, StayQuery>>()

    override fun detail(propertyId: PropertyId, stay: StayQuery, clientId: String): DetailView =
        error("결제 확인은 detail을 부르지 않는다")

    override fun refreshAll(propertyId: PropertyId, stay: StayQuery): DetailView {
        refreshed += propertyId to stay
        return view()
    }
}

object QuoteRefreshFixtures {
    fun view(refetch: RefetchOutcome) = DetailView(
        QuoteFixtures.property,
        listOf(
            SupplierDetail(
                stay(SUPPLIER_S1, "A" to rate(opt(QuoteFixtures.property.id, 2, 3, "A", 191_000), requestedAt = Instant.ofEpochMilli(5_000))),
                refetch,
            ),
        ),
    )
}

/** 06 문서 2.1의 Q8 ~ Q13. */
class QuoteRefreshTest {
    private val clock = Clock.fixed(Instant.ofEpochMilli(1_795_889_124_000), ZoneOffset.UTC)
    private val audit = RecordingAudit()
    private val detail = FakeDetailService()

    private fun service(gateway: FakeGateway, detailService: DetailService = detail) = DefaultQuoteService(
        gateway, OnePropertyCatalog(QuoteFixtures.property), audit, RecordingPublisher(), CheckoutProperties(),
        SimpleMeterRegistry(), clock, detailService,
    )

    private fun verified(outcome: QuoteOutcome) = (outcome as QuoteOutcome.Verified).response

    @Test
    fun `Q8 CHANGED면 refreshed에 refreshAll의 결과가 실리고 refreshAll은 숙소와 조합으로 한 번 불린다`() {
        val svc = service(FakeGateway { GatewayResult.Ok(QuoteFixtures.available(191_000)) })

        val response = verified(svc.quote(QuoteFixtures.input(184_000), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("CHANGED")
        assertThat(response.refreshed!!.propertyId).isEqualTo("p000123")
        assertThat(response.refreshed!!.suppliers.single().rooms.single().options.single().totalMinor).isEqualTo(191_000)
        assertThat(detail.refreshed).containsExactly(QuoteFixtures.property.id to QuoteFixtures.input().stay)
    }

    @Test
    fun `Q9 SOLD_OUT이면 refreshed가 채워진다`() {
        val svc = service(FakeGateway { GatewayResult.Ok(QuoteFixtures.soldOut()) })

        val response = verified(svc.quote(QuoteFixtures.input(), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("SOLD_OUT")
        assertThat(response.refreshed).isNotNull()
        assertThat(detail.refreshed).hasSize(1)
    }

    @Test
    fun `Q10 MATCH면 refreshed가 null이고 refreshAll을 부르지 않는다`() {
        val svc = service(FakeGateway { GatewayResult.Ok(QuoteFixtures.available(184_000)) })

        val response = verified(svc.quote(QuoteFixtures.input(184_000), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("MATCH")
        assertThat(response.refreshed).isNull()
        assertThat(detail.refreshed).isEmpty()
    }

    @Test
    fun `Q11 UNVERIFIED면 본문에 refreshed가 없고 refreshAll을 부르지 않는다`() {
        val results = listOf(
            GatewayResult.NoBudget,
            GatewayResult.Failed(FailureKind.TIMEOUT, "t"),
            GatewayResult.Failed(FailureKind.OTHER, "x"),
        )
        for (result in results) {
            val svc = service(FakeGateway { result })
            val mvc = MockMvcBuilders.standaloneSetup(QuoteController(svc)).build()

            mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON).content(REQUEST_BODY))
                .andExpect(status().isServiceUnavailable)
                .andExpect(jsonPath("$.result").value("UNVERIFIED"))
                .andExpect(jsonPath("$.refreshed").doesNotExist())
        }
        assertThat(detail.refreshed).isEmpty()
    }

    @Test
    fun `Q12 refreshAll이 상한에 닿아 저장값을 돌려주면 refreshed의 refetch가 TIMED_OUT이고 result는 그대로다`() {
        detail.view = { QuoteRefreshFixtures.view(RefetchOutcome.TIMED_OUT) }
        val svc = service(FakeGateway { GatewayResult.Ok(QuoteFixtures.available(191_000)) })
        val mvc = MockMvcBuilders.standaloneSetup(QuoteController(svc)).build()

        mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON).content(REQUEST_BODY))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("CHANGED"))
            .andExpect(jsonPath("$.totalMinor").value(191_000))
            .andExpect(jsonPath("$.refreshed.suppliers[0].refetch").value("TIMED_OUT"))
    }

    @Test
    fun `재조회가 예외로 끝나도 판정은 그대로 응답한다`() {
        val failing = object : DetailService by detail {
            override fun refreshAll(propertyId: PropertyId, stay: StayQuery): DetailView = error("저장소 장애")
        }
        val svc = service(FakeGateway { GatewayResult.Ok(QuoteFixtures.available(191_000)) }, failing)

        val response = verified(svc.quote(QuoteFixtures.input(184_000), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("CHANGED")
        assertThat(response.refreshed).isNull()
        assertThat(audit.quotes).hasSize(1)
    }

    @Disabled("재조회 합치기(09 문서 4절, 작업 2-16)는 WP DETAIL2의 일이다. DETAIL2가 머지되면 켠다")
    @Test
    fun `Q13 같은 대상에 CHANGED가 나오는 동시 요청 100개의 재조회 게이트웨이 호출은 공급사와 요금 유형당 1회다`() {
        val f = RefetchFixture(suppliers = listOf(SUPPLIER_S1, SUPPLIER_S2), rateTypes = listOf("A", "B"), waitCapMs = 2000,
            executor = java.util.concurrent.ThreadPoolExecutor(8, 8, 0, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.ArrayBlockingQueue(1024)),
        )
        f.gateway.respond = { sid, req, _ ->
            Thread.sleep(300) // 나머지 요청이 진행 중인 재조회에 합류할 시간
            GatewayResult.Ok(req.propertyIds.map { observed(sid, it, req, 100_000, version = 10) })
        }
        val info = property(1, listOf(SUPPLIER_S1, SUPPLIER_S2))
        val quoteGateway = FakeGateway { GatewayResult.Ok(QuoteFixtures.available(191_000)) }
        val svc = DefaultQuoteService(
            quoteGateway, OnePropertyCatalog(info), audit, RecordingPublisher(), CheckoutProperties(),
            SimpleMeterRegistry(), clock, f.service,
        )
        val input = QuoteFixtures.input().copy(propertyId = pid(1))
        val threads = 100
        val started = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)

        val futures = (1..threads).map { i ->
            pool.submit<QuoteOutcome> {
                started.countDown()
                started.await()
                svc.quote(input, RequestContext("req-$i", "client-$i"))
            }
        }
        futures.forEach { assertThat(verified(it.get()).refreshed).isNotNull() }
        pool.shutdown()

        val calls = f.gateway.calls.map { it.supplierId.value to it.request.rateType.value }
        assertThat(calls).containsExactlyInAnyOrder("S1" to "A", "S1" to "B", "S2" to "A", "S2" to "B")
    }

    private companion object {
        const val REQUEST_BODY = """
            {"supplierId":"S1","propertyId":"p000123","roomTypeId":"p000123-r02","optionId":"p000123-r02-o03",
             "rateType":"A","checkin":"2027-01-10","nights":2,"adults":2,"children":0,"displayedTotalMinor":184000}
        """
    }
}
