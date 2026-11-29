package io.github.pkdgood.metasearchlayer.app.partner

import io.github.pkdgood.metasearchlayer.app.catalog.FakeCatalog
import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.app.sync.StayDemand
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** 저장소 읽기를 가로채 지연, 실패, 호출 시점의 탐색 표시를 기록하는 가짜. */
class PartnerStoreProbe(private val delegate: PriceStore) : PriceStore {
    @Volatile var delayMs: Long = 0
    @Volatile var failure: RuntimeException? = null
    val markersAtRead = CopyOnWriteArrayList<String?>()
    val readSizes = CopyOnWriteArrayList<Int>()

    override fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>) =
        delegate.get(propertyId, stay, suppliers)

    override fun getMany(
        propertyIds: List<PropertyId>,
        stay: StayQuery,
        suppliersOf: (PropertyId) -> List<SupplierId>,
    ): Map<PropertyId, Map<SupplierId, SupplierStay>> {
        markersAtRead += BrowseMarker.current()
        readSizes += propertyIds.size
        if (delayMs > 0) Thread.sleep(delayMs)
        failure?.let { throw it }
        return delegate.getMany(propertyIds, stay, suppliersOf)
    }
}

class RecordingDemandSignals : DemandSignals {
    data class Call(
        val clientId: String,
        val channel: DemandChannel,
        val stay: StayQuery,
        val regionId: RegionId?,
        val propertyIds: List<PropertyId>,
    )

    val calls = CopyOnWriteArrayList<Call>()

    override fun record(clientId: String, channel: DemandChannel, stay: StayQuery, regionId: RegionId?, propertyIds: List<PropertyId>) {
        calls += Call(clientId, channel, stay, regionId, propertyIds)
    }

    override fun read(stay: StayQuery) = StayDemand(emptyMap(), emptyMap())
}

/** 서버 간 조회 테스트가 함께 쓰는 조립. [store]는 실제 저장 값을 가진 가짜를 감싼다. */
class PartnerFixture(
    properties: List<PropertyInfo>,
    store: PriceStore,
    deadlineMs: Long = 500,
) {
    val clock: Clock = Clock.fixed(Instant.parse("2026-12-01T03:00:00Z"), ZoneOffset.UTC)
    val probe = PartnerStoreProbe(store)
    val demand = RecordingDemandSignals()
    val meters = SimpleMeterRegistry()
    private val executor = Executors.newFixedThreadPool(4) { r -> Thread(r, "partner-test").apply { isDaemon = true } }
    private val props = PartnerProperties(deadlineMs)

    val mvc: MockMvc = MockMvcBuilders
        .standaloneSetup(
            PartnerController(
                PartnerService(FakeCatalog(properties), probe, executor, props, meters),
                demand, clock, props, meters,
            ),
        )
        .addFilters<StandaloneMockMvcBuilder>(PartnerBrowseMarkerFilter())
        .build()

    fun post(body: String, vararg headers: Pair<String, String>): ResultActions {
        val request = MockMvcRequestBuilders.post("/api/partner/availability").contentType(MediaType.APPLICATION_JSON).content(body)
        headers.forEach { (k, v) -> request.header(k, v) }
        return mvc.perform(request)
    }

    companion object {
        fun body(ids: List<String>, extra: String = "") =
            """{"propertyIds":[${ids.joinToString(",") { "\"$it\"" }}],"checkin":"2026-12-10","nights":2,"adults":2,"children":0$extra}"""
    }
}
