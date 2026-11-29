package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.app.catalog.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.catalog.ListFixture
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

/**
 * 진짜 [RedisListWait]와 Redis에, 가짜 게이트웨이와 반영기 흉내 저장소를 붙인 리스트 API.
 * 테스트마다 지역 이름이 달라 `listwait:` 키가 겹치지 않는다.
 */
class ListWaitHarness(
    val redis: StringRedisTemplate,
    val properties: List<PropertyInfo>,
    capabilities: Map<SupplierId, Capabilities>,
    val props: ListWaitProperties = ListWaitProperties(reflectPollMs = 10),
    queueCapacity: Int = RedisListWait.QUEUE_CAPACITY,
    private val publishTimeoutMs: Long = RedisListWait.DEFAULT_PUBLISH_TIMEOUT_MS,
) : AutoCloseable {
    private val opened = mutableListOf<RedisListWait>()
    val store = ProjectingStore()
    val gateway = FakeGateway(capabilities)
    val meters = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
    val impl = newInstance(queueCapacity)
    val listWait = RecordingListWait(impl)
    val fixture = ListFixture(properties, priceStore = store, listWait = listWait, waitCapMs = props.waitCapMs)
    /** 같은 Redis를 쓰는 다른 인스턴스. 인스턴스 ID가 다르다. */
    fun newInstance(queueCapacity: Int = RedisListWait.QUEUE_CAPACITY): RedisListWait =
        RedisListWait(props, redis, FakeCatalog(properties), gateway, store, store, Clock.systemUTC(), meters, queueCapacity, publishTimeoutMs)
            .also { opened += it }

    fun query(region: RegionId, extra: String = "") = "region=${region.value}&checkin=$CHECKIN&nights=2&adults=2$extra"

    fun key(region: RegionId) = "listwait:${region.value}:${STAY.key}"

    override fun close() = opened.forEach { it.close() }

    companion object {
        const val CHECKIN = "2026-12-10"
        val STAY = StayQuery(LocalDate.parse(CHECKIN), 2, Occupancy(2, 0))
        val ONE_SECOND: Duration = Duration.ofSeconds(1)
    }
}
