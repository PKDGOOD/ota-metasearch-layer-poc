package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Duration

enum class FlightState { RUNNING, DONE, FAILED }

/** `flight:` 키의 값(09 문서 4절): `<state>|<token>|<startedAtMs>|<endedAtMs>|<reason>` */
data class FlightRecord(
    val state: FlightState,
    val token: String,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    /** FAILED일 때, 또는 RUNNING의 이른 결과(NO_BUDGET). NO_BUDGET, THROTTLED, FAILED */
    val reason: RefetchOutcome?,
) {
    fun encode(): String = "$state|$token|$startedAtMs|${endedAtMs ?: "-"}|${reason ?: "-"}"

    companion object {
        fun parse(value: String): FlightRecord? {
            val parts = value.split("|")
            if (parts.size != 5) return null
            val state = FlightState.entries.firstOrNull { it.name == parts[0] } ?: return null
            return FlightRecord(
                state, parts[1], parts[2].toLongOrNull() ?: return null, parts[3].toLongOrNull(),
                RefetchOutcome.entries.firstOrNull { it.name == parts[4] },
            )
        }
    }
}

fun flightKey(propertyId: PropertyId, supplierId: SupplierId, stay: StayQuery) =
    "flight:{${propertyId.value}}:${supplierId.value}:${stay.key}"

/** 재조회 합치기의 `flight:` 키(09 문서 4절). Redis에 닿지 않으면 예외를 던진다. */
interface FlightStore {
    fun read(key: String): FlightRecord?

    /** `SET NX`. 잡으면 true */
    fun tryStart(key: String, record: FlightRecord): Boolean

    /**
     * 소유자의 RUNNING 키를 연장한다. 잃었으면 false.
     * [earlyReason]이 있으면 RUNNING인 채로 reason만 그것으로 바꾼다(이른 결과, 09 문서 4절). 없으면 reason은 그대로다.
     */
    fun renew(key: String, token: String, earlyReason: RefetchOutcome? = null): Boolean

    /** 소유자일 때만 바꾼다. 남이 다시 잡았거나 사라졌으면 false */
    fun finish(key: String, token: String, record: FlightRecord, ttlMs: Long): Boolean
}

class RedisFlightStore(
    private val redis: StringRedisTemplate,
    private val props: DetailProperties,
) : FlightStore {
    private val renewScript = script("lua/detail_flight_renew.lua")
    private val finishScript = script("lua/detail_flight_finish.lua")

    override fun read(key: String): FlightRecord? = redis.opsForValue().get(key)?.let(FlightRecord::parse)

    override fun tryStart(key: String, record: FlightRecord): Boolean =
        redis.opsForValue().setIfAbsent(key, record.encode(), Duration.ofMillis(props.flightLeaseMs)) == true

    override fun renew(key: String, token: String, earlyReason: RefetchOutcome?): Boolean =
        redis.execute(renewScript, listOf(key), token, props.flightLeaseMs.toString(), earlyReason?.name ?: "-") == 1L

    override fun finish(key: String, token: String, record: FlightRecord, ttlMs: Long): Boolean =
        redis.execute(finishScript, listOf(key), token, record.encode(), ttlMs.toString()) == 1L

    private companion object {
        fun script(path: String) = DefaultRedisScript<Long>().apply {
            setLocation(ClassPathResource(path))
            resultType = Long::class.java
        }
    }
}
