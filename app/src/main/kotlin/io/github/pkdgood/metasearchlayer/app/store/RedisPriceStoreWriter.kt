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

    /** 체크아웃 날짜 다음 날 0시(UTC)까지. 이미 지났어도 1초는 둔다. */
    private fun ttlSeconds(observation: Observation): Long {
        val expiresAt = observation.stay.checkout.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        return maxOf(Duration.between(clock.instant(), expiresAt).seconds, 1L)
    }
}
