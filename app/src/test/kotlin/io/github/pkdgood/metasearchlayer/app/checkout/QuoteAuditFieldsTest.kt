package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** 08 문서 1.1: QuoteRecord의 screenId와 checkedAtMs(작업 2-22). */
class QuoteAuditFieldsTest {
    private val audit = RecordingAudit()

    private fun service(result: GatewayResult<PriceCheck>) = DefaultQuoteService(
        FakeGateway { result }, OnePropertyCatalog(QuoteFixtures.property), audit, RecordingPublisher(), CheckoutProperties(),
        SimpleMeterRegistry(), Clock.fixed(Instant.ofEpochMilli(1_795_889_124_000), ZoneOffset.UTC), FakeDetailService(),
    )

    @Test
    fun `screenId와 응답의 checkedAtMs를 기록에 담는다`() {
        service(GatewayResult.Ok(QuoteFixtures.available(184_000)))
            .quote(QuoteFixtures.input(), RequestContext("r", "c", "screen-7"))

        val record = audit.quotes.single()
        assertThat(record.screenId).isEqualTo("screen-7")
        assertThat(record.checkedAtMs).isEqualTo(1_795_889_123_456)
    }

    @Test
    fun `헤더가 없으면 screenId는 null이다`() {
        service(GatewayResult.Ok(QuoteFixtures.available(184_000))).quote(QuoteFixtures.input(), QuoteFixtures.context)

        assertThat(audit.quotes.single().screenId).isNull()
    }

    @Test
    fun `UNVERIFIED면 checkedAtMs는 null이고 screenId는 담는다`() {
        service(GatewayResult.NoBudget).quote(QuoteFixtures.input(), RequestContext("r", "c", "screen-7"))

        val record = audit.quotes.single()
        assertThat(record.result).isEqualTo("UNVERIFIED")
        assertThat(record.checkedAtMs).isNull()
        assertThat(record.screenId).isEqualTo("screen-7")
    }

    @Test
    fun `SOLD_OUT과 CHANGED도 checkedAtMs를 담는다`() {
        service(GatewayResult.Ok(QuoteFixtures.soldOut())).quote(QuoteFixtures.input(), QuoteFixtures.context)
        service(GatewayResult.Ok(QuoteFixtures.available(190_000))).quote(QuoteFixtures.input(), QuoteFixtures.context)

        assertThat(audit.quotes.map { it.checkedAtMs }).containsOnly(1_795_889_123_456)
    }

    @Test
    fun `X-Debug-Screen 헤더를 컨텍스트로 넘기고 빈 값이면 null이다`() {
        var seen: RequestContext? = null
        val fake = object : QuoteService {
            override fun quote(input: QuoteInput, context: RequestContext): QuoteOutcome {
                seen = context
                return QuoteOutcome.Verified(QuoteResponse("MATCH", 1, "KRW", 1, null))
            }
        }
        val mvc = MockMvcBuilders.standaloneSetup(QuoteController(fake)).build()
        val body = """{"supplierId":"S1","propertyId":"p000123","roomTypeId":"r","optionId":"o","rateType":"A",
            "checkin":"2027-01-10","nights":2,"adults":2,"children":0,"displayedTotalMinor":1}"""

        mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON).content(body).header("X-Debug-Screen", "s-1"))
        assertThat(seen!!.screenId).isEqualTo("s-1")
        mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON).content(body).header("X-Debug-Screen", " "))
        assertThat(seen!!.screenId).isNull()
    }
}
