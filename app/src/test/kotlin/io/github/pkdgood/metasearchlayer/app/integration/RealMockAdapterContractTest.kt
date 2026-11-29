package io.github.pkdgood.metasearchlayer.app.integration

import io.github.pkdgood.metasearchlayer.app.adapter.AdapterContractTest
import io.github.pkdgood.metasearchlayer.app.adapter.Situation
import io.github.pkdgood.metasearchlayer.app.adapter.a.DialectAAdapter
import io.github.pkdgood.metasearchlayer.app.adapter.a.DialectAConfig
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedConfig
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInfo
import java.time.Clock
import java.time.Duration

/**
 * 방언 A 어댑터의 검증 묶음(C1 ~ C14)을 HTTP 스텁이 아니라 실제 mock-supplier(컨테이너)를 상대로 돌린다.
 * 상황은 mock의 관리용 API(03 문서 6절)로 만든다.
 *
 * 실제 mock으로 만들 수 있는 상황만 돌린다. 나머지는 [stub]에서 `assumeTrue(false)`로 건너뛴다.
 *
 * | 상황 | 만드는 방법 |
 * | --- | --- |
 * | TWO_PROPERTIES_AVAILABLE, PRICE_CHECK_AVAILABLE | 혼란 값을 정상으로 두고 시드가 정한 재고를 그대로 쓴다 |
 * | OVER_LIMIT | `limitPermits = 0` |
 * | SERVER_ERROR | `errorRate = 1.0` |
 * | SLOW | `latencyMultiplier = 50` (중앙값 20초) |
 * | AUTH_REJECTED | 틀린 secret으로 만든 어댑터 |
 *
 * 건너뛰는 상황(mock으로 재현할 수 없음):
 * - ONE_AVAILABLE_ONE_SOLD_OUT, PRICE_CHECK_SOLD_OUT (C2, C13): 관리용 API에 재고를 정하는 기능이 없다. 재고는 시드가 정하고
 *   검증 묶음의 조합과 숙소가 고정이라, 한쪽을 품절로 만들면 C1이 깨진다.
 * - MALFORMED_ITEM (C7): mock은 항상 형식이 맞는 응답만 낸다.
 * - UNKNOWN_SUPPLIER_ID (C8): mock이 모르는 ID를 응답에 섞을 수 없다. 이 상황은 정상 응답과 같아져 C1을 되풀이할 뿐이다.
 * - BLOCKED (C4): 방언 A에는 차단이 없다([supportsBlocked]).
 * - C11: 방언 A는 공급사가 버전을 준다.
 *
 * C14는 모든 상황을 돌리는데, 건너뛰는 상황은 정상 상태로 두고 돌린다(예외가 안 나오는 것만 보므로 의미가 줄 뿐 틀리지 않는다).
 */
@Tag("slow")
class RealMockAdapterContractTest : AdapterContractTest() {
    private val catalog = SeedCatalog(
        SeedConfig(
            seed = MockSupplierFixture.SEED,
            properties = MockSupplierFixture.PROPERTIES,
            regions = MockSupplierFixture.REGIONS,
        ),
    )
    private lateinit var adapter: DialectAAdapter
    private var runningC14 = false

    @BeforeEach
    fun start(info: TestInfo) {
        runningC14 = info.testMethod.get().name.startsWith("C14")
        adapter = adapterWith("test-secret-s1")
    }

    override fun adapter() = adapter

    override val soldOutIsExplicit = true
    override val supportsBlocked = false

    override fun stub(situation: Situation) {
        if (situation in UNSUPPORTED) {
            assumeTrue(runningC14, "실제 mock으로 만들 수 없는 상황: $situation")
        }
        MockSupplierFixture.reset()
        MockSupplierFixture.chaos(NORMAL)
        adapter = adapterWith(if (situation == Situation.AUTH_REJECTED) "wrong-secret" else "test-secret-s1")
        when (situation) {
            Situation.OVER_LIMIT -> MockSupplierFixture.chaos("""{"limitPermits": 0}""")
            Situation.SERVER_ERROR -> MockSupplierFixture.chaos("""{"errorRate": 1.0}""")
            Situation.SLOW -> MockSupplierFixture.chaos("""{"latencyMultiplier": 50}""")
            else -> Unit
        }
    }

    private fun adapterWith(secret: String) = DialectAAdapter(
        DialectAConfig(
            SupplierId(MockSupplierFixture.SUPPLIER), 250, listOf(RateType("A"), RateType("B")),
            LimitSpec.Rate(600, Duration.ofSeconds(60), true), Duration.ofSeconds(60),
            MockSupplierFixture.baseUrl, "test-key-s1", secret,
        ),
        catalog, Clock.systemUTC(), SimpleMeterRegistry(),
    )

    private companion object {
        /** 정상 상태: 오류 없음, 지연을 줄여 2초 제한 안에 답하게, 가격이 그사이 바뀌지 않게 */
        const val NORMAL = """{"latencyMultiplier": 0.05, "errorRate": 0.0, "limitPermits": 600, "changeRateMultiplier": 0.0}"""

        val UNSUPPORTED = setOf(
            Situation.ONE_AVAILABLE_ONE_SOLD_OUT,
            Situation.PRICE_CHECK_SOLD_OUT,
            Situation.MALFORMED_ITEM,
            Situation.UNKNOWN_SUPPLIER_ID,
        )
    }
}
