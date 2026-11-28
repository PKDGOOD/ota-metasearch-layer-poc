package io.github.pkdgood.metasearchlayer.app.adapter.a

import io.github.pkdgood.metasearchlayer.app.adapter.AdapterContractTest
import io.github.pkdgood.metasearchlayer.app.adapter.FakeSupplierIdMapping
import io.github.pkdgood.metasearchlayer.app.adapter.Situation
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 방언 A 어댑터가 검증 묶음 C1 ~ C14를 통과하는지(C4는 차단이 없어 건너뜀)와 방언 A 고유의 동작. */
class DialectAAdapterTest : AdapterContractTest() {
    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private val meters = SimpleMeterRegistry()
    private lateinit var stub: DialectAStub
    private lateinit var adapter: DialectAAdapter

    @BeforeEach
    fun start() {
        stub = DialectAStub("S1", "test-secret-s1")
        adapter = DialectAAdapter(
            DialectAConfig(
                SupplierId("S1"), 250, listOf(RateType("A"), RateType("B")),
                LimitSpec.Rate(600, Duration.ofSeconds(60), true), Duration.ofSeconds(60),
                stub.baseUrl, "test-key-s1", "test-secret-s1",
            ),
            FakeSupplierIdMapping(), Clock.fixed(now, ZoneOffset.UTC), meters,
        )
    }

    @AfterEach
    fun stop() = stub.close()

    override fun adapter() = adapter
    override fun stub(situation: Situation) { stub.situation = situation }
    override val soldOutIsExplicit = true
    override val supportsBlocked = false

