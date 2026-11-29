package io.github.pkdgood.metasearchlayer.app.adapter

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.LocalDate

/** 스텁이 다음 요청에 답할 상황(02 문서). 마지막 둘은 가격 확인 항목(C12, C13)을 위해 더한 것이다. */
enum class Situation {
    TWO_PROPERTIES_AVAILABLE,
    ONE_AVAILABLE_ONE_SOLD_OUT,
    OVER_LIMIT,
    BLOCKED,
    SERVER_ERROR,
    SLOW,
    MALFORMED_ITEM,
    UNKNOWN_SUPPLIER_ID,
    AUTH_REJECTED,
    PRICE_CHECK_AVAILABLE,
    PRICE_CHECK_SOLD_OUT,
}

/**
 * 모든 어댑터가 통과해야 하는 경우 C1 ~ C14(02 문서).
 * 어댑터가 쓰는 ID 표는 서비스 쪽 [PROPERTY_1], [PROPERTY_2], [OPTION_1]을 공급사 쪽 ID로 바꿀 수 있어야 한다.
 */
abstract class AdapterContractTest {
    abstract fun adapter(): SupplierAdapter

    /** 스텁이 다음 요청에 아래 상황으로 답하게 한다. */
    abstract fun stub(situation: Situation)

    /**
     * 어댑터가 품절을 `SOLD_OUT` 관측으로 내면 true, 관측을 내지 않으면 false.
     * 응답이 품절을 명시하는지와는 다르다(방언 B는 응답에서 빠지지만 어댑터가 `SOLD_OUT` 관측을 낸다, A12).
     */
    abstract val soldOutIsExplicit: Boolean

    /** 방언에 차단이 없으면 false로 오버라이드한다. C4를 건너뛴다. */
    open val supportsBlocked: Boolean = true

    /** (2단계) 한도를 넘는 즉시 차단되는 방언이면 true. C3이 Throttled 대신 Blocked를 기대한다. */
    open val overLimitIsBlocked: Boolean = false

