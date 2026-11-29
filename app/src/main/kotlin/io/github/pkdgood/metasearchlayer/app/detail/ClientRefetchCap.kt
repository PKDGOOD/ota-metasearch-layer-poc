package io.github.pkdgood.metasearchlayer.app.detail

import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Duration

/** 클라이언트별 분당 새 재조회 수의 상한(09 문서 5절, EC-17) */
interface ClientRefetchCap {
    /** 새 재조회를 일으키는 요청 하나를 센다. 이 분의 상한 안이면 true. Redis에 닿지 않으면 예외를 던진다. */
    fun tryAcquire(clientId: String): Boolean
}

/**
 * `refetch-cap:<clientId>:<epochMinute>` 정수 키를 `INCR`한다. 예산이 아니므로 Redis 시각이 아니라 [clock]의 분을 쓴다.
 * clientId는 앞 64자만 쓴다.
 */
class RedisClientRefetchCap(
    private val redis: StringRedisTemplate,
    private val props: DetailProperties,
    private val clock: Clock,
) : ClientRefetchCap {
    override fun tryAcquire(clientId: String): Boolean {
        val key = "refetch-cap:${clientId.take(MAX_CLIENT_ID)}:${clock.millis() / MINUTE_MS}"
        val count = redis.opsForValue().increment(key) ?: error("INCR 결과가 없음: $key")
        if (count == 1L) redis.expire(key, TTL)
        return count <= props.clientRefetchPerMinute
    }

    private companion object {
        const val MAX_CLIENT_ID = 64
        const val MINUTE_MS = 60_000L
        val TTL: Duration = Duration.ofSeconds(120)
    }
}
