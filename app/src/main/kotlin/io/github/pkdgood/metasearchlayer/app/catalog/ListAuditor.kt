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
    @Value("\${metasearchlayer.audit.coverage-sample-rate:0.01}") private val coverageSampleRate: Double,
) {
    private val log = LoggerFactory.getLogger(ListAuditor::class.java)

    fun record(requestId: String, clientId: String, regionId: RegionId, stay: StayQuery, firstPage: Boolean, page: ListPage, filtered: Boolean = false) {
        // 필터가 걸린 요청은 ListSample을 남기지 않는다. ListSample에 필터가 없어 사후 대조가 빈 페이지를 결함으로 센다(06 문서 1.1).
        if (!filtered && sampled(requestId, "list", listSampleRate)) {
            safely("리스트 표본", requestId) {
                recorder.listSample(
                ListSample(
                    requestId = requestId,
                    atMs = clock.millis(),
                    clientId = clientId,
                    regionId = regionId.value,
                    stayKey = stay.key,
                    firstPage = firstPage,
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
        }
        if (sampled(requestId, "coverage", coverageSampleRate)) {
            coverageExecutor.execute {
                safely("커버리지 표본", requestId) {
                    // 큐에서 기다린 시간이 아니라 저장소를 읽는 시각을 찍는다
                    val atMs = clock.millis()
                    val ids = listService.listable(regionId, stay).map { it.value }
                    recorder.coverageSnapshot(CoverageSnapshot(requestId, atMs, regionId.value, stay.key, ids))
                }
            }
        }
    }

    /** 기록 발행은 응답을 실패시키지 않는다. 실패 지표는 기록기가 센다. */
    private fun safely(what: String, requestId: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log.warn("[catalog] {} 실패: requestId={} error={}", what, requestId, e.toString())
        }
    }

    private fun sampled(requestId: String, salt: String, rate: Double): Boolean =
        Math.floorMod("$salt:$requestId".hashCode(), BUCKETS) < rate * BUCKETS

    companion object {
        const val COVERAGE_EXECUTOR = "catalogCoverageExecutor"
        private const val BUCKETS = 10_000
    }
}
