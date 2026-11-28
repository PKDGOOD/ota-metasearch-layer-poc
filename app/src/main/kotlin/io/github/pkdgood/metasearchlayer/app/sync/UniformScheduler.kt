package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.max

/**
 * `uniform` 정책의 일정 계산(07 문서 3절). 공급사마다 `scorer:{sid}`를 잡은 인스턴스 하나만 계산한다.
 * 모든 대상의 갱신 주기를 `N ÷ R`로 같게 두고, 대상마다 다음 마감을 `items`에 넣는다.
 */
class UniformScheduler(
    private val redis: StringRedisTemplate,
    private val queue: SyncQueue,
    private val seen: SeenStays,
    private val catalog: Catalog,
    private val store: PriceStore,
    private val gateway: SupplierGateway,
    private val props: SyncProperties,
    private val clock: Clock,
    private val instanceId: String = UUID.randomUUID().toString(),
    private val scorerTtl: Duration = SCORER_TTL,
) {
    private val log = LoggerFactory.getLogger(UniformScheduler::class.java)
    private val renewScript = DefaultRedisScript<Long>().apply {
        setLocation(ClassPathResource("lua/sync_renew.lua"))
        resultType = Long::class.java
    }

    /** 담당이면 일정을 한 번 계산하고 true. 다른 인스턴스가 담당이면 아무것도 하지 않고 false. */
    fun runOnce(sid: SupplierId): Boolean {
        if (!holdsScorer(sid)) return false
        schedule(sid)
        return true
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

    private fun schedule(sid: SupplierId) {
        val today = LocalDate.now(clock.withZone(ZoneOffset.UTC))
        val (live, expired) = seen.all().partition { (_, stay) -> !stay.checkin.isBefore(today) }
        removeSeen(expired)

        val targets = targetsOf(sid, live)
        val stale = queue.scheduledStays(sid) - targets.keys
        stale.forEach { queue.drop(sid, it) }

        val count = targets.values.sumOf { it.second.size }
        if (count == 0) return
        val rate = observationsPerSec(sid)
        if (rate <= 0.0) {
            log.warn("[sync] 초당 관측 수를 구하지 못해 일정을 건너뜀: sid={}", sid.value)
            return
        }
        val periodMs = max(props.minPeriodMs, (count / rate * 1000).toLong())

        val now = clock.millis()
        targets.forEach { (stayKey, target) ->
            val (stay, propertyIds) = target
            val confirmed = store.getMany(propertyIds.toList(), stay) { listOf(sid) }
            val deadlines = propertyIds.associateWith { id ->
                val confirmedAt = confirmed[id]?.get(sid)?.confirmedAt
                if (confirmedAt == null) now else confirmedAt.toEpochMilli() + periodMs
            }
            queue.schedule(sid, stayKey, deadlines)
        }
    }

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

    /** R = ratePerSec(04 문서 1절) × 실효 묶음 크기 ÷ 요금 유형 수 × budget-share. 묶음 채우기를 끄면 실효 묶음 크기는 1 */
    private fun observationsPerSec(sid: SupplierId): Double {
        val caps = gateway.capabilities(sid)
        val limit = caps.limit as? LimitSpec.Rate ?: return 0.0
        val perSec = limit.per.toMillis() / 1000.0
        val burst = max(1.0, limit.permits / perSec)
        val ratePerSec = if (limit.windowAligned) (limit.permits - burst) / perSec else limit.permits / perSec
        val effectiveBatch = if (props.packing) caps.batchSize else 1
        return ratePerSec * effectiveBatch / caps.rateTypes.size * props.budgetShare
    }

    private fun removeSeen(expired: List<Pair<RegionId, StayQuery>>) {
        if (expired.isEmpty()) return
        val members = expired.map { (region, stay) -> RedisSeenStays.member(region, stay) }
        redis.opsForZSet().remove(RedisSeenStays.KEY, *members.toTypedArray())
    }

    companion object {
        val SCORER_TTL: Duration = Duration.ofSeconds(10)
    }
}
