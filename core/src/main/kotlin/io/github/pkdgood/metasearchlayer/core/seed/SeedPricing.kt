package io.github.pkdgood.metasearchlayer.core.seed

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.ln
import kotlin.math.pow

interface BasePricing {
    /** 그 날짜 1박의 기본가. 통화 최소 단위. */
    fun nightlyBase(supplierId: SupplierId, optionId: OptionId, date: LocalDate): Long

    /** 조합의 총액. 정원 초과나 박수 조건 미달이면 null. */
    fun stayTotal(
        supplierId: SupplierId,
        optionId: OptionId,
        rateType: RateType,
        stay: StayQuery,
        nightly: (LocalDate) -> Long,
    ): Long?
}

/**
 * 가격과 재고의 처음 값, 그리고 변경이 일어나는 방식의 시드 쪽 규칙. 전부 순수 함수다.
 * 상태를 가지고 변경을 이어 붙이는 쪽은 mock 공급사의 엔진이다.
 */
class SeedPricing(private val catalog: SeedCatalog) : BasePricing {
    private val seed: Long = catalog.config.seed

    /**
     * 그 날짜 1박의 기본가. 옵션의 기준값에 요일(금·토 +20%)과 날짜별 해시(±15%)를 곱한다.
     * 해시에 공급사가 들어가므로 같은 옵션도 공급사마다 값이 다르다. 없는 옵션이면 IllegalArgumentException.
     */
    override fun nightlyBase(supplierId: SupplierId, optionId: OptionId, date: LocalDate): Long {
        val option = requireNotNull(catalog.option(optionId)) { "없는 옵션: ${optionId.value}" }
        val weekday = if (date.dayOfWeek == DayOfWeek.FRIDAY || date.dayOfWeek == DayOfWeek.SATURDAY) 1.2 else 1.0
        val noise = 1.0 + (SeedHash.unit(seed, "nightly", SeedHash.fnv(supplierId.value), SeedHash.fnv(optionId.value), date.toEpochDay()) * 2 - 1) * 0.15
        return Math.round(option.referenceMinor * weekday * noise / 10.0) * 10L
    }

    /**
     * 총액 = 1박 값의 합 + 인원 추가 요금(성인 3번째부터 1인당, 아동 1인당. 각각 1박 기준값의 15%, 8%를 박수만큼).
     * 박수 규칙이 3박 이상 할인이면 여기까지의 합에서 10%를 뺀다. 요금 유형 B는 A의 총액에 옵션별 값을 곱한다.
     * [nightly]가 날짜별 1박 값을 준다(변경이 반영된 값을 쓰게 하려는 것이다).
     * 정원 초과, 최소 2박 규칙에 1박 조회, 모르는 옵션이나 요금 유형이면 null.
     */
    override fun stayTotal(
        supplierId: SupplierId,
        optionId: OptionId,
        rateType: RateType,
        stay: StayQuery,
        nightly: (LocalDate) -> Long,
    ): Long? {
        val option = catalog.option(optionId) ?: return null
        if (rateType != RATE_A && rateType != RATE_B) return null
        val occupancy = stay.occupancy
        if (occupancy.adults + occupancy.children > option.capacity) return null
        if (option.losRule == LosRule.MIN_2_NIGHTS && stay.nights < 2) return null

        val nightsSum = (0 until stay.nights).sumOf { nightly(stay.checkin.plusDays(it.toLong())) }
        val extraPerNight = option.referenceMinor * (maxOf(0, occupancy.adults - 2) * 0.15 + occupancy.children * 0.08)
        var total = nightsSum + extraPerNight * stay.nights
        if (option.losRule == LosRule.DISCOUNT_FROM_3_NIGHTS && stay.nights >= 3) total *= 0.9
        if (rateType == RATE_B) total *= option.rateBFactor
        return Math.round(total)
    }

    /** 처음 재고. 85%가 있음이다. 공급사마다, 객실과 날짜마다 독립이다. */
    fun initialStock(supplierId: SupplierId, roomTypeId: RoomTypeId, date: LocalDate): Boolean =
        SeedHash.unit(seed, "stock", SeedHash.fnv(supplierId.value), SeedHash.fnv(roomTypeId.value), date.toEpochDay()) < INITIAL_STOCK_RATIO

    /** 1박 값 단위의 식별 번호. 변경 이력을 뽑을 때 쓴다. */
    fun priceUnitKey(supplierId: SupplierId, optionId: OptionId, date: LocalDate): Long =
        SeedHash.hash(seed, "priceUnit", SeedHash.fnv(supplierId.value), SeedHash.fnv(optionId.value), date.toEpochDay())

    /** 재고 단위의 식별 번호. */
    fun stockUnitKey(supplierId: SupplierId, roomTypeId: RoomTypeId, date: LocalDate): Long =
        SeedHash.hash(seed, "stockUnit", SeedHash.fnv(supplierId.value), SeedHash.fnv(roomTypeId.value), date.toEpochDay())

    /** 단위의 k번째(0부터) 변경이 앞 변경에서 얼마 뒤인지. 단위 변경률 1의 지수 분포를 따른다. 변경률로 나누어 시간으로 바꾼다. */
    fun changeGap(unitKey: Long, k: Long): Double = -ln(1.0 - SeedHash.unit(seed, "gap", unitKey, k))

    /** 단위의 k번째 가격 변경이 직전 값에 곱하는 값. 0.85 ~ 1.15 */
    fun priceFactor(unitKey: Long, k: Long): Double = 0.85 + SeedHash.unit(seed, "factor", unitKey, k) * 0.30

    companion object {
        const val INITIAL_STOCK_RATIO = 0.85
        private val RATE_A = RateType("A")
        private val RATE_B = RateType("B")

        /** 인기 가중치. 추천 순위가 앞일수록 크다. 0위가 1.0이고 (0, 1]에 있다. */
        fun popularityWeight(rank: Int): Double = 1.0 / (1.0 + rank / 10.0)

        /** 단위당 시간당 변경률 = 기본 변경률 × 인기 가중치^skew. skew가 0이면 모두 같다. */
        fun changeRatePerHour(baseRatePerHour: Double, rank: Int, skew: Double): Double =
            baseRatePerHour * popularityWeight(rank).pow(skew)
    }
}
