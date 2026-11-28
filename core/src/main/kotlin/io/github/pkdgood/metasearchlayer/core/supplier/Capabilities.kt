package io.github.pkdgood.metasearchlayer.core.supplier

import io.github.pkdgood.metasearchlayer.core.model.RateType
import java.time.Duration

/**
 * 어댑터의 능력 선언. 값은 공급사 프로필(03 문서)에서 읽는다.
 * 예외는 방언의 성질 자체인 것(priceCheck가 Dedicated인지 ViaRates인지, providesVersion)이다.
 */
data class Capabilities(
    /** 한 번에 물을 수 있는 숙소 수. 1 이상 */
    val batchSize: Int,
    /** 유형마다 따로 호출해야 한다. 비어 있지 않다 */
    val rateTypes: List<RateType>,
    val limit: LimitSpec,
    val priceCheck: PriceCheckSupport,
    /** false면 어댑터가 요청 시각을 버전으로 쓴다 */
    val providesVersion: Boolean,
)

sealed interface LimitSpec {
    /** 일정 시간에 몇 번까지. windowAligned가 true면 공급사가 시계에 맞춘 고정 구간으로 센다. */
    data class Rate(val permits: Int, val per: Duration, val windowAligned: Boolean) : LimitSpec

    /** 동시에 몇 개까지. */
    data class Concurrency(val permits: Int) : LimitSpec
}

sealed interface PriceCheckSupport {
    /** 전용 API가 있고 응답이 validity 동안 유효하다. */
    data class Dedicated(val validity: Duration) : PriceCheckSupport

    /** 전용 API가 없다. 어댑터가 요금 조회로 대신하고 유효 시간은 없다. */
    data object ViaRates : PriceCheckSupport
}
