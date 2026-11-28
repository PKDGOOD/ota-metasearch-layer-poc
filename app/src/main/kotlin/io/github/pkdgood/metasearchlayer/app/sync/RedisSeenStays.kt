package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

/** 한 번이라도 조회된 (지역, 조합)을 Redis `seen:stays`에 기록한다(07 문서 1절). */
@Component
class RedisSeenStays(
    private val redis: StringRedisTemplate,
    private val clock: Clock,
    private val pruneThreshold: Int = PRUNE_THRESHOLD,
) : SeenStays {
    private val log = LoggerFactory.getLogger(RedisSeenStays::class.java)
    private val lastWritten = ConcurrentHashMap<String, Long>()

    override fun touch(regionId: RegionId, stay: StayQuery) {
        try {
            val member = member(regionId, stay)
            val now = clock.millis()
            if (lastWritten.size > pruneThreshold) {
                // 1초가 지난 항목은 있어도 없어도 같으므로 지운다. 안 지우면 조합이 바뀔 때마다 쌓인다.
                lastWritten.values.removeIf { now - it >= WRITE_INTERVAL_MS }
            }
            var write = false
            lastWritten.compute(member) { _, last ->
                if (last != null && now - last < WRITE_INTERVAL_MS) {
                    last
                } else {
                    write = true
                    now
                }
            }
            if (write) {
                try {
                    redis.opsForZSet().add(KEY, member, now.toDouble())
                } catch (e: Exception) {
                    // 쓰지 못했으면 다음 touch가 다시 시도하도록 기록을 되돌린다.
                    lastWritten.remove(member, now)
                    throw e
                }
            }
        } catch (e: Exception) {
            log.warn("[sync] 조회된 조합 기록 실패: region={} stay={} error={}", regionId.value, stay.key, e.toString())
        }
    }

    internal fun trackedSize(): Int = lastWritten.size

    override fun all(): List<Pair<RegionId, StayQuery>> =
        redis.opsForZSet().range(KEY, 0, -1).orEmpty().mapNotNull { parse(it) }

    private fun parse(member: String): Pair<RegionId, StayQuery>? {
        val bar = member.indexOf('|')
        if (bar <= 0) return null
        return try {
            RegionId(member.substring(0, bar)) to StayQuery.parse(member.substring(bar + 1))
        } catch (e: IllegalArgumentException) {
            log.warn("[sync] 읽지 못한 조회 기록: member={}", member)
            null
        }
    }

    companion object {
        const val KEY = "seen:stays"
        const val WRITE_INTERVAL_MS = 1000L
        const val PRUNE_THRESHOLD = 10_000

        fun member(regionId: RegionId, stay: StayQuery) = "${regionId.value}|${stay.key}"
    }
}
