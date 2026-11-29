package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.app.sync.ChangeRates
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import java.time.Clock
import java.time.Duration
import kotlin.math.exp

/**
 * 공급사마다 다시 물을지 판단한다(09 문서 2절). 저장값과 [ChangeRates]만 읽고 공급사를 부르지 않는다.
 *
 * `p = 1 − exp(−Δ × age)`가 기준을 넘으면 대상이다. age는 요금 유형별 확인 시각 중 가장 이른 것부터 지금까지의 초.
 */
class RefetchJudge(
    private val changeRates: ChangeRates,
    private val clock: Clock,
    private val props: DetailProperties,
) {
    /**
     * [stored]는 저장소의 그 공급사 값(없으면 null), [rateTypes]는 능력 선언의 요금 유형.
     * 품절인 값도 같은 식으로 판단한다. 요금 유형 하나라도 낡았거나 저장되지 않았으면 대상이다.
     */
    fun needsRefetch(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        stored: SupplierStay?,
        rateTypes: List<RateType>,
    ): Boolean {
        if (stored == null || !stored.byRateType.keys.containsAll(rateTypes)) return true
        val ageSeconds = Duration.between(stored.confirmedAt, clock.instant()).toMillis().coerceAtLeast(0) / 1000.0
        val delta = changeRates.perSec(supplierId, propertyId, stay)
        return 1 - exp(-delta * ageSeconds) > props.recheckThreshold
    }
}
