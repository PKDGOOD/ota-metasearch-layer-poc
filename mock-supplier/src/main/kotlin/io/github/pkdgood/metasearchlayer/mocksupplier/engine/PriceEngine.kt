package io.github.pkdgood.metasearchlayer.mocksupplier.engine

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.OptionSeed
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedPricing
import java.time.LocalDate

/** 값과, 그 값이 마지막으로 바뀐 시각(epoch 밀리초). */
data class Versioned<T>(val value: T, val version: Long)

/** 단위(옵션·날짜의 1박 값, 객실·날짜의 재고)의 어느 시각의 값. 엔진이 방언과 변경 방식에 기대지 않게 하는 경계다. */
interface UnitValues {
    fun nightly(supplierId: SupplierId, optionId: OptionId, date: LocalDate, atMs: Long): Versioned<Long>

    fun stock(supplierId: SupplierId, roomTypeId: RoomTypeId, date: LocalDate, atMs: Long): Versioned<Boolean>
}

/** 옵션 하나의 어느 시각의 가격과 재고. [available]이 false면 [total]은 null이다. */
data class OptionQuote(val option: OptionSeed, val available: Boolean, val total: Long?, val version: Long)

/** 숙소 하나의 어느 시각의 답. [sellable]은 팔 수 있는 옵션만. [version]은 숙소의 모든 옵션 가운데 가장 늦은 변경 시각이다. */
data class PropertyQuote(val propertyId: PropertyId, val sellable: List<OptionQuote>, val version: Long)

/**
 * 가격·재고 엔진. 방언과 HTTP를 모른다. 단위의 값은 [UnitValues]에서 읽고, 그 값으로 조합의 총액과 재고를 계산한다.
 * 조합의 버전은 그 조합에 관여한 단위들의 가장 늦은 변경 시각이다.
 */
class PriceEngine(
    private val catalog: SeedCatalog,
    private val pricing: SeedPricing,
    private val units: UnitValues,
) {
    fun optionQuote(supplierId: SupplierId, option: OptionSeed, rateType: RateType, stay: StayQuery, atMs: Long): OptionQuote {
        val dates = (0 until stay.nights).map { stay.checkin.plusDays(it.toLong()) }
        var version = Long.MIN_VALUE
        val nightly = HashMap<LocalDate, Long>(dates.size * 2)
        var inStock = true
        for (date in dates) {
            val price = units.nightly(supplierId, option.optionId, date, atMs)
            val stock = units.stock(supplierId, option.roomTypeId, date, atMs)
            nightly[date] = price.value
            inStock = inStock && stock.value
            version = maxOf(version, price.version, stock.version)
        }
        val total = if (inStock) pricing.stayTotal(supplierId, option.optionId, rateType, stay) { nightly.getValue(it) } else null
        return OptionQuote(option, total != null, total, version)
    }

    fun propertyQuote(supplierId: SupplierId, propertyId: PropertyId, rateType: RateType, stay: StayQuery, atMs: Long): PropertyQuote {
        val quotes = catalog.rooms(propertyId).flatMap { room -> room.options.map { optionQuote(supplierId, it, rateType, stay, atMs) } }
        return PropertyQuote(propertyId, quotes.filter { it.available }, quotes.maxOf { it.version })
    }
}

/** 변경이 없는 단위 값: 처음 값 그대로이고 버전은 시작 시각이다. */
class InitialUnitValues(private val pricing: SeedPricing, private val startMs: Long) : UnitValues {
    override fun nightly(supplierId: SupplierId, optionId: OptionId, date: LocalDate, atMs: Long) =
        Versioned(pricing.nightlyBase(supplierId, optionId, date), startMs)

    override fun stock(supplierId: SupplierId, roomTypeId: RoomTypeId, date: LocalDate, atMs: Long) =
        Versioned(pricing.initialStock(supplierId, roomTypeId, date), startMs)
}
