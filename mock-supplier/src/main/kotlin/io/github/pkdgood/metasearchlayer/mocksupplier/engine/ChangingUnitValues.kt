package io.github.pkdgood.metasearchlayer.mocksupplier.engine

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedPricing
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/** 이력의 한 항목. 이 시각부터 이 값이다. 재고는 있음이 1, 없음이 0이다. */
data class HistoryEntry(val atMs: Long, val value: Long)

/**
 * 가격·재고가 포아송 과정으로 변하는 단위 값. 이것이 정답이다.
 *
 * 변경을 미리 다 만들지 않는다. 단위마다 "마지막으로 계산한 변경"까지만 들고 있다가, 조회되거나 정답을 물을 때
 * 그 시각까지 시드에서 뽑아 이어 붙인다. k번째 변경의 간격과 배율은 (단위, k)의 해시에서 나오므로
 * 어떤 순서로 조회해도 같은 이력이 된다. 이력은 [reset]까지 메모리에 둔다.
 *
 * 처음 값의 버전은 시작 시각이고, 변경의 버전은 변경 시각(epoch 밀리초)이다.
 */
class ChangingUnitValues(
    private val catalog: SeedCatalog,
    private val pricing: SeedPricing,
    private val baseRatesPerHour: Map<SupplierId, Double>,
    private val skew: Double,
    startMs: Long,
) : UnitValues {
    private class UnitState(
        val supplierId: SupplierId,
        val key: Long,
        val ratePerHour: Double,
        val isStock: Boolean,
        initial: Long,
        startMs: Long,
    ) {
        val history = ArrayList<HistoryEntry>().apply { add(HistoryEntry(startMs, initial)) }
        var nextIndex = 0L
        var gapSum = 0.0
    }

    private class State(startMs: Long, val schedules: ConcurrentHashMap<SupplierId, ChangeSchedule>) {
        val startMs: Long = startMs
        val units = ConcurrentHashMap<Long, UnitState>()
    }

    @Volatile
    private var state = State(startMs, ConcurrentHashMap())

    val startMs: Long get() = state.startMs

    /** 상태를 비우고 [startMs]부터 시드에서 다시 시작한다. */
    fun reset(startMs: Long) {
        state = State(startMs, ConcurrentHashMap())
    }

    /** [atMs]부터 공급사의 변경률 배율을 바꾼다. */
    fun setChangeRateMultiplier(supplierId: SupplierId, atMs: Long, multiplier: Double) {
        val s = state
        s.schedules.computeIfAbsent(supplierId) { ChangeSchedule(s.startMs) }.setMultiplier(atMs, multiplier)
    }

    override fun nightly(supplierId: SupplierId, optionId: OptionId, date: LocalDate, atMs: Long): Versioned<Long> {
        val s = state
        val key = pricing.priceUnitKey(supplierId, optionId, date)
        val unit = s.units.computeIfAbsent(key) {
            UnitState(supplierId, key, rateOf(supplierId, propertyOf(optionId.value)), false, pricing.nightlyBase(supplierId, optionId, date), s.startMs)
        }
        return valueAt(s, unit, atMs).let { Versioned(it.value, it.atMs) }
    }

    override fun stock(supplierId: SupplierId, roomTypeId: RoomTypeId, date: LocalDate, atMs: Long): Versioned<Boolean> {
        val s = state
        val key = pricing.stockUnitKey(supplierId, roomTypeId, date)
        val unit = s.units.computeIfAbsent(key) {
            val initial = if (pricing.initialStock(supplierId, roomTypeId, date)) 1L else 0L
            UnitState(supplierId, key, rateOf(supplierId, propertyOf(roomTypeId.value)), true, initial, s.startMs)
        }
        return valueAt(s, unit, atMs).let { Versioned(it.value == 1L, it.atMs) }
    }

    /** 1박 값의 [untilMs]까지의 이력. 시험과 정답 확인용이다. */
    fun priceHistory(supplierId: SupplierId, optionId: OptionId, date: LocalDate, untilMs: Long): List<HistoryEntry> {
        nightly(supplierId, optionId, date, untilMs)
        val unit = state.units.getValue(pricing.priceUnitKey(supplierId, optionId, date))
        return synchronized(unit) { unit.history.toList() }
    }

    fun stockHistory(supplierId: SupplierId, roomTypeId: RoomTypeId, date: LocalDate, untilMs: Long): List<HistoryEntry> {
        stock(supplierId, roomTypeId, date, untilMs)
        val unit = state.units.getValue(pricing.stockUnitKey(supplierId, roomTypeId, date))
        return synchronized(unit) { unit.history.toList() }
    }

    /**
     * 공급사의 지금까지 만든 단위 수와, `(fromMs, toMs]`에 그 단위들에서 일어난 변경 수.
     * 한 번도 조회되지 않은 단위는 이력을 만들지 않았으므로 세지 않는다.
     */
    fun countChanges(supplierId: SupplierId, fromMs: Long, toMs: Long): Pair<Int, Int> {
        val s = state
        var units = 0
        var changes = 0
        for (unit in s.units.values) {
            if (unit.supplierId != supplierId) continue
            units++
            extend(s, unit, toMs)
            changes += synchronized(unit) { unit.history.drop(1).count { it.atMs > fromMs && it.atMs <= toMs } }
        }
        return units to changes
    }

    private fun propertyOf(serviceId: String) = PropertyId(serviceId.substring(0, 7))

    private fun rateOf(supplierId: SupplierId, propertyId: PropertyId): Double {
        val base = baseRatesPerHour[supplierId] ?: 0.0
        val rank = catalog.property(propertyId)?.rank ?: 0
        return SeedPricing.changeRatePerHour(base, rank, skew)
    }

    private fun valueAt(s: State, unit: UnitState, atMs: Long): HistoryEntry {
        extend(s, unit, atMs)
        synchronized(unit) {
            val h = unit.history
            var lo = 0
            var hi = h.lastIndex
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (h[mid].atMs <= atMs) lo = mid else hi = mid - 1
            }
            return h[lo]
        }
    }

    /** [untilMs]까지의 변경을 이력 끝에 이어 붙인다. */
    private fun extend(s: State, unit: UnitState, untilMs: Long) {
        if (unit.ratePerHour <= 0.0) return
        val schedule = s.schedules.computeIfAbsent(unit.supplierId) { ChangeSchedule(s.startMs) }
        synchronized(unit) {
            val reach = schedule.hoursUntil(untilMs)
            while (true) {
                val nextGapSum = unit.gapSum + pricing.changeGap(unit.key, unit.nextIndex)
                val targetHours = nextGapSum / unit.ratePerHour
                if (targetHours > reach) return
                val last = unit.history.last()
                val at = maxOf(schedule.timeAt(targetHours), last.atMs)
                val value = if (unit.isStock) {
                    1L - last.value
                } else {
                    maxOf(10L, (last.value * pricing.priceFactor(unit.key, unit.nextIndex) / 10.0).roundToLong() * 10L)
                }
                unit.history.add(HistoryEntry(at, value))
                unit.gapSum = nextGapSum
                unit.nextIndex++
            }
        }
    }
}
