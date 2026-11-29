package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.core.event.PriceObservedEvent
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset

/** `rate_observe.lua`의 반환(07 문서 8절) */
sealed interface RateObservation {
    /** 중복이나 늦게 도착한 관측이라 세지 않았다. */
    data object Skipped : RateObservation

    /** 그 요금 유형의 첫 관측이라 간격이 없다. */
    data object First : RateObservation

    data class Interval(val changed: Boolean, val intervalMs: Long) : RateObservation
}

/** 통계를 쌓는 두 Lua 스크립트. 소비자가 둘을 차례로 부르고, 둘 사이에서 실패하면 그 간격은 공급사 통계에서 빠진다(07 문서 8절). */
interface RateStats {
    fun observe(event: PriceObservedEvent): RateObservation

    fun addToSupplierSum(supplierId: SupplierId, observation: RateObservation.Interval)
}

internal object RateKeys {
    fun target(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): String =
        target(supplierId.value, propertyId.value, stay.key)

    fun target(supplierId: String, propertyId: String, stayKey: String): String =
        "rate:{$propertyId}:$supplierId:$stayKey"

    fun supplierSum(supplierId: SupplierId): String = supplierSum(supplierId.value)

    fun supplierSum(supplierId: String): String = "rate-sum:{$supplierId}"
}

class RedisRateStats(
    private val redis: StringRedisTemplate,
    private val clock: Clock,
    private val maxIntervals: Int,
    private val seenTtl: Duration,
) : RateStats {
    private val observeScript = DefaultRedisScript<List<*>>().apply {
        setLocation(ClassPathResource("lua/rate_observe.lua"))
        resultType = List::class.java
    }
    private val sumScript = DefaultRedisScript<Long>().apply {
        setLocation(ClassPathResource("lua/rate_sum_add.lua"))
        resultType = Long::class.java
    }

    /** 형식이 틀린 조합 키는 IllegalArgumentException. */
    override fun observe(event: PriceObservedEvent): RateObservation {
        val stay = StayQuery.parse(event.stayKey)
        val result = redis.execute(
            observeScript,
            listOf(RateKeys.target(event.supplierId, event.propertyId, event.stayKey)),
            event.rateType,
            Fingerprint.of(event),
            event.requestedAtMs.toString(),
            ttlSeconds(stay).toString(),
            maxIntervals.toString(),
        ) ?: error("rate_observe 결과가 없다")
        return when ((result[0] as Number).toInt()) {
            0 -> RateObservation.Skipped
            1 -> RateObservation.First
            else -> RateObservation.Interval((result[1] as Number).toInt() == 1, (result[2] as Number).toLong())
        }
    }

    override fun addToSupplierSum(supplierId: SupplierId, observation: RateObservation.Interval) {
        redis.execute(
            sumScript,
            listOf(RateKeys.supplierSum(supplierId)),
            if (observation.changed) "1" else "0",
            observation.intervalMs.toString(),
        )
    }

    /** `min(체크인 다음 날 0시(UTC)까지, seen-ttl-ms)`. 이미 지났어도 1초는 둔다(05 문서 4절). */
    private fun ttlSeconds(stay: StayQuery): Long {
        val expiresAt = stay.checkin.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val untilCheckin = Duration.between(clock.instant(), expiresAt).seconds
        return maxOf(minOf(untilCheckin, seenTtl.seconds), 1L)
    }
}
