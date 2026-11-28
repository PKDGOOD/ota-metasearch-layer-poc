package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.app.budget.BudgetClient
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class DefaultSupplierGatewayTest {
    private val sid = SupplierId("S1")
    private val meters = SimpleMeterRegistry()
    private val capabilities = Capabilities(
        batchSize = 5,
        rateTypes = listOf(RateType("RO")),
        limit = LimitSpec.Rate(60, Duration.ofSeconds(60), windowAligned = false),
        priceCheck = PriceCheckSupport.ViaRates,
        providesVersion = true,
    )

    private class FakeAdapter(
        override val supplierId: SupplierId,
        override val capabilities: Capabilities,
        var ratesResult: AdapterResult<List<Observation>>,
        var priceCheckResult: AdapterResult<PriceCheck> = AdapterResult.Failed(FailureKind.OTHER, "unused"),
    ) : SupplierAdapter {
        var calls = 0

        override fun fetchRates(request: RateRequest): AdapterResult<List<Observation>> {
            calls++
            return ratesResult
        }

        override fun priceCheck(request: PriceCheckRequest): AdapterResult<PriceCheck> {
            calls++
            return priceCheckResult
        }
    }

    private class FakeBudget(var allow: Boolean) : BudgetClient {
        val asked = mutableListOf<BudgetClass>()

        override fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean {
            asked.add(budgetClass)
            return allow
        }
    }

    private fun rateRequest() = RateRequest(
        stay = StayQuery(java.time.LocalDate.of(2027, 1, 10), 2, io.github.pkdgood.metasearchlayer.core.model.Occupancy(2, 0)),
        propertyIds = listOf(PropertyId("P1")),
        rateType = RateType("RO"),
        source = ObservationSource.SYNC,
        timeout = Duration.ofSeconds(5),
    )

    private fun gateway(adapter: FakeAdapter, budget: FakeBudget) =
        DefaultSupplierGateway({ adapter }, budget, meters)

    private fun count(name: String, vararg tags: String): Double = meters.counter(name, *tags).count()

    @Test
    fun `G1 예산이 없으면 NoBudget이고 어댑터를 부르지 않는다`() {
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Ok(emptyList()))
        val gateway = gateway(adapter, FakeBudget(allow = false))

        val result = gateway.fetchRates(sid, rateRequest(), BudgetClass.BACKGROUND)

        assertThat(result).isEqualTo(GatewayResult.NoBudget)
        assertThat(adapter.calls).isZero()
        assertThat(count("metasearchlayer_gateway_calls_total", "sid", "S1", "op", "rates", "class", "BACKGROUND", "outcome", "no_budget")).isEqualTo(1.0)
    }

    @Test
    fun `G2 어댑터가 Throttled면 Throttled이고 지표가 늘어난다`() {
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Throttled(Duration.ofSeconds(3)))
        val gateway = gateway(adapter, FakeBudget(allow = true))

        val result = gateway.fetchRates(sid, rateRequest(), BudgetClass.BACKGROUND)

        assertThat(result).isInstanceOf(GatewayResult.Throttled::class.java)
        assertThat(count("metasearchlayer_gateway_calls_total", "sid", "S1", "op", "rates", "class", "BACKGROUND", "outcome", "throttled")).isEqualTo(1.0)
    }

    @Test
    fun `어댑터가 Blocked면 until을 blockedUntil로 실어 Throttled를 돌려준다`() {
        val until = Instant.parse("2027-01-01T00:00:00Z")
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Blocked(until))
        val gateway = gateway(adapter, FakeBudget(allow = true))

        val result = gateway.fetchRates(sid, rateRequest(), BudgetClass.BACKGROUND)

        assertThat(result).isEqualTo(GatewayResult.Throttled(until))
    }

    @Test
    fun `G3 어댑터가 Ok면 관측을 그대로 Ok로 전달한다`() {
        val observations = emptyList<Observation>()
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Ok(observations))
        val gateway = gateway(adapter, FakeBudget(allow = true))

        val result = gateway.fetchRates(sid, rateRequest(), BudgetClass.BACKGROUND)

        assertThat(result).isEqualTo(GatewayResult.Ok(observations))
        assertThat((result as GatewayResult.Ok).value).isSameAs(observations)
        assertThat(count("metasearchlayer_gateway_calls_total", "sid", "S1", "op", "rates", "class", "BACKGROUND", "outcome", "ok")).isEqualTo(1.0)
    }

    @Test
    fun `어댑터가 Failed면 종류와 상세를 그대로 담아 Failed를 돌려준다`() {
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Failed(FailureKind.TIMEOUT, "slow"))
        val gateway = gateway(adapter, FakeBudget(allow = true))

        val result = gateway.fetchRates(sid, rateRequest(), BudgetClass.BACKGROUND)

        assertThat(result).isEqualTo(GatewayResult.Failed(FailureKind.TIMEOUT, "slow"))
    }

    @Test
    fun `priceCheck는 항상 CHECKOUT 등급으로 예산을 묻는다`() {
        val adapter = FakeAdapter(
            sid, capabilities, AdapterResult.Ok(emptyList()),
            priceCheckResult = AdapterResult.Failed(FailureKind.OTHER, "x"),
        )
        val budget = FakeBudget(allow = true)

        gateway(adapter, budget).priceCheck(
            sid,
            PriceCheckRequest(
                propertyId = PropertyId("P1"),
                roomTypeId = io.github.pkdgood.metasearchlayer.core.model.RoomTypeId("R1"),
                optionId = io.github.pkdgood.metasearchlayer.core.model.OptionId("O1"),
                rateType = RateType("RO"),
                stay = rateRequest().stay,
                timeout = Duration.ofSeconds(5),
            ),
        )

        assertThat(budget.asked).containsExactly(BudgetClass.CHECKOUT)
        assertThat(count("metasearchlayer_gateway_calls_total", "sid", "S1", "op", "price_check", "class", "CHECKOUT", "outcome", "failed")).isEqualTo(1.0)
    }

    @Test
    fun `탐색 표시가 있는 스레드에서 부르면 on_browse 지표가 올라가고 호출은 막지 않는다`() {
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Ok(emptyList()))
        val gateway = gateway(adapter, FakeBudget(allow = true))

        val result = BrowseMarker.during("list") { gateway.fetchRates(sid, rateRequest(), BudgetClass.BACKGROUND) }

        assertThat(result).isInstanceOf(GatewayResult.Ok::class.java)
        assertThat(count("metasearchlayer_gateway_calls_on_browse_total", "endpoint", "list")).isEqualTo(1.0)
    }

    @Test
    fun `탐색 표시가 없으면 on_browse 지표는 올라가지 않는다`() {
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Ok(emptyList()))
        val gateway = gateway(adapter, FakeBudget(allow = true))

        gateway.fetchRates(sid, rateRequest(), BudgetClass.BACKGROUND)

        assertThat(meters.find("metasearchlayer_gateway_calls_on_browse_total").counters()).isEmpty()
    }

    @Test
    fun `capabilities는 어댑터의 능력 선언을 돌려준다`() {
        val adapter = FakeAdapter(sid, capabilities, AdapterResult.Ok(emptyList()))

        assertThat(gateway(adapter, FakeBudget(true)).capabilities(sid)).isSameAs(capabilities)
    }
}
