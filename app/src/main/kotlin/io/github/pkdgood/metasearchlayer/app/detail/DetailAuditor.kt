package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.DetailSampleSupplier
import io.github.pkdgood.metasearchlayer.core.event.ListedPrice
import org.slf4j.LoggerFactory

/**
 * 실험 전용 헤더 `X-Debug-Screen`이 있는 상세 요청마다 대조용 기록 `DetailSample`을 남긴다(08 문서 1.1).
 * 응답을 만든 뒤 부르고, 기록이 실패해도 요청을 실패시키지 않는다.
 */
class DetailAuditor(private val recorder: AuditRecorder) {
    private val log = LoggerFactory.getLogger(DetailAuditor::class.java)

    fun record(
        requestId: String,
        atMs: Long,
        clientId: String,
        screenId: String?,
        listedHeader: String?,
        stayKey: String,
        view: DetailView,
    ) {
        if (screenId.isNullOrBlank() || screenId.length > MAX_SCREEN_ID) return
        try {
            recorder.detailSample(
                DetailSample(
                    requestId = requestId,
                    atMs = atMs,
                    clientId = clientId,
                    screenId = screenId,
                    regionId = view.property.regionId.value,
                    propertyId = view.property.id.value,
                    stayKey = stayKey,
                    listed = parseListed(listedHeader, atMs),
                    suppliers = view.suppliers.map { it.toSample() },
                ),
            )
        } catch (e: Exception) {
            log.warn("[detail] 대조용 기록 실패: propertyId={} error={}", view.property.id.value, e.toString())
        }
    }

    private fun SupplierDetail.toSample(): DetailSampleSupplier {
        val cheapest = stay.cheapest
        return DetailSampleSupplier(
            supplierId = stay.supplierId.value,
            available = stay.available,
            refetch = refetch.name,
            cheapestOptionId = cheapest?.optionId?.value,
            cheapestRateType = cheapest?.rateType?.value,
            cheapestTotalMinor = cheapest?.totalMinor,
            confirmedAtMs = stay.confirmedAt.toEpochMilli(),
        )
    }

    /** `<supplierId>|<totalMinor>|<confirmedAtMs>|<경과 밀리초>`. 형식이 틀리면 null. */
    private fun parseListed(header: String?, atMs: Long): ListedPrice? {
        val parts = header?.split("|") ?: return null
        if (parts.size != 4 || parts[0].isBlank()) return null
        val total = parts[1].toLongOrNull() ?: return null
        val confirmedAtMs = parts[2].toLongOrNull() ?: return null
        val elapsedMs = parts[3].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        return ListedPrice(parts[0], total, confirmedAtMs, atMs - elapsedMs)
    }

    companion object {
        const val MAX_SCREEN_ID = 64
    }
}
