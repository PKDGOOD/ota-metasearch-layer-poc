package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * 워커의 한 바퀴(07 문서 4절). 마감이 가장 급한 조합을 골라 숙소를 꺼내고 조회한 뒤,
 * 성공하지 못하면 숙소를 되돌린다. 쉬는 일은 하지 않고 쉴 시간만 돌려준다.
 */
class SyncWorker(
    private val queue: SyncQueue,
    private val fetcher: CellFetcher,
    private val gateway: SupplierGateway,
    private val props: SyncProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(SyncWorker::class.java)

    /** 한 바퀴를 돌고 다음 바퀴 전에 쉴 시간(ms)을 돌려준다. */
    fun runOnce(sid: SupplierId): Long {
        val stayKey = queue.dueCell(sid, clock.millis()) ?: return IDLE_PAUSE_MS
        val count = if (props.packing) gateway.capabilities(sid).batchSize else 1
        val propertyIds = queue.pop(sid, stayKey, count)
        if (propertyIds.isEmpty()) return 0

        val outcome = try {
            fetcher.fetch(sid, StayQuery.parse(stayKey), propertyIds)
        } catch (e: Exception) {
            log.warn("[sync] 수집 중 예외: sid={} stay={} error={}", sid.value, stayKey, e.toString())
            FetchOutcome.Retry(ERROR_PAUSE_MS)
        }
        return when (outcome) {
            FetchOutcome.Done -> 0
            is FetchOutcome.Retry -> {
                queue.requeue(sid, stayKey, propertyIds, clock.millis() + props.retryDelayMs)
                outcome.pauseMs
            }
        }
    }

    companion object {
        const val IDLE_PAUSE_MS = 200L
        const val ERROR_PAUSE_MS = 1000L
    }
}
