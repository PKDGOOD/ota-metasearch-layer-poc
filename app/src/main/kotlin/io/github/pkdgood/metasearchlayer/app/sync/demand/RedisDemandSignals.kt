package io.github.pkdgood.metasearchlayer.app.sync.demand

import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.app.sync.SeenStays
import io.github.pkdgood.metasearchlayer.app.sync.StayDemand
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/**
 * 서버 간 조회(PARTNER)는 `p:` 수요만 더하고 `touch`하지 않는다(07 문서 7절, Y16).
 * 수요 신호를 Redis `demand:{<stayKey>}`에 감쇠해 더한다(07 문서 7절).
 * `record`는 신호를 인스턴스 안의 실행기(스레드 하나, 큐 10,000)에 넘기고 곧바로 돌아온다. 큐가 차면 버린다.
 */
class RedisDemandSignals(
    private val props: DemandProperties,
    private val redis: StringRedisTemplate,
    private val clock: Clock,
    private val seen: SeenStays,
    private val catalog: Catalog,
    meters: MeterRegistry,
    private val seenTtlMs: Long,
    queueSize: Int = QUEUE_SIZE,
) : DemandSignals, AutoCloseable {
    private val log = LoggerFactory.getLogger(RedisDemandSignals::class.java)

    private val executor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(queueSize),
        { runnable -> Thread(runnable, "demand-signals").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )

    private val addScript = DefaultRedisScript<Long>().apply {
        setLocation(ClassPathResource("lua/demand_add.lua"))
        resultType = Long::class.java
    }

    private val dropped = DemandChannel.entries.associateWith {
        meters.counter("metasearchlayer_demand_signals_dropped_total", "channel", it.name)
    }

    override fun record(
        clientId: String,
        channel: DemandChannel,
        stay: StayQuery,
        regionId: RegionId?,
        propertyIds: List<PropertyId>,
    ) {
        try {
            executor.execute { process(clientId, channel, stay, regionId, propertyIds) }
        } catch (e: RejectedExecutionException) {
            // 큐가 찼다. 수요 신호는 유실돼도 다음 조회로 복구된다.
        }
    }

    private fun process(
        clientId: String,
        channel: DemandChannel,
        stay: StayQuery,
        regionId: RegionId?,
        propertyIds: List<PropertyId>,
    ) {
        try {
            val nowMs = clock.millis()
            if (!withinCap(clientId, nowMs)) {
                dropped.getValue(channel).increment()
                return
            }
            val weight = props.weight(channel)
            val fields = mutableListOf<String>()
            val regions = linkedSetOf<RegionId>()
            if (channel == DemandChannel.LIST && regionId != null) {
                fields += "r:${regionId.value}"
                regions += regionId
            }
            propertyIds.forEach { id ->
                val property = catalog.property(id) ?: return@forEach
                fields += "p:${id.value}"
                if (channel == DemandChannel.DETAIL) regions += property.regionId
            }
            if (fields.isNotEmpty()) {
                val args = buildList {
                    add(nowMs.toString())
                    add(props.halfLifeMs.toString())
                    add(ttlSeconds(stay, nowMs).toString())
                    fields.forEach {
                        add(it)
                        add(weight.toString())
                    }
                }
                redis.execute(addScript, listOf(key(stay)), *args.toTypedArray())
            }
            regions.forEach { seen.touch(it, stay) }
        } catch (e: Exception) {
            log.warn("[sync] 수요 신호 기록 실패: channel={} stay={} error={}", channel, stay.key, e.toString())
        }
    }

    private fun withinCap(clientId: String, nowMs: Long): Boolean {
        val capKey = "demand-cap:$clientId:${nowMs / 60_000}"
        val count = redis.opsForValue().increment(capKey) ?: return false
        if (count == 1L) redis.expire(capKey, Duration.ofSeconds(CAP_TTL_SECONDS))
        return count <= props.clientCapPerMinute
    }

    /** 저장소와 같은 규칙: min(체크인 다음 날 0시(UTC)까지, seen-ttl-ms). 이미 지났어도 1초는 둔다. */
    private fun ttlSeconds(stay: StayQuery, nowMs: Long): Long {
        val expiresAtMs = stay.checkin.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        val untilMs = minOf(expiresAtMs - nowMs, seenTtlMs)
        return maxOf(untilMs / 1000, 1L)
    }

    override fun read(stay: StayQuery): StayDemand {
        val nowMs = clock.millis()
        val byProperty = mutableMapOf<PropertyId, Double>()
        val byRegion = mutableMapOf<RegionId, Double>()
        redis.opsForHash<String, String>().entries(key(stay)).forEach { (field, raw) ->
            val decayed = decay(raw, nowMs) ?: return@forEach
            when {
                field.startsWith("p:") -> byProperty[PropertyId(field.substring(2))] = decayed
                field.startsWith("r:") -> byRegion[RegionId(field.substring(2))] = decayed
            }
        }
        return StayDemand(byProperty, byRegion)
    }

    private fun decay(raw: String, nowMs: Long): Double? {
        val bar = raw.indexOf('|')
        if (bar <= 0) return null
        val value = raw.substring(0, bar).toDoubleOrNull() ?: return null
        val at = raw.substring(bar + 1).toLongOrNull() ?: return null
        val elapsed = (nowMs - at).coerceAtLeast(0)
        return value * 2.0.pow(-elapsed.toDouble() / props.halfLifeMs)
    }

    /** 큐에 쌓인 신호를 모두 처리할 때까지 기다린다. 테스트용. */
    internal fun drain() {
        while (true) {
            try {
                executor.submit {}.get(10, TimeUnit.SECONDS)
                return
            } catch (e: RejectedExecutionException) {
                Thread.sleep(5)
            }
        }
    }

    override fun close() {
        executor.shutdownNow()
    }

    companion object {
        const val QUEUE_SIZE = 10_000
        const val CAP_TTL_SECONDS = 120L

        fun key(stay: StayQuery) = "demand:{${stay.key}}"
    }
}
