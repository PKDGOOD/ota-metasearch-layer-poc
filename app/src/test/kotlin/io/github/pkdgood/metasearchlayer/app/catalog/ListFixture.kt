package io.github.pkdgood.metasearchlayer.app.catalog

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Executor

/** 리스트 API 테스트가 함께 쓰는 조립. 저장소, 조회 기록, 대조용 기록은 모두 가짜다. */
class ListFixture(
    properties: List<io.github.pkdgood.metasearchlayer.core.model.PropertyInfo>,
    listSampleRate: Double = 0.0,
    coverageSampleRate: Double = 0.0,
) {
    val clock: Clock = Clock.fixed(Instant.parse("2026-12-01T03:00:00Z"), ZoneOffset.UTC)
    val store = FakePriceStore()
    val seenStays = RecordingSeenStays()
    val recorder = RecordingAuditRecorder()
    val meters = SimpleMeterRegistry()

    private val listService = ListService(FakeCatalog(properties), store)
    private val auditor = ListAuditor(recorder, listService, clock, Executor { it.run() }, listSampleRate, coverageSampleRate)

    val mvc: MockMvc = MockMvcBuilders
        .standaloneSetup(PropertyListController(FakeCatalog(properties), listService, auditor, seenStays, clock, meters))
        .addFilters<StandaloneMockMvcBuilder>(BrowseMarkerFilter())
        .build()

    fun list(query: String = VALID_QUERY, vararg headers: Pair<String, String>) =
        mvc.perform(get("/api/properties?$query").also { r -> headers.forEach { (k, v) -> r.header(k, v) } })

    companion object {
        const val VALID_QUERY = "region=rg001&checkin=2026-12-10&nights=2&adults=2"
    }
}
