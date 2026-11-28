package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class CellFetcherTest {
    private val sid = SupplierId("S1")
    private val ids = (1..3).map { PropertyId("p$it") }
    private val meters = SimpleMeterRegistry()
    private val gateway = FakeGateway()
    private val publisher = FakePublisher()
    private val fetcher = CellFetcher(gateway, publisher, meters, Duration.ofSeconds(5))

    @Test
    fun `성공하면 요청한 숙소 전부의 관측을 발행하고 Done을 돌려준다`() {
        val outcome = fetcher.fetch(sid, STAY, ids)

        assertThat(outcome).isEqualTo(FetchOutcome.Done)
        assertThat(publisher.published.map { it.propertyId }).containsExactlyElementsOf(ids)
        assertThat(gateway.calls.single().propertyIds).containsExactlyElementsOf(ids)
    }

    @Test
    fun `Y4 요금 유형이 둘이면 유형마다 한 번씩 부른다`() {
        gateway.caps = capabilities(rateTypes = listOf("A", "B"))

        fetcher.fetch(sid, STAY, ids)

        assertThat(gateway.calls.map { it.rateType.value }).containsExactly("A", "B")
    }

    @Test
    fun `호출은 BACKGROUND 등급이고 출처는 SYNC다`() {
        fetcher.fetch(sid, STAY, ids)

        assertThat(gateway.budgetClasses).containsExactly(BudgetClass.BACKGROUND)
        assertThat(gateway.calls.single().source).isEqualTo(ObservationSource.SYNC)
    }

    @Test
    fun `Y5 예산이 없으면 되돌리라고 하고 500ms 쉰다`() {
        gateway.respond = { GatewayResult.NoBudget }

        val outcome = fetcher.fetch(sid, STAY, ids)

        assertThat(outcome).isEqualTo(FetchOutcome.Retry(500))
        assertThat(publisher.published).isEmpty()
    }

    @Test
    fun `한도 초과를 받으면 되돌리라고 하고 2초 쉰다`() {
        gateway.respond = { GatewayResult.Throttled(Instant.EPOCH) }

        assertThat(fetcher.fetch(sid, STAY, ids)).isEqualTo(FetchOutcome.Retry(2000))
    }

    @Test
    fun `실패하면 아무것도 발행하지 않고 되돌리라고 한다`() {
        gateway.respond = { GatewayResult.Failed(FailureKind.TIMEOUT, "t") }

        assertThat(fetcher.fetch(sid, STAY, ids)).isEqualTo(FetchOutcome.Retry(0))
        assertThat(publisher.published).isEmpty()
    }

    @Test
    fun `Y6 발행이 실패하면 되돌리라고 한다`() {
        publisher.succeed = false

        assertThat(fetcher.fetch(sid, STAY, ids)).isEqualTo(FetchOutcome.Retry(0))
    }

    @Test
    fun `첫 유형은 성공하고 둘째가 실패하면 첫 유형의 관측은 발행하고 되돌리라고 한다`() {
        gateway.caps = capabilities(rateTypes = listOf("A", "B"))
        val default = gateway.respond
        gateway.respond = { req -> if (req.rateType.value == "A") default(req) else GatewayResult.Failed(FailureKind.OTHER, "x") }

        val outcome = fetcher.fetch(sid, STAY, ids)

        assertThat(outcome).isEqualTo(FetchOutcome.Retry(0))
        assertThat(publisher.published).hasSize(3)
        assertThat(publisher.published.map { it.rateType.value }.toSet()).containsExactly("A")
    }

    @Test
    fun `호출 지표와 호출당 숙소 수 지표가 오른다`() {
        fetcher.fetch(sid, STAY, ids)
        gateway.respond = { GatewayResult.NoBudget }
        fetcher.fetch(sid, STAY, ids)

        assertThat(meters.counter("metasearchlayer_sync_calls_total", "sid", "S1", "outcome", "ok").count()).isEqualTo(1.0)
        assertThat(meters.counter("metasearchlayer_sync_calls_total", "sid", "S1", "outcome", "no_budget").count()).isEqualTo(1.0)
        val perCall = meters.summary("metasearchlayer_sync_items_per_call", "sid", "S1")
        assertThat(perCall.count()).isEqualTo(1)
        assertThat(perCall.totalAmount()).isEqualTo(3.0)
    }
}
