package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.core.model.Observation
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset

/** `store_put.lua`를 부른다(05 문서 5절). 이 클래스를 참조할 수 있는 것은 app.projector뿐이다(구조 규칙 R4). */
@Component
class RedisPriceStoreWriter(
    private val redis: StringRedisTemplate,
    private val clock: Clock,
    private val properties: StoreProperties = StoreProperties(),
) : PriceStoreWriter {
    private val script = DefaultRedisScript<Long>().apply {
        setLocation(ClassPathResource("lua/store_put.lua"))
        resultType = Long::class.java
    }

    override fun put(observation: Observation): Boolean {
        val args = buildList {
            add(observation.rateType.value)
            add(observation.state.name)
            add(observation.version.toString())
            add(observation.requestedAt.toEpochMilli().toString())
            add(ttlSeconds(observation).toString())
            observation.options.forEach {
                add(it.optionId.value)
                add(it.roomTypeId.value)
                add(it.totalMinor.toString())
                add(it.currency)
            }
        }
        return redis.execute(script, listOf(PriceKeys.of(observation)), *args.toTypedArray()) == 1L
    }

    /**
     * 체크인 날짜 다음 날 0시(UTC)와 지금 + idle-ttl 중 이른 쪽까지(05 문서 4절). 이미 지났어도 1초는 둔다.
     */
    private fun ttlSeconds(observation: Observation): Long {
        val now = clock.instant()
        val checkinPassedAt = observation.stay.checkin.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val expiresAt = minOf(checkinPassedAt, now.plusMillis(properties.idleTtlMs))
        return maxOf(Duration.between(now, expiresAt).seconds, 1L)
    }
}
