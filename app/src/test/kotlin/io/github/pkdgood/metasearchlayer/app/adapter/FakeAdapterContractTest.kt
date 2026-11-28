package io.github.pkdgood.metasearchlayer.app.adapter

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StockState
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
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * 검증 묶음 자체를 확인하기 위한 가짜 어댑터. HTTP 없이 상황에 따라 정해진 답을 낸다.
 * [bug]로 일부러 규칙을 어기게 해서, 묶음이 그것을 잡는지 본다.
 */
class FakeAdapter(
    override val capabilities: Capabilities,
    private val soldOutIsExplicit: Boolean,
    private val supportsBlocked: Boolean,
    private val bug: Bug? = null,
) : SupplierAdapter {
    enum class Bug { THROWS_ON_SERVER_ERROR, WRONG_FAILURE_KIND_ON_MALFORMED, ALLOWS_OVERSIZED_BATCH }

    override val supplierId = SupplierId("S1")
    var situation: Situation = Situation.TWO_PROPERTIES_AVAILABLE
    private val clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC)

    override fun fetchRates(request: RateRequest): AdapterResult<List<Observation>> {
        if (bug != Bug.ALLOWS_OVERSIZED_BATCH) {
            require(request.propertyIds.size <= capabilities.batchSize) { "묶음 크기 초과" }
        }
        return when (situation) {
            Situation.OVER_LIMIT -> AdapterResult.Throttled(null)
            Situation.BLOCKED -> AdapterResult.Blocked(null)
            Situation.SERVER_ERROR ->
                if (bug == Bug.THROWS_ON_SERVER_ERROR) error("서버 오류") else AdapterResult.Failed(FailureKind.SERVER_ERROR, "503")
            Situation.SLOW -> AdapterResult.Failed(FailureKind.TIMEOUT, "시간 초과")
            Situation.MALFORMED_ITEM ->
                AdapterResult.Failed(if (bug == Bug.WRONG_FAILURE_KIND_ON_MALFORMED) FailureKind.OTHER else FailureKind.MALFORMED, "금액")
            Situation.AUTH_REJECTED -> AdapterResult.Failed(FailureKind.AUTH, "401")
            Situation.ONE_AVAILABLE_ONE_SOLD_OUT -> {
                val first = observation(request, request.propertyIds[0], StockState.AVAILABLE)
                val second = if (soldOutIsExplicit) listOf(observation(request, request.propertyIds[1], StockState.SOLD_OUT)) else emptyList()
                AdapterResult.Ok(listOf(first) + second)
            }
            else -> AdapterResult.Ok(request.propertyIds.map { observation(request, it, StockState.AVAILABLE) })
        }
    }

    override fun priceCheck(request: PriceCheckRequest): AdapterResult<PriceCheck> {
        val now = clock.instant()
        val validUntil = (capabilities.priceCheck as? PriceCheckSupport.Dedicated)?.let { now.plus(it.validity) }
        return when (situation) {
            Situation.PRICE_CHECK_SOLD_OUT -> AdapterResult.Ok(PriceCheck(StockState.SOLD_OUT, null, null, now.toEpochMilli(), validUntil, now))
            Situation.OVER_LIMIT -> AdapterResult.Throttled(null)
            Situation.SERVER_ERROR -> AdapterResult.Failed(FailureKind.SERVER_ERROR, "503")
            Situation.AUTH_REJECTED -> AdapterResult.Failed(FailureKind.AUTH, "401")
            Situation.SLOW -> AdapterResult.Failed(FailureKind.TIMEOUT, "시간 초과")
            else -> AdapterResult.Ok(PriceCheck(StockState.AVAILABLE, 184_000, "KRW", now.toEpochMilli(), validUntil, now))
        }
    }

    private fun observation(request: RateRequest, propertyId: PropertyId, state: StockState): Observation {
        val now = clock.instant()
        val version = if (capabilities.providesVersion) 1_795_889_123_456 else now.toEpochMilli()
        val options = if (state == StockState.AVAILABLE) {
            listOf(
                OptionPrice(
                    RoomTypeId("${propertyId.value}-r01"), OptionId("${propertyId.value}-r01-o01"),
                    request.rateType, 184_000, "KRW", version,
                ),
            )
        } else {
            emptyList()
        }
        return Observation(supplierId, propertyId, request.stay, request.rateType, state, options, version, now, request.source)
    }
}

