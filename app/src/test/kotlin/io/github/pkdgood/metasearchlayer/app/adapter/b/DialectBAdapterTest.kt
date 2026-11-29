package io.github.pkdgood.metasearchlayer.app.adapter.b

import io.github.pkdgood.metasearchlayer.app.adapter.AdapterContractTest
import io.github.pkdgood.metasearchlayer.app.adapter.FakeSupplierIdMapping
import io.github.pkdgood.metasearchlayer.app.adapter.Situation
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.FailureKind
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference

/** 방언 B 어댑터가 검증 묶음 C1 ~ C14를 통과하는지(한도 초과는 Blocked)와 방언 B 고유의 동작 BB1 ~ BB9. BB10은 등록부 테스트에 있다. */
class DialectBAdapterTest : AdapterContractTest() {
    /** 테스트가 시각을 앞으로 돌릴 수 있는 시계 */
    private class MovableClock(start: Instant) : Clock() {
        private val now = AtomicReference(start)
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = now.get()
        fun advance(by: Duration) { now.updateAndGet { it.plus(by) } }
    }

    private val start = Instant.parse("2027-01-01T00:00:00Z")
    private val blockFor = Duration.ofSeconds(60)
    private val clock = MovableClock(start)
    private val meters = SimpleMeterRegistry()
    private lateinit var stub: DialectBStub
    private lateinit var adapter: DialectBAdapter

    private fun config(baseUrl: String, key: String = "test-key-s2", rateTypes: List<RateType> = listOf(RateType("A"))) = DialectBConfig(
        SupplierId("S2"), 1, rateTypes, LimitSpec.Rate(10, Duration.ofSeconds(1), true), blockFor, baseUrl, key,
    )

    @BeforeEach
    fun start() {
        stub = DialectBStub("S2", "test-key-s2")
        adapter = DialectBAdapter(config(stub.baseUrl), FakeSupplierIdMapping(), clock, meters)
    }

    @AfterEach
    fun stop() = stub.close()

    override fun adapter() = adapter
    override fun stub(situation: Situation) { stub.situation = situation }
    override val soldOutIsExplicit = true
    override val supportsBlocked = true
    override val overLimitIsBlocked = true

