package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.budget.BudgetReader
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.sync.demand.demandOf
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.policy.PolicyTarget
import io.github.pkdgood.metasearchlayer.core.policy.SyncPolicies
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 일정 계산(07 문서 3절, 9절, 10절). 공급사마다 `scorer:{sid}`를 잡은 인스턴스 하나만 계산한다.
 * 대상마다 수요 μ와 변경 빈도 Δ를 읽어 설정한 정책에 넘기고, 받은 갱신 빈도 ρ로 다음 마감을 정해 `items`에 넣는다.
 * 클래스 이름은 1단계의 `uniform` 정책에서 왔고, 지금은 정책 다섯을 모두 이 클래스가 계산한다.
 */
class UniformScheduler(
    private val redis: StringRedisTemplate,
    private val queue: SyncQueue,
    private val seen: SeenStays,
    private val catalog: Catalog,
    private val store: PriceStore,
    private val gateway: SupplierGateway,
    private val budget: BudgetReader,
    private val demand: DemandSignals,
    private val changeRates: ChangeRates,
    private val props: SyncProperties,
    private val clock: Clock,
    private val instanceId: String = UUID.randomUUID().toString(),
    private val scorerTtl: Duration = SCORER_TTL,
    private val meters: MeterRegistry = SimpleMeterRegistry(),
) {
    private val log = LoggerFactory.getLogger(UniformScheduler::class.java)
    private val policy = SyncPolicies.byName(props.policy)
    private val renewScript = DefaultRedisScript<Long>().apply {
        setLocation(ClassPathResource("lua/sync_renew.lua"))
        resultType = Long::class.java
    }
    private val targetGauges = ConcurrentHashMap<String, AtomicReference<Double>>()
    private val skipping = ConcurrentHashMap.newKeySet<String>()
    private val rateGauges = ConcurrentHashMap<String, AtomicReference<Double>>()
    private val heldGauges = ConcurrentHashMap<String, AtomicReference<Double>>()
    private val holding = ConcurrentHashMap.newKeySet<String>()

    /** 계산 중 임대 연장을 맡는 스레드(07 문서 3절). 계산하는 스레드가 오래 걸려도 연장은 제때 한다. */
    private val renewer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "sync-scorer-renew").apply { isDaemon = true }
    }

    /**
     * 담당이면 일정을 한 번 계산하고 true. 다른 인스턴스가 담당이면 아무것도 하지 않고 false.
     * 담당 여부를 `scorer_held`에 쓴다. 담당을 놓치면 이 인스턴스의 일정 게이지를 지워 낡은 값이 남지 않게 한다(07 문서 3절).
     * 계산하는 동안 임대를 늘리고, 늘리지 못하면 남은 조합을 쓰지 않고 멈춘 뒤 담당 놓침으로 처리한다.
     */
    fun runOnce(sid: SupplierId): Boolean {
        val held = holdsScorer(sid)
        gauge(heldGauges, SCORER_HELD, sid).set(if (held) 1.0 else 0.0)
        if (!held) {
            release(sid)
            return false
        }
        holding.add(sid.value)
        val lost = AtomicBoolean(false)
        val periodMs = (scorerTtl.toMillis() / 3).coerceAtLeast(1)
        val renewal = renewer.scheduleAtFixedRate({ if (!renew(sid)) lost.set(true) }, periodMs, periodMs, TimeUnit.MILLISECONDS)
        val startedAt = System.nanoTime()
        try {
            schedule(sid, lost)
        } finally {
            renewal.cancel(false)
        }
        val elapsedMs = Duration.ofNanos(System.nanoTime() - startedAt).toMillis()
        if (elapsedMs > scorerTtl.toMillis() / 2) log.warn("[sync] 일정 계산이 김: sid={} ms={}", sid.value, elapsedMs)
        if (lost.get()) {
            gauge(heldGauges, SCORER_HELD, sid).set(0.0)
            release(sid)
            return false
        }
        return true
    }

    private fun release(sid: SupplierId) {
        if (!holding.remove(sid.value)) return
        log.info("[sync] 일정 계산 담당 놓침: sid={} instance={}", sid.value, instanceId)
        dropScheduleGauges(sid)
    }

    /** 내 임대면 늘리고 true. 키가 없거나 남의 것이거나 Redis 오류면 false */
    private fun renew(sid: SupplierId): Boolean = try {
        redis.execute(renewScript, listOf(SyncKeys.scorer(sid)), instanceId, scorerTtl.toMillis().toString()) == 1L
    } catch (e: Exception) {
        log.warn("[sync] 담당 임대 연장 실패: sid={} error={}", sid.value, e.toString())
        false
    }

    private fun dropScheduleGauges(sid: SupplierId) {
        listOf(targetGauges to TARGETS, rateGauges to OBSERVATION_RATE).forEach { (holders, name) ->
            holders.remove(sid.value)
            meters.find(name).tag("sid", sid.value).meter()?.let(meters::remove)
        }
    }

    private fun holdsScorer(sid: SupplierId): Boolean {
        val key = SyncKeys.scorer(sid)
        val values = redis.opsForValue()
        if (values.setIfAbsent(key, instanceId, scorerTtl) == true) {
            log.info("[sync] 일정 계산 담당: sid={} instance={}", sid.value, instanceId)
            return true
        }
        return redis.execute(renewScript, listOf(key), instanceId, scorerTtl.toMillis().toString()) == 1L
    }

    /** [lost]가 서면 다음 조합을 쓰기 전에 멈춘다 */
    private fun schedule(sid: SupplierId, lost: AtomicBoolean) {
        val now = clock.millis()
        val today = LocalDate.now(clock.withZone(ZoneOffset.UTC))
        removeUnseen(now)
        val (live, expired) = seen.all().partition { (_, stay) -> !stay.checkin.isBefore(today) }
        removeSeen(expired)

        val targets = targetsOf(sid, live)
        val stale = queue.scheduledStays(sid) - targets.keys
        stale.forEach { queue.drop(sid, it) }

        val count = targets.values.sumOf { it.second.size }
        gauge(targetGauges, TARGETS, sid).set(count.toDouble())
        if (count == 0) return
        val rate = observationsPerSec(sid)
        gauge(rateGauges, OBSERVATION_RATE, sid).set(rate)
        if (rate <= 0.0) {
            if (skipping.add(sid.value)) log.warn("[sync] 초당 관측 수를 구하지 못해 일정을 건너뜀: sid={}", sid.value)
            return
        }
        if (skipping.remove(sid.value)) log.info("[sync] 일정 계산 다시 시작: sid={}", sid.value)

        val entries = targets.entries.toList()
        val policyTargets = entries.map { (_, target) -> policyTargetsOf(sid, target.first, target.second) }
        val rhos = policy.rates(policyTargets.flatten(), rate, props.maxRatePerSec)

        var offset = 0
        for ((k, entry) in entries.withIndex()) {
            if (lost.get()) return
            val (stayKey, target) = entry
            val (stay, propertyIds) = target
            val ids = propertyIds.toList()
            val confirmed = store.getMany(ids, stay) { listOf(sid) }
            val deadlines = ids.withIndex().associate { (i, id) ->
                id to deadlineMs(confirmed[id]?.get(sid)?.confirmedAt, rhos[offset + i], now)
            }
            offset += policyTargets[k].size
            queue.schedule(sid, stayKey, deadlines, protectUntilMs = now + props.retryDelayMs, allowLater = true)
        }
    }

    /** 조합 안의 대상마다 수요 μ와 변경 빈도 Δ. 숙소 순서는 [ids]와 같다. */
    private fun policyTargetsOf(sid: SupplierId, stay: StayQuery, ids: Set<PropertyId>): List<PolicyTarget> {
        val list = ids.toList()
        val stayDemand = demand.read(stay)
        val rates = changeRates.perSecMany(sid, stay, list)
        return list.map { PolicyTarget(stayDemand.demandOf(it, catalog), rates.getValue(it)) }
    }

    /** 값이 없으면 지금, ρ = 0이면 오지 않는 마감, 아니면 `confirmedAt + 1/ρ`(07 문서 10절). */
    private fun deadlineMs(confirmedAt: Instant?, rho: Double, now: Long): Long = deadlineOf(confirmedAt, rho, now)

    /** 조합 키별로 (조합, 이 공급사가 파는 숙소)를 모은다. 같은 조합이 여러 지역에서 조회됐으면 합친다. */
    private fun targetsOf(
        sid: SupplierId,
        seenStays: List<Pair<RegionId, StayQuery>>,
    ): Map<String, Pair<StayQuery, Set<PropertyId>>> {
        val result = LinkedHashMap<String, Pair<StayQuery, MutableSet<PropertyId>>>()
        for ((region, stay) in seenStays) {
            val ids = catalog.propertiesInRegion(region).filter { sid in it.suppliers }.map { it.id }
            if (ids.isEmpty()) continue
            result.getOrPut(stay.key) { stay to LinkedHashSet() }.second.addAll(ids)
        }
        return result
    }

    /** R = BACKGROUND 몫(초당, 04 문서 4절) × 실효 묶음 크기 ÷ 요금 유형 수. 묶음 채우기를 끄면 실효 묶음 크기는 1 */
    private fun observationsPerSec(sid: SupplierId): Double {
        val caps = gateway.capabilities(sid)
        val effectiveBatch = if (props.packing) caps.batchSize else 1
        return budget.backgroundRatePerSec(sid) * effectiveBatch / caps.rateTypes.size
    }

    private fun gauge(holders: ConcurrentHashMap<String, AtomicReference<Double>>, name: String, sid: SupplierId): AtomicReference<Double> =
        holders.computeIfAbsent(sid.value) {
            AtomicReference(0.0).also { holder ->
                Gauge.builder(name) { holder.get() }.tag("sid", sid.value).register(meters)
            }
        }

    private fun removeSeen(expired: List<Pair<RegionId, StayQuery>>) {
        if (expired.isEmpty()) return
        val members = expired.map { (region, stay) -> RedisSeenStays.member(region, stay) }
        redis.opsForZSet().remove(RedisSeenStays.KEY, *members.toTypedArray())
    }

    /** 마지막 조회가 `seen-ttl-ms`보다 오래된 조합을 지운다(07 문서 1절). 점수가 마지막으로 조회된 시각(ms)이다. */
    private fun removeUnseen(nowMs: Long) {
        redis.opsForZSet().removeRangeByScore(RedisSeenStays.KEY, Double.NEGATIVE_INFINITY, (nowMs - props.seenTtlMs).toDouble() - 1)
    }

    companion object {
        /** ρ가 NaN이거나 무한이거나 0 이하, 또는 1/ρ가 Long 범위를 넘거나 더하면 넘치면 오지 않는 마감이다. */
        internal fun deadlineOf(confirmedAt: Instant?, rho: Double, now: Long): Long {
            if (confirmedAt == null) return now
            if (!rho.isFinite() || rho <= 0.0) return SyncQueue.NEVER
            val periodMs = 1000.0 / rho
            val base = confirmedAt.toEpochMilli()
            if (!periodMs.isFinite() || periodMs >= (Long.MAX_VALUE - base).toDouble()) return SyncQueue.NEVER
            return base + Math.round(periodMs)
        }

        val SCORER_TTL: Duration = Duration.ofSeconds(10)

        private const val SCORER_HELD = "metasearchlayer_sync_scorer_held"
        private const val TARGETS = "metasearchlayer_sync_targets"
        private const val OBSERVATION_RATE = "metasearchlayer_sync_observation_rate"
    }
}
