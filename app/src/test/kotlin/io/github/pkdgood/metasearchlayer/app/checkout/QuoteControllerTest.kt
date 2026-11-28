package io.github.pkdgood.metasearchlayer.app.checkout

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

class QuoteControllerTest {
    private class FakeService(var outcome: () -> QuoteOutcome) : QuoteService {
        var lastInput: QuoteInput? = null
        var lastContext: RequestContext? = null

        override fun quote(input: QuoteInput, context: RequestContext): QuoteOutcome {
            lastInput = input
            lastContext = context
            return outcome()
        }
    }

    private val body = """
        {"supplierId":"S1","propertyId":"p000123","roomTypeId":"p000123-r02","optionId":"p000123-r02-o03",
         "rateType":"A","checkin":"2027-01-10","nights":2,"adults":2,"children":0,"displayedTotalMinor":184000}
    """.trimIndent()

    private lateinit var service: FakeService
    private lateinit var mvc: MockMvc

    @BeforeEach
    fun setUp() {
        service = FakeService { QuoteOutcome.Verified(QuoteResponse("MATCH", 184000, "KRW", 1000, 61000)) }
        mvc = MockMvcBuilders.standaloneSetup(QuoteController(service)).build()
    }

    private fun postQuote(json: String) =
        mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON).content(json))

    @Test
    fun `정상 요청은 200과 응답 필드를 돌려준다`() {
        postQuote(body)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("MATCH"))
            .andExpect(jsonPath("$.totalMinor").value(184000))
            .andExpect(jsonPath("$.currency").value("KRW"))
            .andExpect(jsonPath("$.checkedAtMs").value(1000))
            .andExpect(jsonPath("$.validUntilMs").value(61000))
        assertThat(service.lastInput!!.stay.key).isEqualTo("2027-01-10:2:2-0")
        assertThat(service.lastInput!!.displayedTotalMinor).isEqualTo(184000)
    }

    @Test
    fun `헤더가 없으면 clientId는 anonymous이고 requestId는 만든다`() {
        postQuote(body).andExpect(status().isOk)

        assertThat(service.lastContext!!.clientId).isEqualTo("anonymous")
        assertThat(service.lastContext!!.requestId).isNotBlank()
    }

    @Test
    fun `헤더의 requestId와 clientId를 넘긴다`() {
        mvc.perform(
            post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Request-Id", "r-1").header("X-Client-Id", "c-9"),
        ).andExpect(status().isOk)

        assertThat(service.lastContext).isEqualTo(RequestContext("r-1", "c-9"))
    }

    @Test
    fun `확인하지 못하면 503과 UNVERIFIED 본문을 돌려준다`() {
        service.outcome = { QuoteOutcome.Unverified("NO_BUDGET", 1000) }

        postQuote(body)
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.result").value("UNVERIFIED"))
            .andExpect(jsonPath("$.reason").value("NO_BUDGET"))
            .andExpect(jsonPath("$.retryAfterMs").value(1000))
    }

    @Test
    fun `SOLD_OUT 응답은 totalMinor가 null이다`() {
        service.outcome = { QuoteOutcome.Verified(QuoteResponse("SOLD_OUT", null, "KRW", 1000, null)) }

        postQuote(body)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.result").value("SOLD_OUT"))
            .andExpect(jsonPath("$.totalMinor").isEmpty)
    }

    @Test
    fun `대상을 모르면 404를 돌려준다`() {
        service.outcome = { throw QuoteTargetNotFound("모르는 공급사: S9") }

        postQuote(body.replace("S1", "S9")).andExpect(status().isNotFound)
    }

    @Test
    fun `필드가 빠진 본문은 400 BAD_REQUEST다`() {
        postQuote("""{"supplierId":"S1"}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error").value("BAD_REQUEST"))
    }

    @Test
    fun `범위를 벗어난 값은 400 BAD_REQUEST다`() {
        postQuote(body.replace("\"nights\":2", "\"nights\":9")).andExpect(status().isBadRequest)
        postQuote(body.replace("2027-01-10", "내일")).andExpect(status().isBadRequest)
        postQuote(body.replace("184000", "-1")).andExpect(status().isBadRequest)
    }
}