    private val stay = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0))
    private fun rateRequest(vararg ids: String) = RateRequest(
        stay, ids.map(::PropertyId), RateType("B"), ObservationSource.CHECKOUT, Duration.ofSeconds(2),
    )

    @Test
    fun `요금 조회는 서명 헤더와 공급사 쪽 ID, 조합을 담아 보낸다`() {
        adapter.fetchRates(rateRequest("p000001", "p000002"))

        val received = stub.requests.single()
        assertThat(received.path).isEqualTo("/a/S1/rates")
        assertThat(received.timestamp).isEqualTo(now.epochSecond.toString())
        assertThat(received.body).contains("\"hotelIds\":[\"s1-h-1001\",\"s1-h-1002\"]")
            .contains("\"checkIn\":\"2027-01-10\"", "\"nights\":2", "\"adults\":2", "\"children\":0", "\"rateType\":\"B\"")
    }

    @Test
    fun `관측에는 요청 시각, 출처, 요금 유형, 공급사가 준 버전이 실린다`() {
        val result = adapter.fetchRates(rateRequest("p000001"))

        val observation = (result as AdapterResult.Ok).value.single()
        assertThat(observation.requestedAt).isEqualTo(now)
        assertThat(observation.source).isEqualTo(ObservationSource.CHECKOUT)
        assertThat(observation.rateType).isEqualTo(RateType("B"))
        assertThat(observation.version).isEqualTo(DialectAStub.VERSION)
        val option = observation.options.single()
        assertThat(option.roomTypeId.value).isEqualTo("p000001-r02")
        assertThat(option.optionId.value).isEqualTo("p000001-r02-o03")
        assertThat(option.totalMinor).isEqualTo(184_000L)
        assertThat(option.currency).isEqualTo("KRW")
    }

    @Test
    fun `모르는 공급사 쪽 ID의 항목은 버리고 개수를 지표로 센다`() {
        stub.situation = Situation.UNKNOWN_SUPPLIER_ID

        adapter.fetchRates(rateRequest("p000001", "p000002"))

        assertThat(meters.counter("metasearchlayer.adapter.unmapped", "sid", "S1").count()).isEqualTo(1.0)
    }

    @Test
    fun `서비스 쪽 ID를 공급사 쪽으로 바꾸지 못한 숙소는 요청에서 빼고 센다`() {
        val result = adapter.fetchRates(rateRequest("p000001", "p999999"))

        assertThat((result as AdapterResult.Ok).value.map { it.propertyId.value }).containsExactly("p000001")
        assertThat(stub.requests.single().body).contains("\"hotelIds\":[\"s1-h-1001\"]")
        assertThat(meters.counter("metasearchlayer.adapter.unmapped", "sid", "S1").count()).isEqualTo(1.0)
    }

    @Test
    fun `한도 초과의 429는 대기 시간 없는 Throttled이고 다시 시도하지 않는다`() {
        stub.situation = Situation.OVER_LIMIT

        val result = adapter.fetchRates(rateRequest("p000001"))

        assertThat(result).isEqualTo(AdapterResult.Throttled(null))
        assertThat(stub.requests).hasSize(1)
    }

    @Test
    fun `서명이 틀리면 스텁이 거부해 AUTH 실패가 된다`() {
        val wrongSecret = DialectAAdapter(
            DialectAConfig(
                SupplierId("S1"), 250, listOf(RateType("A")), LimitSpec.Rate(600, Duration.ofSeconds(60), true),
                Duration.ofSeconds(60), stub.baseUrl, "test-key-s1", "wrong-secret",
            ),
            FakeSupplierIdMapping(), Clock.fixed(now, ZoneOffset.UTC), meters,
        )

        val result = wrongSecret.fetchRates(rateRequest("p000001").copy(rateType = RateType("A")))

        assertThat(result).isInstanceOf(AdapterResult.Failed::class.java)
        assertThat((result as AdapterResult.Failed).kind.name).isEqualTo("AUTH")
    }

    @Test
    fun `연결할 수 없으면 Failed CONNECT이다`() {
        val closed = DialectAStub("S1", "test-secret-s1")
        val url = closed.baseUrl
        closed.close()
        val offline = DialectAAdapter(
            DialectAConfig(
                SupplierId("S1"), 250, listOf(RateType("B")), LimitSpec.Rate(600, Duration.ofSeconds(60), true),
                Duration.ofSeconds(60), url, "test-key-s1", "test-secret-s1",
            ),
            FakeSupplierIdMapping(), Clock.fixed(now, ZoneOffset.UTC), meters,
        )

        val result = offline.fetchRates(rateRequest("p000001"))

        assertThat((result as AdapterResult.Failed).kind.name).isEqualTo("CONNECT")
    }

    @Test
    fun `능력 선언은 프로필 값과 방언의 성질을 담는다`() {
        assertThat(adapter.capabilities.batchSize).isEqualTo(250)
        assertThat(adapter.capabilities.rateTypes).containsExactly(RateType("A"), RateType("B"))
        assertThat(adapter.capabilities.limit).isEqualTo(LimitSpec.Rate(600, Duration.ofSeconds(60), true))
        assertThat(adapter.capabilities.priceCheck).isEqualTo(PriceCheckSupport.Dedicated(Duration.ofSeconds(60)))
        assertThat(adapter.capabilities.providesVersion).isTrue()
    }

    @Test
    fun `품절 항목은 SOLD_OUT 관측이 된다`() {
        stub.situation = Situation.ONE_AVAILABLE_ONE_SOLD_OUT

        val result = adapter.fetchRates(rateRequest("p000001", "p000002"))

        val soldOut = (result as AdapterResult.Ok).value.single { it.state == StockState.SOLD_OUT }
        assertThat(soldOut.propertyId.value).isEqualTo("p000002")
    }

    private fun priceCheckRequest() = PriceCheckRequest(
        PropertyId("p000001"), RoomTypeId("p000001-r02"), OptionId("p000001-r02-o03"), RateType("A"), stay, Duration.ofSeconds(2),
    )

    private fun assertMalformed(result: AdapterResult<*>) {
        assertThat(result).isInstanceOf(AdapterResult.Failed::class.java)
        assertThat((result as AdapterResult.Failed).kind).isEqualTo(FailureKind.MALFORMED)
    }

    @Test
    fun `가격 확인의 음수 금액은 MALFORMED다`() {
        stub.rawOk = """{"available":true,"total":-1,"currency":"KRW","version":1,"validUntil":2}"""

        assertMalformed(adapter.priceCheck(priceCheckRequest()))
    }

    @Test
    fun `요금 조회의 음수 금액은 전체를 MALFORMED로 돌려준다`() {
        stub.rawOk = """{"results":[
            {"hotelId":"s1-h-1001","roomId":"rm02","rateId":"rt03","total":184000,"currency":"KRW","available":true,"version":1},
            {"hotelId":"s1-h-1002","roomId":"rm02","rateId":"rt03","total":-5,"currency":"KRW","available":true,"version":1}]}"""

        assertMalformed(adapter.fetchRates(rateRequest("p000001", "p000002")))
    }

    @Test
    fun `가격 확인에 지원하지 않는 요금 유형을 주면 보내지 않고 IllegalArgumentException이다`() {
        assertThatThrownBy { adapter.priceCheck(priceCheckRequest().copy(rateType = RateType("Z"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(stub.requests).isEmpty()
    }

    @Test
    fun `요청하지 않은 숙소의 항목은 매핑이 되어도 관측을 내지 않고 세지도 않는다`() {
        stub.situation = Situation.TWO_PROPERTIES_AVAILABLE

        val result = adapter.fetchRates(rateRequest("p000001").copy(propertyIds = listOf(PropertyId("p000001"))))

        // 스텁은 요청한 숙소만 답하므로, 요청에 없는 숙소를 직접 섞어 본다
        stub.rawOk = """{"results":[
            {"hotelId":"s1-h-1001","roomId":"rm02","rateId":"rt03","total":1,"currency":"KRW","available":true,"version":1},
            {"hotelId":"s1-h-1002","roomId":"rm02","rateId":"rt03","total":1,"currency":"KRW","available":true,"version":1}]}"""
        val mixed = adapter.fetchRates(rateRequest("p000001"))

        assertThat((result as AdapterResult.Ok).value).hasSize(1)
        assertThat((mixed as AdapterResult.Ok).value.map { it.propertyId.value }).containsExactly("p000001")
        assertThat(meters.counter("metasearchlayer.adapter.unmapped", "sid", "S1").count()).isEqualTo(0.0)
    }

    @Test
    fun `200인데 본문이 비었거나 공백뿐이면 MALFORMED다`() {
        for (raw in listOf("", "   \n")) {
            stub.rawOk = raw

            assertMalformed(adapter.fetchRates(rateRequest("p000001")))
            assertMalformed(adapter.priceCheck(priceCheckRequest()))
        }
    }

    @Test
    fun `KRW가 아닌 통화는 요금 조회와 가격 확인 모두 MALFORMED다`() {
        stub.rawOk = """{"results":[{"hotelId":"s1-h-1001","roomId":"rm02","rateId":"rt03","total":1,"currency":"USD","available":true,"version":1}]}"""
        assertMalformed(adapter.fetchRates(rateRequest("p000001")))

        stub.rawOk = """{"available":true,"total":1,"currency":"USD","version":1,"validUntil":2}"""
        assertMalformed(adapter.priceCheck(priceCheckRequest()))
    }

    @Test
    fun `가격 확인의 숙소나 객실이 옵션과 맞지 않으면 보내지 않고 IllegalArgumentException이다`() {
        assertThatThrownBy { adapter.priceCheck(priceCheckRequest().copy(propertyId = PropertyId("p000002"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { adapter.priceCheck(priceCheckRequest().copy(roomTypeId = RoomTypeId("p000001-r09"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(stub.requests).isEmpty()
    }
}
