package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class QuoteServiceTest {
    private val clock = Clock.fixed(Instant.ofEpochMilli(1_795_889_124_000), ZoneOffset.UTC)
    private val meters = SimpleMeterRegistry()
    private val audit = RecordingAudit()
    private val publisher = RecordingPublisher()
    private val detail = FakeDetailService()

    private fun service(gateway: FakeGateway) = DefaultQuoteService(
        gateway = gateway,
        catalog = OnePropertyCatalog(QuoteFixtures.property),
        audit = audit,
        publisher = publisher,
        properties = CheckoutProperties(),
        meters = meters,
        clock = clock,
        detail = detail,
    )

    private fun gatewayReturning(result: GatewayResult<PriceCheck>) = FakeGateway { result }

    private fun verified(outcome: QuoteOutcome) = (outcome as QuoteOutcome.Verified).response

    private fun unverified(outcome: QuoteOutcome) = outcome as QuoteOutcome.Unverified

    @Test
    fun `Q1 공급사 금액이 표시 금액과 같으면 MATCH다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(184_000))))

        val response = verified(svc.quote(QuoteFixtures.input(184_000), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("MATCH")
        assertThat(response.totalMinor).isEqualTo(184_000)
        assertThat(response.currency).isEqualTo("KRW")
        assertThat(response.checkedAtMs).isEqualTo(1_795_889_123_456)
        assertThat(response.validUntilMs).isEqualTo(1_795_889_183_456)
    }

    @Test
    fun `Q2 공급사 금액이 다르면 CHANGED와 공급사의 금액을 돌려준다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(190_000))))

        val response = verified(svc.quote(QuoteFixtures.input(184_000), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("CHANGED")
        assertThat(response.totalMinor).isEqualTo(190_000)
    }

    @Test
    fun `Q3 품절이면 SOLD_OUT이고 금액이 없다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.soldOut())))

        val response = verified(svc.quote(QuoteFixtures.input(), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("SOLD_OUT")
        assertThat(response.totalMinor).isNull()
    }

    @Test
    fun `Q3 품절이면 그 요금 유형의 SOLD_OUT 관측을 CHECKOUT 출처로 발행한다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.soldOut())))

        svc.quote(QuoteFixtures.input(), QuoteFixtures.context)

        val observation = publisher.published.single()
        assertThat(observation.state).isEqualTo(io.github.pkdgood.metasearchlayer.core.model.StockState.SOLD_OUT)
        assertThat(observation.source).isEqualTo(io.github.pkdgood.metasearchlayer.core.model.ObservationSource.CHECKOUT)
        assertThat(observation.options).isEmpty()
        assertThat(observation.rateType.value).isEqualTo("A")
        assertThat(observation.propertyId.value).isEqualTo("p000123")
        assertThat(observation.stay.key).isEqualTo("2027-01-10:2:2-0")
        assertThat(observation.version).isEqualTo(78)
        assertThat(observation.requestedAt).isEqualTo(Instant.ofEpochMilli(1_795_889_123_456))
    }

    @Test
    fun `1단계에서는 금액이 바뀌거나 같은 결과와 확인 불가는 발행하지 않는다`() {
        service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(190_000)))).quote(QuoteFixtures.input(), QuoteFixtures.context)
        service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(184_000)))).quote(QuoteFixtures.input(), QuoteFixtures.context)
        service(gatewayReturning(GatewayResult.NoBudget)).quote(QuoteFixtures.input(), QuoteFixtures.context)

        assertThat(publisher.published).isEmpty()
    }

    @Test
    fun `Q7 발행이 실패하거나 예외를 던져도 응답은 정상이다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.soldOut())))

        publisher.behavior = { false }
        assertThat(verified(svc.quote(QuoteFixtures.input(), QuoteFixtures.context)).result).isEqualTo("SOLD_OUT")
        publisher.behavior = { error("broker 장애") }
        assertThat(verified(svc.quote(QuoteFixtures.input(), QuoteFixtures.context)).result).isEqualTo("SOLD_OUT")
        assertThat(audit.quotes).hasSize(2)
    }

    @Test
    fun `Q6 같은 대상에 동시 요청 100개가 오면 게이트웨이 호출은 1회이고 결과는 모두 같다`() {
        val threads = 100
        val started = java.util.concurrent.CountDownLatch(threads)
        val gateway = FakeGateway {
            started.await()
            Thread.sleep(300) // 나머지 스레드가 진행 중인 확인에 합류할 시간. 공급사의 응답 지연을 흉내 낸다
            GatewayResult.Ok(QuoteFixtures.soldOut())
        }
        val svc = service(gateway)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)

        val futures = (1..threads).map { i ->
            pool.submit<QuoteOutcome> {
                started.countDown()
                svc.quote(QuoteFixtures.input(), RequestContext("req-$i", "client-$i"))
            }
        }
        val outcomes = futures.map { it.get() }
        pool.shutdown()

        assertThat(gateway.priceCheckCalls.get()).isEqualTo(1)
        assertThat(outcomes).hasSize(threads)
        assertThat(outcomes.toSet()).hasSize(1)
        assertThat(publisher.published).hasSize(1)
        assertThat(audit.quotes).hasSize(threads)
    }

    @Test
    fun `표시 금액이 다른 동시 요청도 공급사 호출은 1회이고 판정은 요청마다 다르다`() {
        val started = java.util.concurrent.CountDownLatch(2)
        val gateway = FakeGateway {
            started.await()
            Thread.sleep(200)
            GatewayResult.Ok(QuoteFixtures.available(184_000))
        }
        val svc = service(gateway)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)

        val same = pool.submit<QuoteOutcome> { started.countDown(); svc.quote(QuoteFixtures.input(184_000), QuoteFixtures.context) }
        val other = pool.submit<QuoteOutcome> { started.countDown(); svc.quote(QuoteFixtures.input(100_000), QuoteFixtures.context) }
        val results = listOf(verified(same.get()).result, verified(other.get()).result)
        pool.shutdown()

        assertThat(gateway.priceCheckCalls.get()).isEqualTo(1)
        assertThat(results).containsExactlyInAnyOrder("MATCH", "CHANGED")
    }

    @Test
    fun `확인이 끝난 뒤의 요청은 앞선 결과를 재사용하지 않고 공급사에 다시 묻는다`() {
        val gateway = gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(184_000)))
        val svc = service(gateway)

        svc.quote(QuoteFixtures.input(), QuoteFixtures.context)
        svc.quote(QuoteFixtures.input(), QuoteFixtures.context)

        assertThat(gateway.priceCheckCalls.get()).isEqualTo(2)
    }

    @Test
    fun `공급사가 유효 시간을 주지 않으면 validUntilMs는 null이다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(184_000, validUntilMs = null))))

        val response = verified(svc.quote(QuoteFixtures.input(), QuoteFixtures.context))

        assertThat(response.validUntilMs).isNull()
    }

    @Test
    fun `Q4 예산이 없으면 NO_BUDGET으로 확인 불가다`() {
        val gateway = gatewayReturning(GatewayResult.NoBudget)

        val outcome = unverified(service(gateway).quote(QuoteFixtures.input(), QuoteFixtures.context))

        assertThat(outcome.reason).isEqualTo("NO_BUDGET")
        assertThat(outcome.retryAfterMs).isEqualTo(1000)
    }

    @Test
    fun `Q5 공급사 시간 초과는 TIMEOUT으로 확인 불가다`() {
        val gateway = gatewayReturning(GatewayResult.Failed(FailureKind.TIMEOUT, "느림"))

        val outcome = unverified(service(gateway).quote(QuoteFixtures.input(), QuoteFixtures.context))

        assertThat(outcome.reason).isEqualTo("TIMEOUT")
    }

    @Test
    fun `한도 초과는 SUPPLIER_THROTTLED이고 그 밖의 실패는 SUPPLIER_FAILED다`() {
        val throttled = gatewayReturning(GatewayResult.Throttled(null))
        val failed = gatewayReturning(GatewayResult.Failed(FailureKind.SERVER_ERROR, "500"))

        assertThat(unverified(service(throttled).quote(QuoteFixtures.input(), QuoteFixtures.context)).reason)
            .isEqualTo("SUPPLIER_THROTTLED")
        assertThat(unverified(service(failed).quote(QuoteFixtures.input(), QuoteFixtures.context)).reason)
            .isEqualTo("SUPPLIER_FAILED")
    }

    @Test
    fun `게이트웨이에는 설정의 타임아웃과 요청 값을 그대로 넘긴다`() {
        var seen: io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest? = null
        val gateway = FakeGateway { seen = it; GatewayResult.NoBudget }

        service(gateway).quote(QuoteFixtures.input(), QuoteFixtures.context)

        assertThat(seen!!.timeout.toMillis()).isEqualTo(5000)
        assertThat(seen!!.optionId.value).isEqualTo("p000123-r02-o03")
        assertThat(seen!!.stay.key).isEqualTo("2027-01-10:2:2-0")
    }

    @Test
    fun `모르는 숙소나 그 숙소를 팔지 않는 공급사는 대상 없음이고 게이트웨이를 부르지 않는다`() {
        val gateway = gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(1)))
        val svc = service(gateway)

        assertThatThrownBy {
            svc.quote(QuoteFixtures.input().copy(propertyId = io.github.pkdgood.metasearchlayer.core.model.PropertyId("p999999")), QuoteFixtures.context)
        }.isInstanceOf(QuoteTargetNotFound::class.java)
        assertThatThrownBy {
            svc.quote(QuoteFixtures.input().copy(supplierId = SupplierId("S9")), QuoteFixtures.context)
        }.isInstanceOf(QuoteTargetNotFound::class.java)
        assertThat(gateway.priceCheckCalls.get()).isZero()
    }

    @Test
    fun `모든 확인에 대조용 기록을 남긴다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(190_000))))

        svc.quote(QuoteFixtures.input(184_000), QuoteFixtures.context)
        service(gatewayReturning(GatewayResult.NoBudget)).quote(QuoteFixtures.input(), QuoteFixtures.context)

        val changed = audit.quotes[0]
        assertThat(changed.result).isEqualTo("CHANGED")
        assertThat(changed.displayedTotalMinor).isEqualTo(184_000)
        assertThat(changed.totalMinor).isEqualTo(190_000)
        assertThat(changed.validUntilMs).isEqualTo(1_795_889_183_456)
        assertThat(changed.requestId).isEqualTo("req-1")
        assertThat(changed.clientId).isEqualTo("client-1")
        assertThat(changed.stayKey).isEqualTo("2027-01-10:2:2-0")
        assertThat(changed.atMs).isEqualTo(1_795_889_124_000)
        val unverified = audit.quotes[1]
        assertThat(unverified.result).isEqualTo("UNVERIFIED")
        assertThat(unverified.reason).isEqualTo("NO_BUDGET")
        assertThat(unverified.totalMinor).isNull()
    }

    @Test
    fun `대조용 기록 발행이 예외를 던져도 응답은 정상이다`() {
        val failing = object : io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder by audit {
            override fun quote(record: io.github.pkdgood.metasearchlayer.core.event.QuoteRecord) = error("kafka 장애")
        }
        val svc = DefaultQuoteService(
            gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(184_000))),
            OnePropertyCatalog(QuoteFixtures.property), failing, publisher, CheckoutProperties(), meters, clock, detail,
        )

        val response = verified(svc.quote(QuoteFixtures.input(), QuoteFixtures.context))

        assertThat(response.result).isEqualTo("MATCH")
    }

    @Test
    fun `결제 확인 지표 둘이 올라간다`() {
        val svc = service(gatewayReturning(GatewayResult.Ok(QuoteFixtures.available(184_000))))
        service(gatewayReturning(GatewayResult.NoBudget)).quote(QuoteFixtures.input(), QuoteFixtures.context)

        svc.quote(QuoteFixtures.input(), QuoteFixtures.context)

        assertThat(meters.get("metasearchlayer_quote_total").tags("sid", "S1", "result", "MATCH", "reason", "none").counter().count()).isEqualTo(1.0)
        assertThat(meters.get("metasearchlayer_quote_total").tags("sid", "S1", "result", "UNVERIFIED", "reason", "NO_BUDGET").counter().count()).isEqualTo(1.0)
        assertThat(meters.get("metasearchlayer_quote_seconds").tag("sid", "S1").timer().count()).isEqualTo(2)
    }
}
