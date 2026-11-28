package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.ListSampleItem
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.concurrent.Executor

/** 리스트 응답의 대조용 기록을 표본으로 남긴다(08 문서 1절). 뽑을지는 requestId의 해시로 정한다. */
@Component
class ListAuditor(
    private val recorder: AuditRecorder,
    private val listService: ListService,
    private val clock: Clock,
    @Qualifier(COVERAGE_EXECUTOR) private val coverageExecutor: Executor,
    @Value("\${metasearchlayer.audit.list-sample-rate:0.02}") private val listSampleRate: Double,
    @Value("\${metasearchlayer.audit.coverage-sample-rate:0.002}") private val coverageSampleRate: Double,
) {
    private val log = LoggerFactory.getLogger(ListAuditor::class.java)

    fun record(requestId: String, clientId: String, regionId: RegionId, stay: StayQuery, page: ListPage) {
        if (sampled(requestId, "list", listSampleRate)) {
            recorder.listSample(
                ListSample(
                    requestId = requestId,
                    atMs = clock.millis(),
                    clientId = clientId,
                    regionId = regionId.value,
                    stayKey = stay.key,
                    items = page.items.map {
                        ListSampleItem(
                            propertyId = it.property.id.value,
                            supplierId = it.supplierId.value,
                            roomTypeId = it.option.roomTypeId.value,
                            optionId = it.option.optionId.value,
                            rateType = it.option.rateType.value,
                            totalMinor = it.option.totalMinor,
                            confirmedAtMs = it.confirmedAt.toEpochMilli(),
                        )
                    },
                ),
            )
        }
        if (sampled(requestId, "coverage", coverageSampleRate)) {
            val atMs = clock.millis()
            coverageExecutor.execute {
                try {
                    val ids = listService.listable(regionId, stay).map { it.value }
                    recorder.coverageSnapshot(CoverageSnapshot(requestId, atMs, regionId.value, stay.key, ids))
                } catch (e: Exception) {
                    log.warn("[catalog] 커버리지 표본 실패: requestId={} error={}", requestId, e.toString())
                }
            }
        }
    }

    private fun sampled(requestId: String, salt: String, rate: Double): Boolean =
        Math.floorMod("$salt:$requestId".hashCode(), BUCKETS) < rate * BUCKETS

    companion object {
        const val COVERAGE_EXECUTOR = "catalogCoverageExecutor"
        private const val BUCKETS = 10_000
    }
}