private fun capabilities(providesVersion: Boolean, priceCheck: PriceCheckSupport) = Capabilities(
    batchSize = 2,
    rateTypes = listOf(RateType("A")),
    limit = LimitSpec.Rate(600, Duration.ofSeconds(60), true),
    priceCheck = priceCheck,
    providesVersion = providesVersion,
)

/** 방언 A와 같은 성질(품절 명시, 버전 제공, 전용 가격 확인, 차단 없음)의 가짜. */
class ExplicitSoldOutFakeContractTest : AdapterContractTest() {
    private val fake = FakeAdapter(
        capabilities(providesVersion = true, priceCheck = PriceCheckSupport.Dedicated(Duration.ofSeconds(60))),
        soldOutIsExplicit = true,
        supportsBlocked = false,
    )

    override fun adapter() = fake
    override fun stub(situation: Situation) { fake.situation = situation }
    override val soldOutIsExplicit = true
    override val supportsBlocked = false
}

/** 반대 성질(품절 생략, 버전 없음, 요금 조회로 가격 확인, 차단 있음)의 가짜. C4와 C11을 실제로 돌린다. */
class ImplicitSoldOutFakeContractTest : AdapterContractTest() {
    private val fake = FakeAdapter(
        capabilities(providesVersion = false, priceCheck = PriceCheckSupport.ViaRates),
        soldOutIsExplicit = false,
        supportsBlocked = true,
    )

    override fun adapter() = fake
    override fun stub(situation: Situation) { fake.situation = situation }
    override val soldOutIsExplicit = false
}

/** 규칙을 어기는 가짜 어댑터를 묶음에 넣으면 해당 경우가 실패해야 한다. */
class AdapterContractTestSelfCheck {
    private fun contractOf(bug: FakeAdapter.Bug): AdapterContractTest {
        val fake = FakeAdapter(
            capabilities(providesVersion = true, priceCheck = PriceCheckSupport.Dedicated(Duration.ofSeconds(60))),
            soldOutIsExplicit = true,
            supportsBlocked = false,
            bug = bug,
        )
        return object : AdapterContractTest() {
            override fun adapter() = fake
            override fun stub(situation: Situation) { fake.situation = situation }
            override val soldOutIsExplicit = true
            override val supportsBlocked = false
        }
    }

    @Test
    fun `예외를 던지는 어댑터는 C14에서 잡힌다`() {
        val contract = contractOf(FakeAdapter.Bug.THROWS_ON_SERVER_ERROR)

        assertThatThrownBy { contract.`C14 어떤 상황에서도 예외가 밖으로 나오지 않는다`() }.isInstanceOf(AssertionError::class.java)
        assertThatThrownBy { contract.`C5 서버 오류면 Failed SERVER_ERROR를 돌려준다`() }.isInstanceOf(RuntimeException::class.java)
    }

    @Test
    fun `깨진 항목에 다른 실패 종류를 돌려주는 어댑터는 C7에서 잡힌다`() {
        val contract = contractOf(FakeAdapter.Bug.WRONG_FAILURE_KIND_ON_MALFORMED)

        assertThatThrownBy { contract.`C7 항목 하나의 금액이 깨지면 관측 없이 Failed MALFORMED를 돌려준다`() }
            .isInstanceOf(AssertionError::class.java)
    }

    @Test
    fun `묶음 크기를 넘어도 받아들이는 어댑터는 C10에서 잡힌다`() {
        val contract = contractOf(FakeAdapter.Bug.ALLOWS_OVERSIZED_BATCH)

        assertThatThrownBy { contract.`C10 묶음 크기를 넘는 요청은 IllegalArgumentException이다`() }
            .isInstanceOf(AssertionError::class.java)
    }
}
