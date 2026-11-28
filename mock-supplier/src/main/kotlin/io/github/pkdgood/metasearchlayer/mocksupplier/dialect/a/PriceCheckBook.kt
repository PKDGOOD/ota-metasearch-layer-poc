package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** 내준 가격 확인 응답 하나. ID는 서비스 쪽이다. */
data class PriceCheckRecord(
    val atMs: Long,
    val propertyId: String,
    val optionId: String,
    val rateType: String,
    val stayKey: String,
    val available: Boolean,
    val total: Long?,
    val version: Long,
    val validUntil: Long,
)

/**
 * 공급사 하나의 가격 확인 장부. 응답은 `validUntil`까지 고정되어, 그 안에 같은 대상을 다시 확인하면
 * 그사이 변경이 있었어도 같은 값을 준다. 내준 응답은 전부 기록한다(사후 대조가 읽는다).
 */
class PriceCheckBook {
    private data class Pin(val record: PriceCheckRecord)

    private val pins = ConcurrentHashMap<String, Pin>()
    private val issued = AtomicInteger()
    private val log = ConcurrentLinkedQueue<PriceCheckRecord>()

    /**
     * [key]의 고정이 [nowMs]에 유효하면 그 응답을(시각만 [nowMs]로 바꿔), 아니면 [create]가 만든 응답을 고정해서
     * 돌려주고 기록한다. 같은 키의 동시 요청이 서로 다른 응답을 만들지 않게 키 단위로 원자적이다.
     */
    fun pinOrIssue(key: String, nowMs: Long, create: () -> PriceCheckRecord): PriceCheckRecord {
        var result: PriceCheckRecord? = null
        pins.compute(key) { _, existing ->
            if (existing != null && nowMs < existing.record.validUntil) {
                result = existing.record.copy(atMs = nowMs)
                existing
            } else {
                result = create()
                Pin(result!!)
            }
        }
        val record = result!!
        log.add(record)
        if (issued.incrementAndGet() % SWEEP_EVERY == 0) pins.values.removeIf { it.record.validUntil <= nowMs }
        return record
    }

    /** 구간 `[fromMs, toMs]`에 내준 응답. */
    fun between(fromMs: Long, toMs: Long): List<PriceCheckRecord> = log.filter { it.atMs in fromMs..toMs }

    fun reset() {
        pins.clear()
        log.clear()
    }

    private companion object {
        const val SWEEP_EVERY = 1000
    }
}
