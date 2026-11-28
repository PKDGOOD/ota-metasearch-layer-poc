package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class QuoteAuditTest {
    private val stay = "2027-01-10:2:2-0"
    private val timeoutMs = 5_000L

    private fun quote(result: String, atMs: Long, displayed: Long = 184_000, total: Long? = displayed) = QuoteRecord(
        "req-$atMs", atMs, "c1", "S1", "p000123", "p000123-r02", "p000123-r02-o03", "A", stay,
        displayed, result, null, total, atMs + 60_000,
    )

    private fun check(atMs: Long, total: Long) =
        PriceCheckRecord(atMs, "p000123", "p000123-r02-o03", "A", stay, true, total)

    @Test
    fun `M3 공급사가 내준 적 없는 금액의 MATCH 기록은 I4를 실패시킨다`() {
        val truth = FakeGroundTruth(checks = listOf(check(atMs = 99_000, total = 170_000)))

        val result = QuoteAudit.verify(listOf(quote("MATCH", atMs = 100_000)), truth, timeoutMs)

        assertThat(result.unbacked).hasSize(1)
        assertThat(QuoteAudit.verdict(result).pass).isFalse()
    }

    @Test
    fun `M4 유효 시간 안에 고정된 값으로 MATCH한 기록은 그사이 정답이 변해도 I4를 통과한다`() {
        val truth = FakeGroundTruth(
            optionHistory = mapOf("p000123-r02-o03" to listOf(0L to 184_000L, 99_500L to 210_000L)),
            checks = listOf(check(atMs = 99_000, total = 184_000)),
        )

        val result = QuoteAudit.verify(listOf(quote("MATCH", atMs = 100_000)), truth, timeoutMs)

        assertThat(result.unbacked).isEmpty()
        assertThat(QuoteAudit.verdict(result).pass).isTrue()
    }

    @Test
    fun `CHANGED는 응답한 금액으로 대조하고 timeout보다 오래된 기록은 인정하지 않는다`() {
        val truth = FakeGroundTruth(checks = listOf(check(atMs = 80_000, total = 190_000), check(atMs = 99_000, total = 190_000)))

        val ok = QuoteAudit.verify(listOf(quote("CHANGED", 100_000, displayed = 184_000, total = 190_000)), truth, timeoutMs)
        val stale = QuoteAudit.verify(listOf(quote("CHANGED", 200_000, displayed = 184_000, total = 190_000)), truth, timeoutMs)

        assertThat(ok.unbacked).isEmpty()
        assertThat(stale.unbacked).hasSize(1)
    }

    @Test
    fun `SOLD_OUT과 UNVERIFIED는 대조 대상이 아니다`() {
        val truth = FakeGroundTruth()

        val result = QuoteAudit.verify(listOf(quote("SOLD_OUT", 1_000, total = null), quote("UNVERIFIED", 2_000, total = null)), truth, timeoutMs)

        assertThat(result.checked).isEqualTo(0)
        assertThat(result.unbacked).isEmpty()
    }
}
