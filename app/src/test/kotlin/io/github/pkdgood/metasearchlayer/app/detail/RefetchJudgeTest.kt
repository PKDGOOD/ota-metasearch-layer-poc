package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.catalog.pid
import io.github.pkdgood.metasearchlayer.app.sync.ChangeRates
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.math.exp

/** 09 문서 2절 K1 ~ K6 (판단 자체. 게이트웨이를 부르는지와 K7은 DefaultDetailServiceTest) */
class RefetchJudgeTest {
    private val p = pid(1)
    private val stay = DetailApiFixture.STAY
    private val a = listOf(RateType("A"))
    private val ab = listOf(RateType("A"), RateType("B"))

    private class FixedRates(private val perSec: Double) : ChangeRates {
        override fun perSec(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery) = perSec

        override fun perSecMany(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>) =
            propertyIds.associateWith { perSec }
    }

    private fun perHour(changes: Double) = changes / 3600.0

    private fun judge(perSec: Double, threshold: Double = 0.1) =
        RefetchJudge(FixedRates(perSec), fixedClock(), DetailProperties(recheckThreshold = threshold))

    private fun confirmedAgo(age: Duration, state: StockState = StockState.AVAILABLE) =
        stay(SUPPLIER_S1, "A" to rate(opt(p, 1, 1, "A", 100_000), state = state, requestedAt = NOW.minus(age)))

    private fun needs(judge: RefetchJudge, stored: io.github.pkdgood.metasearchlayer.app.store.SupplierStay?, types: List<RateType> = a) =
        judge.needsRefetch(SUPPLIER_S1, p, stay, stored, types)

    @Test
    fun `K1 - 시간당 0_05 변경에서 10초 전에 확인한 값은 대상이 아니다`() {
        assertThat(needs(judge(perHour(0.05)), confirmedAgo(Duration.ofSeconds(10)))).isFalse()
    }

    @Test
    fun `K2 - 시간당 0_05 변경에서 3시간 전에 확인한 값은 대상이다`() {
        assertThat(needs(judge(perHour(0.05)), confirmedAgo(Duration.ofHours(3)))).isTrue()
    }

    @Test
    fun `K3 - 저장값이 없으면 대상이다`() {
        assertThat(needs(judge(perHour(0.05)), null)).isTrue()
    }

    @Test
    fun `K4 - 요금 유형 A, B 중 A만 저장돼 있으면 대상이다`() {
        val fresh = confirmedAgo(Duration.ZERO)

        assertThat(needs(judge(perHour(0.05)), fresh, ab)).isTrue()
        assertThat(needs(judge(perHour(0.05)), fresh, a)).isFalse()
    }

    @Test
    fun `K5 - p가 기준과 정확히 같으면 대상이 아니다`() {
        val delta = perHour(0.05)
        val age = Duration.ofHours(3)
        val pExact = 1 - exp(-delta * (age.toMillis() / 1000.0))

        assertThat(needs(judge(delta, threshold = pExact), confirmedAgo(age))).isFalse()
        assertThat(needs(judge(delta, threshold = Math.nextDown(pExact)), confirmedAgo(age))).isTrue()
    }

    @Test
    fun `K6 - 품절인 저장값도 p가 기준을 넘으면 대상이다`() {
        val soldOut = confirmedAgo(Duration.ofHours(3), StockState.SOLD_OUT)

        assertThat(needs(judge(perHour(0.05)), soldOut)).isTrue()
        assertThat(needs(judge(perHour(0.05)), confirmedAgo(Duration.ofSeconds(10), StockState.SOLD_OUT))).isFalse()
    }

    @Test
    fun `요금 유형 중 가장 이른 확인 시각으로 나이를 잰다`() {
        val mixed = stay(
            SUPPLIER_S1,
            "A" to rate(opt(p, 1, 1, "A", 100_000), requestedAt = NOW),
            "B" to rate(opt(p, 1, 2, "B", 90_000), requestedAt = NOW.minus(Duration.ofHours(3))),
        )

        assertThat(needs(judge(perHour(0.05)), mixed, ab)).isTrue()
    }

    @Test
    fun `확인 시각이 지금보다 뒤여도 나이는 0으로 본다`() {
        val future = stay(SUPPLIER_S1, "A" to rate(opt(p, 1, 1, "A", 100_000), requestedAt = NOW.plusSeconds(30)))

        assertThat(needs(judge(perHour(10.0)), future)).isFalse()
    }
}
