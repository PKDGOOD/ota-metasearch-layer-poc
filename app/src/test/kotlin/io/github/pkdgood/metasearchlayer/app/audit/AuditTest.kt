package io.github.pkdgood.metasearchlayer.app.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.DetailSampleSupplier
import io.github.pkdgood.metasearchlayer.core.event.ListedPrice
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.ListSampleItem
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.support.SendResult
import java.util.concurrent.CompletableFuture

class AuditTest {
    private val quote = QuoteRecord(
        "req-1", 1_000, "c1", "S1", "p000123", "p000123-r02", "p000123-r02-o03", "A",
        "2027-01-10:2:2-0", 184_000, "MATCH", null, 184_000, 1_060_000,
    )

    @Suppress("UNCHECKED_CAST")
    private fun kafka() = mock(KafkaTemplate::class.java) as KafkaTemplate<String, String>

    @Test
    fun `결제 기록은 type이 QUOTE인 JSON으로 requestId를 키로 audit-events에 남는다`() {
        val kafka = kafka()
        `when`(kafka.send(anyString(), anyString(), anyString()))
            .thenReturn(CompletableFuture<SendResult<String, String>>())

        KafkaAuditRecorder(kafka, SimpleMeterRegistry()).quote(quote)

        verify(kafka).send(
            org.mockito.ArgumentMatchers.eq("audit-events"),
            org.mockito.ArgumentMatchers.eq("req-1"),
            org.mockito.ArgumentMatchers.argThat<String> {
                it.startsWith("""{"type":"QUOTE"""") && it.contains(""""displayedTotalMinor":184000""")
            },
        )
    }

    @Test
    fun `리스트 표본과 커버리지 스냅샷도 각자의 type을 단다`() {
        val sample = ListSample("r", 1, "c", "r01", "2027-01-10:2:2-0", true, listOf(ListSampleItem("p1", "S1", "rm", "o", "A", 100, 5)))
        val snapshot = CoverageSnapshot("r", 1, "r01", "2027-01-10:2:2-0", listOf("p1", "p2"))

        assertThat(AuditJson.encode(sample)).startsWith("""{"type":"LIST_SAMPLE"""")
        assertThat(AuditJson.encode(snapshot)).startsWith("""{"type":"COVERAGE_SNAPSHOT"""")
            .contains(""""listablePropertyIds":["p1","p2"]""")
    }

    @Test
    fun `발행이 예외로 실패해도 호출은 예외를 던지지 않고 실패 지표만 올린다`() {
        val kafka = kafka()
        `when`(kafka.send(anyString(), anyString(), anyString())).thenThrow(IllegalStateException("broker down"))
        val registry = SimpleMeterRegistry()

        KafkaAuditRecorder(kafka, registry).quote(quote)

        assertThat(registry.counter("metasearchlayer_audit_publish_failed_total", "type", "QUOTE").count()).isEqualTo(1.0)
    }

    @Test
    fun `비동기 발행이 실패해도 실패 지표만 올린다`() {
        val kafka = kafka()
        `when`(kafka.send(anyString(), anyString(), anyString()))
            .thenReturn(CompletableFuture.failedFuture<SendResult<String, String>>(RuntimeException("timeout")))
        val registry = SimpleMeterRegistry()

        KafkaAuditRecorder(kafka, registry).coverageSnapshot(CoverageSnapshot("r", 1, "r01", "k", emptyList()))

        assertThat(registry.counter("metasearchlayer_audit_publish_failed_total", "type", "COVERAGE_SNAPSHOT").count())
            .isEqualTo(1.0)
    }

    @Test
    fun `커버리지 표본율 기본값은 0점01이다`() {
        assertThat(AuditProperties().coverageSampleRate).isEqualTo(0.01)
        val value = io.github.pkdgood.metasearchlayer.app.catalog.ListAuditor::class.java.constructors.single()
            .parameters.mapNotNull { it.getAnnotation(org.springframework.beans.factory.annotation.Value::class.java) }
            .single { "coverage-sample-rate" in it.value }
        assertThat(value.value).endsWith(":0.01}")
    }

    @Test
    fun `표본 추출은 requestId마다 결정적이고 비율에 가깝다`() {
        val sampler = AuditSampler(AuditProperties(listSampleRate = 0.1, coverageSampleRate = 0.0))
        val ids = (0 until 20_000).map { "req-$it" }

        val hits = ids.count { sampler.sampleList(it) }

        assertThat(hits).isBetween(1_700, 2_300)
        assertThat(ids.map { sampler.sampleList(it) }).isEqualTo(ids.map { sampler.sampleList(it) })
        assertThat(ids.none { sampler.sampleCoverage(it) }).isTrue()
    }

    @Test
    fun `헤더가 없으면 요청 ID는 새로 만들고 클라이언트 ID는 anonymous다`() {
        assertThat(RequestIdentity.requestId("abc")).isEqualTo("abc")
        assertThat(RequestIdentity.requestId(null)).isNotBlank()
        assertThat(RequestIdentity.clientId(null)).isEqualTo("anonymous")
        assertThat(RequestIdentity.clientId("u7")).isEqualTo("u7")
    }

    private val detail = DetailSample(
        "req-9", 5_000, "c1", "screen-1", "rg001", "p000123", "2027-01-10:2:2-0",
        ListedPrice("S1", 184_000, 900, 3_000),
        listOf(DetailSampleSupplier("S1", true, "NOT_NEEDED", "p000123-r02-o03", "A", 184_000, 1_000)),
    )

    @Test
    fun `상세 기록은 type이 DETAIL_SAMPLE인 JSON으로 requestId를 키로 audit-events에 남는다`() {
        val kafka = kafka()
        `when`(kafka.send(anyString(), anyString(), anyString()))
            .thenReturn(CompletableFuture<SendResult<String, String>>())

        KafkaAuditRecorder(kafka, SimpleMeterRegistry()).detailSample(detail)

        verify(kafka).send(
            org.mockito.ArgumentMatchers.eq("audit-events"),
            org.mockito.ArgumentMatchers.eq("req-9"),
            org.mockito.ArgumentMatchers.argThat<String> {
                it.startsWith("""{"type":"DETAIL_SAMPLE"""") && it.contains(""""screenId":"screen-1"""") &&
                    it.contains(""""listedAtMs":3000""") && it.contains(""""cheapestTotalMinor":184000""")
            },
        )
    }

    @Test
    fun `상세 기록 발행이 실패해도 예외 없이 DETAIL_SAMPLE 실패 지표만 올린다`() {
        val kafka = kafka()
        `when`(kafka.send(anyString(), anyString(), anyString())).thenThrow(IllegalStateException("broker down"))
        val registry = SimpleMeterRegistry()

        KafkaAuditRecorder(kafka, registry).detailSample(detail)

        assertThat(registry.counter("metasearchlayer_audit_publish_failed_total", "type", "DETAIL_SAMPLE").count()).isEqualTo(1.0)
    }

    @Test
    fun `결제 기록의 새 필드는 JSON에 실리고 없으면 null이다`() {
        val withScreen = quote.copy(screenId = "screen-1", checkedAtMs = 990)

        assertThat(AuditJson.encode(withScreen)).contains(""""screenId":"screen-1"""", """"checkedAtMs":990""")
        assertThat(AuditJson.encode(quote)).contains(""""screenId":null""", """"checkedAtMs":null""")
    }
}