    private val stay = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0))
    private val timeout = Duration.ofMillis(300)

    /** 요금 조회에 싣는 숙소. 묶음 크기가 1이면 하나뿐이다(2단계). */
    private fun requested(): List<PropertyId> = listOf(PROPERTY_1, PROPERTY_2).take(minOf(2, adapter().capabilities.batchSize))

    private fun rateRequest(
        properties: List<PropertyId> = requested(),
        timeout: Duration = this.timeout,
    ) = RateRequest(stay, properties, adapter().capabilities.rateTypes.first(), ObservationSource.SYNC, timeout)

    private fun priceCheckRequest() = PriceCheckRequest(
        PROPERTY_1, RoomTypeId("p000001-r01"), OPTION_1, adapter().capabilities.rateTypes.first(), stay, Duration.ofSeconds(2),
    )

    private fun fetch(situation: Situation, properties: List<PropertyId> = requested()): AdapterResult<List<Observation>> {
        stub(situation)
        return adapter().fetchRates(rateRequest(properties = properties, timeout = Duration.ofSeconds(2)))
    }

    private fun assertFailed(result: AdapterResult<*>, kind: FailureKind) {
        assertThat(result).isInstanceOf(AdapterResult.Failed::class.java)
        assertThat((result as AdapterResult.Failed).kind).isEqualTo(kind)
    }

    @Test
    fun `C1 요청한 숙소가 모두 팔 수 있으면 숙소마다 서비스 쪽 ID의 AVAILABLE 관측 하나를 돌려준다`() {
        val result = fetch(Situation.TWO_PROPERTIES_AVAILABLE)

        val observations = (result as AdapterResult.Ok).value
        assertThat(observations).hasSameSizeAs(requested())
        assertThat(observations.map { it.propertyId }).containsExactlyInAnyOrderElementsOf(requested())
        assertThat(observations).allSatisfy {
            assertThat(it.state).isEqualTo(StockState.AVAILABLE)
            assertThat(it.supplierId).isEqualTo(adapter().supplierId)
            assertThat(it.options).isNotEmpty()
            assertThat(it.options).allSatisfy { option ->
                assertThat(option.totalMinor).isPositive()
                assertThat(option.roomTypeId.value).startsWith(it.propertyId.value)
                assertThat(option.optionId.value).startsWith(it.propertyId.value)
            }
        }
    }

    @Test
    fun `C2 한 숙소가 품절이면 방언이 선언한 방식으로 품절을 나타낸다`() {
        // 묶음 크기가 1이면 품절 쪽(PROPERTY_2) 하나만 요청한다. 팔 수 있는 쪽은 C1이 본다.
        val batched = adapter().capabilities.batchSize >= 2
        val result = fetch(Situation.ONE_AVAILABLE_ONE_SOLD_OUT, if (batched) requested() else listOf(PROPERTY_2))

        val observations = (result as AdapterResult.Ok).value
        if (batched) {
            val available = observations.single { it.propertyId == PROPERTY_1 }
            assertThat(available.state).isEqualTo(StockState.AVAILABLE)
        }
        val soldOut = observations.firstOrNull { it.propertyId == PROPERTY_2 }
        if (soldOutIsExplicit) {
            assertThat(soldOut).isNotNull
            assertThat(soldOut!!.state).isEqualTo(StockState.SOLD_OUT)
            assertThat(soldOut.options).isEmpty()
        } else {
            assertThat(soldOut).isNull()
        }
    }

    @Test
    fun `C3 한도 초과면 Throttled를 돌려준다 넘는 즉시 차단되는 방언은 Blocked를 돌려준다`() {
        val expected = if (overLimitIsBlocked) AdapterResult.Blocked::class.java else AdapterResult.Throttled::class.java

        assertThat(fetch(Situation.OVER_LIMIT)).isInstanceOf(expected)
    }

    @Test
    fun `C4 차단이면 Blocked를 돌려준다`() {
        assumeTrue(supportsBlocked, "이 방언에는 차단이 없다")

        assertThat(fetch(Situation.BLOCKED)).isInstanceOf(AdapterResult.Blocked::class.java)
    }

    @Test
    fun `C5 서버 오류면 Failed SERVER_ERROR를 돌려준다`() {
        assertFailed(fetch(Situation.SERVER_ERROR), FailureKind.SERVER_ERROR)
    }

    @Test
    fun `C6 응답이 timeout보다 늦으면 timeout에 200ms를 더한 안에 Failed TIMEOUT을 돌려준다`() {
        stub(Situation.SLOW)
        val start = System.nanoTime()

        val result = adapter().fetchRates(rateRequest())

        val elapsed = Duration.ofNanos(System.nanoTime() - start)
        assertFailed(result, FailureKind.TIMEOUT)
        assertThat(elapsed).isLessThan(timeout.plusMillis(200))
    }

    @Test
    fun `C7 항목 하나의 금액이 깨지면 관측 없이 Failed MALFORMED를 돌려준다`() {
        assertFailed(fetch(Situation.MALFORMED_ITEM), FailureKind.MALFORMED)
    }

    @Test
    fun `C8 모르는 공급사 쪽 ID가 섞여 있으면 그 항목만 빠진다`() {
        val result = fetch(Situation.UNKNOWN_SUPPLIER_ID)

        val observations = (result as AdapterResult.Ok).value
        assertThat(observations.map { it.propertyId }).containsExactlyInAnyOrderElementsOf(requested())
    }

    @Test
    fun `C9 인증이 거부되면 Failed AUTH를 돌려준다`() {
        assertFailed(fetch(Situation.AUTH_REJECTED), FailureKind.AUTH)
    }

    @Test
    fun `C10 묶음 크기를 넘는 요청은 IllegalArgumentException이다`() {
        val tooMany = (1..adapter().capabilities.batchSize + 1).map { PropertyId("p%06d".format(it)) }

        assertThatThrownBy { adapter().fetchRates(rateRequest(properties = tooMany)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `C11 버전을 주지 않는 공급사는 관측의 버전이 요청 시각의 epoch 밀리초다`() {
        assumeTrue(!adapter().capabilities.providesVersion, "이 방언은 공급사가 버전을 준다")

        val observations = (fetch(Situation.TWO_PROPERTIES_AVAILABLE) as AdapterResult.Ok).value

        assertThat(observations).allSatisfy {
            assertThat(it.version).isEqualTo(it.requestedAt.toEpochMilli())
            assertThat(it.options).allSatisfy { option -> assertThat(option.version).isEqualTo(it.requestedAt.toEpochMilli()) }
        }
    }

    @Test
    fun `C12 가격 확인에서 팔 수 있으면 AVAILABLE과 금액을 주고 validUntil은 능력 선언을 따른다`() {
        stub(Situation.PRICE_CHECK_AVAILABLE)

        val result = adapter().priceCheck(priceCheckRequest())

        val check = (result as AdapterResult.Ok).value
        assertThat(check.state).isEqualTo(StockState.AVAILABLE)
        assertThat(check.totalMinor).isPositive()
        assertThat(check.currency).isNotNull()
        when (adapter().capabilities.priceCheck) {
            is PriceCheckSupport.Dedicated -> assertThat(check.validUntil).isNotNull()
            PriceCheckSupport.ViaRates -> assertThat(check.validUntil).isNull()
        }
    }

    @Test
    fun `C13 가격 확인에서 품절이면 SOLD_OUT이고 금액이 없다`() {
        stub(Situation.PRICE_CHECK_SOLD_OUT)

        val result = adapter().priceCheck(priceCheckRequest())

        val check = (result as AdapterResult.Ok).value
        assertThat(check.state).isEqualTo(StockState.SOLD_OUT)
        assertThat(check.totalMinor).isNull()
    }

    @Test
    fun `C14 어떤 상황에서도 예외가 밖으로 나오지 않는다`() {
        val situations = Situation.entries.filter { supportsBlocked || it != Situation.BLOCKED }

        for (situation in situations) {
            stub(situation)
            assertThat(runCatching { adapter().fetchRates(rateRequest()) }.exceptionOrNull())
                .describedAs("fetchRates, $situation").isNull()
            stub(situation)
            assertThat(runCatching { adapter().priceCheck(priceCheckRequest().copy(timeout = timeout)) }.exceptionOrNull())
                .describedAs("priceCheck, $situation").isNull()
        }
    }

    companion object {
        val PROPERTY_1 = PropertyId("p000001")
        val PROPERTY_2 = PropertyId("p000002")
        val OPTION_1 = OptionId("p000001-r01-o01")
    }
}