    private val stay = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 1))
    private fun rateRequest(id: String = "p000001") = RateRequest(
        stay, listOf(PropertyId(id)), RateType("A"), ObservationSource.CHECKOUT, Duration.ofSeconds(2),
    )

    private fun priceCheckRequest() = PriceCheckRequest(
        PropertyId("p000001"), RoomTypeId("p000001-r01"), OptionId("p000001-r01-o01"), RateType("A"), stay, Duration.ofSeconds(2),
    )

    private fun assertFailed(result: AdapterResult<*>, kind: FailureKind) {
        assertThat(result).isInstanceOf(AdapterResult.Failed::class.java)
        assertThat((result as AdapterResult.Failed).kind).isEqualTo(kind)
    }

    private fun unmappedCount() = meters.counter("metasearchlayer.adapter.unmapped", "sid", "S2").count()

    @Test
    fun `BB1 요금 조회는 GET으로 숙소 하나와 날짜, 인원을 쿼리에, 키를 헤더에 담아 보낸다`() {
        adapter.fetchRates(rateRequest())

        val received = stub.requests.single()
        assertThat(received.path).isEqualTo("/b/S2/availability")
        assertThat(received.query).containsExactlyInAnyOrderEntriesOf(
            mapOf("hotel" to "s1-h-1001", "arrival" to "2027-01-10", "departure" to "2027-01-12", "adults" to "2", "children" to "1"),
        )
        assertThat(received.apiKey).isEqualTo("test-key-s2")
    }

    @Test
    fun `BB2 amount와 tax를 더해 최소 단위의 총액으로 바꾸고 버전은 요청 시각이다`() {
        val result = adapter.fetchRates(rateRequest())

        val observation = (result as AdapterResult.Ok).value.single()
        assertThat(observation.state).isEqualTo(StockState.AVAILABLE)
        val option = observation.options.single()
        assertThat(option.totalMinor).isEqualTo(184_000L)
        assertThat(option.currency).isEqualTo("KRW")
        assertThat(option.roomTypeId.value).isEqualTo("p000001-r01")
        assertThat(option.optionId.value).isEqualTo("p000001-r01-o01")
        assertThat(observation.requestedAt).isEqualTo(start)
        assertThat(observation.version).isEqualTo(start.toEpochMilli())
        assertThat(observation.source).isEqualTo(ObservationSource.CHECKOUT)
        assertThat(observation.rateType).isEqualTo(RateType("A"))
    }

    @Test
    fun `BB3 최소 단위로 떨어지지 않는 금액과 KRW가 아닌 통화는 각각 MALFORMED다`() {
        stub.rawOk = """{"status":"ok","data":{"hotels":[${DialectBStub.hotelOffer("s1-h-1001", amount = "100.50", tax = "0.00")}]}}"""
        assertFailed(adapter.fetchRates(rateRequest()), FailureKind.MALFORMED)

        stub.rawOk = """{"status":"ok","data":{"hotels":[{"code":"s1-h-1001","rooms":[{"roomCode":"rm01","rates":[
            {"rateCode":"rt01","amount":"100.00","tax":"10.00","currency":"USD"}]}]}]}}"""
        assertFailed(adapter.fetchRates(rateRequest()), FailureKind.MALFORMED)
    }

    @Test
    fun `BB4 RATE_LIMIT_EXCEEDED는 요청 직전이 아니라 응답을 받은 시각에 blockFor를 더한 Blocked다`() {
        stub.situation = Situation.OVER_LIMIT
        val serverDelay = Duration.ofSeconds(3)
        stub.onRequest = { clock.advance(serverDelay) }

        val result = adapter.fetchRates(rateRequest())

        assertThat(result).isEqualTo(AdapterResult.Blocked(start.plus(serverDelay).plus(blockFor)))
        assertThat(stub.requests).hasSize(1)
    }

    @Test
    fun `BB5 INVALID_PARAMETER는 OTHER, 모르는 code와 status 없음은 MALFORMED다`() {
        stub.rawOk = """{"status":"error","error":{"code":"INVALID_PARAMETER","message":"x"}}"""
        assertFailed(adapter.fetchRates(rateRequest()), FailureKind.OTHER)

        stub.rawOk = """{"status":"error","error":{"code":"SOMETHING_NEW","message":"x"}}"""
        assertFailed(adapter.fetchRates(rateRequest()), FailureKind.MALFORMED)

        stub.rawOk = """{"data":{"hotels":[]}}"""
        assertFailed(adapter.fetchRates(rateRequest()), FailureKind.MALFORMED)
    }

    @Test
    fun `BB6 가격 확인에서 숙소가 응답에 없으면 SOLD_OUT이고 validUntil이 없다`() {
        stub.rawOk = """{"status":"ok","data":{"hotels":[]}}"""

        val result = adapter.priceCheck(priceCheckRequest())

        val check = (result as AdapterResult.Ok).value
        assertThat(check.state).isEqualTo(StockState.SOLD_OUT)
        assertThat(check.totalMinor).isNull()
        assertThat(check.validUntil).isNull()
        assertThat(check.version).isEqualTo(start.toEpochMilli())
        assertThat(check.requestedAt).isEqualTo(start)
    }

    @Test
    fun `BB7 가격 확인 한 번은 공급사 호출 한 번이다`() {
        adapter.priceCheck(priceCheckRequest())

        assertThat(stub.requests).hasSize(1)
        assertThat(stub.requests.single().query["hotel"]).isEqualTo("s1-h-1001")
    }

    @Test
    fun `BB8 응답에 있는 숙소의 옵션이 모두 매핑에 없으면 그 숙소의 관측을 내지 않고 센다`() {
        stub.rawOk = """{"status":"ok","data":{"hotels":[{"code":"s1-h-1001","rooms":[{"roomCode":"zz01","rates":[
            {"rateCode":"yy01","amount":"100.00","tax":"10.00","currency":"KRW"}]}]}]}}"""

        val result = adapter.fetchRates(rateRequest())

        assertThat((result as AdapterResult.Ok).value).isEmpty()
        assertThat(unmappedCount()).isEqualTo(1.0)
    }

    @Test
    fun `BB9 요금 유형 B로 요청하면 보내지 않고 IllegalArgumentException이다`() {
        assertThatThrownBy { adapter.fetchRates(rateRequest().copy(rateType = RateType("B"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { adapter.priceCheck(priceCheckRequest().copy(rateType = RateType("B"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(stub.requests).isEmpty()
    }

    @Test
    fun `성공 응답에서 빠진 숙소만 SOLD_OUT 관측이 되고 오류 응답과 시간 초과에서는 관측이 없다`() {
        stub.situation = Situation.ONE_AVAILABLE_ONE_SOLD_OUT
        val soldOut = (adapter.fetchRates(rateRequest("p000002")) as AdapterResult.Ok).value.single()
        assertThat(soldOut.propertyId.value).isEqualTo("p000002")
        assertThat(soldOut.state).isEqualTo(StockState.SOLD_OUT)
        assertThat(soldOut.options).isEmpty()
        assertThat(soldOut.version).isEqualTo(start.toEpochMilli())

        for (situation in listOf(Situation.AUTH_REJECTED, Situation.SERVER_ERROR, Situation.MALFORMED_ITEM, Situation.BLOCKED)) {
            stub.situation = situation
            assertThat(adapter.fetchRates(rateRequest("p000002")))
                .describedAs("$situation").isNotInstanceOf(AdapterResult.Ok::class.java)
        }
    }

    @Test
    fun `모르는 공급사 쪽 ID의 숙소는 버리고 숙소마다 센다`() {
        stub.situation = Situation.UNKNOWN_SUPPLIER_ID

        val result = adapter.fetchRates(rateRequest())

        assertThat((result as AdapterResult.Ok).value.map { it.propertyId.value }).containsExactly("p000001")
        assertThat(unmappedCount()).isEqualTo(1.0)
    }

    @Test
    fun `서비스 쪽 ID를 공급사 쪽으로 바꾸지 못한 숙소는 보내지 않고 센다`() {
        val result = adapter.fetchRates(rateRequest("p999999"))

        assertThat((result as AdapterResult.Ok).value).isEmpty()
        assertThat(stub.requests).isEmpty()
        assertThat(unmappedCount()).isEqualTo(1.0)
    }

    @Test
    fun `키가 틀리면 스텁의 INVALID_API_KEY가 AUTH 실패가 된다`() {
        val wrongKey = DialectBAdapter(config(stub.baseUrl, key = "wrong"), FakeSupplierIdMapping(), clock, meters)

        assertFailed(wrongKey.fetchRates(rateRequest()), FailureKind.AUTH)
    }

    @Test
    fun `연결할 수 없으면 Failed CONNECT이다`() {
        val closed = DialectBStub("S2", "test-key-s2")
        val url = closed.baseUrl
        closed.close()
        val offline = DialectBAdapter(config(url), FakeSupplierIdMapping(), clock, meters)

        assertFailed(offline.fetchRates(rateRequest()), FailureKind.CONNECT)
    }

    @Test
    fun `200인데 본문이 비었거나 JSON이 아니면 MALFORMED다`() {
        for (raw in listOf("", "   \n", "Service Unavailable", "[]")) {
            stub.rawOk = raw

            assertFailed(adapter.fetchRates(rateRequest()), FailureKind.MALFORMED)
            assertFailed(adapter.priceCheck(priceCheckRequest()), FailureKind.MALFORMED)
        }
    }

    @Test
    fun `응답의 구조가 깨지면 MALFORMED다 음수 금액과 문자열이 아닌 금액을 포함한다`() {
        val broken = listOf(
            """{"status":"ok","data":{}}""",
            """{"status":"ok","data":{"hotels":[{"code":"s1-h-1001"}]}}""",
            """{"status":"ok","data":{"hotels":[${DialectBStub.hotelOffer("s1-h-1001", amount = "-1.00", tax = "0.00")}]}}""",
            """{"status":"ok","data":{"hotels":[{"code":"s1-h-1001","rooms":[{"roomCode":"rm01","rates":[
                {"rateCode":"rt01","amount":167273,"tax":"16727.00","currency":"KRW"}]}]}]}}""",
        )
        for (raw in broken) {
            stub.rawOk = raw

            assertFailed(adapter.fetchRates(rateRequest()), FailureKind.MALFORMED)
        }
    }

    @Test
    fun `가격 확인의 숙소나 객실이 옵션과 맞지 않으면 보내지 않고 IllegalArgumentException이다`() {
        assertThatThrownBy { adapter.priceCheck(priceCheckRequest().copy(propertyId = PropertyId("p000002"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { adapter.priceCheck(priceCheckRequest().copy(roomTypeId = RoomTypeId("p000001-r09"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(stub.requests).isEmpty()
    }

    @Test
    fun `능력 선언은 프로필 값과 방언의 성질을 담는다`() {
        assertThat(adapter.capabilities.batchSize).isEqualTo(1)
        assertThat(adapter.capabilities.rateTypes).containsExactly(RateType("A"))
        assertThat(adapter.capabilities.limit).isEqualTo(LimitSpec.Rate(10, Duration.ofSeconds(1), true))
        assertThat(adapter.capabilities.priceCheck).isEqualTo(PriceCheckSupport.ViaRates)
        assertThat(adapter.capabilities.providesVersion).isFalse()
    }

    @Test
    fun `묶음 크기가 1이 아니거나 요금 유형이 A 하나가 아닌 설정은 만들 때 거부한다`() {
        assertThatThrownBy { DialectBAdapter(config(stub.baseUrl).copy(batchSize = 2), FakeSupplierIdMapping(), clock, meters) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy {
            DialectBAdapter(config(stub.baseUrl, rateTypes = listOf(RateType("A"), RateType("B"))), FakeSupplierIdMapping(), clock, meters)
        }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
