package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.listwait.ListFilter
import io.github.pkdgood.metasearchlayer.app.listwait.ListWait
import io.github.pkdgood.metasearchlayer.app.listwait.ListWaitOutcome
import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SubRegionId
import io.micrometer.core.instrument.DistributionSummary
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** `GET /api/properties` (06 문서 1절) */
@RestController
class PropertyListController(
    private val catalog: Catalog,
    private val listService: ListService,
    private val auditor: ListAuditor,
    private val demandSignals: DemandSignals,
    private val listWait: ListWait,
    private val clock: Clock,
    meters: MeterRegistry,
    @Value("\${metasearchlayer.listwait.wait-cap-ms:1000}") private val waitCapMs: Long,
) {
    // 판정은 버킷의 개수로 하므로 300ms 경계를 반드시 둔다(08 문서 2.2).
    private val listTimer = listTimer("metasearchlayer.list", meters)
    private val noWaitTimer = listTimer("metasearchlayer.list.nowait", meters)
    private val scannedSummary = DistributionSummary.builder("metasearchlayer.list.scanned")
        .publishPercentileHistogram().register(meters)

    @GetMapping("/api/properties")
    fun list(
        @RequestParam(required = false) region: String?,
        @RequestParam(required = false) checkin: String?,
        @RequestParam(required = false) nights: String?,
        @RequestParam(required = false) adults: String?,
        @RequestParam(required = false) children: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) stars: String?,
        @RequestParam(required = false) minReview: String?,
        @RequestParam(required = false) subRegion: String?,
        @RequestHeader("X-Debug-Option", required = false) debugOption: String?,
        @RequestHeader("X-Request-Id", required = false) requestIdHeader: String?,
        @RequestHeader("X-Client-Id", required = false) clientIdHeader: String?,
    ): ListResponse {
        val started = System.nanoTime()
        var waited = false
        try {
            val regionId = RegionId(region.orBadRequest("region"))
            val stay = parseStay(checkin, nights, adults, children)
            if (regionId !in catalog.regions()) {
                throw ListApiException(HttpStatus.NOT_FOUND, "UNKNOWN_REGION", "모르는 지역: ${regionId.value}")
            }
            val afterRank = cursor?.let {
                Cursor.decode(it) ?: throw ListApiException(HttpStatus.BAD_REQUEST, "BAD_CURSOR", "풀 수 없는 커서")
            }

            val filter = parseFilter(regionId, stars, minReview, subRegion)

            var page = listService.list(regionId, stay, afterRank, filter)
            var scanned = page.scanned
            if (cursor == null && page.items.isEmpty()) {
                // 빈 첫 페이지만 공급사 쪽 채우기를 기다린다(06 문서 1.2). 호출은 listwait 실행기가 한다.
                val outcome = listWait.await(regionId, stay, filter, Duration.ofMillis(waitCapMs))
                waited = outcome != ListWaitOutcome.RECENT && outcome != ListWaitOutcome.DISABLED
                if (outcome != ListWaitOutcome.DISABLED && outcome != ListWaitOutcome.NO_BUDGET) {
                    page = listService.list(regionId, stay, afterRank, filter)
                    scanned += page.scanned
                }
            }
            scannedSummary.record(scanned.toDouble())

            val clientId = clientIdHeader?.takeIf { it.isNotBlank() } ?: "anonymous"
            demandSignals.record(clientId, DemandChannel.LIST, stay, regionId, page.items.map { it.property.id })

            val requestId = requestIdHeader?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            auditor.record(requestId, clientId, regionId, stay, cursor == null, page, filtered = !filter.isEmpty)

            val debug = debugOption.equals("true", ignoreCase = true)
            return ListResponse(page.items.map { toItem(it, debug) }, page.nextCursor)
        } finally {
            val elapsed = System.nanoTime() - started
            listTimer.record(elapsed, TimeUnit.NANOSECONDS)
            if (!waited) noWaitTimer.record(elapsed, TimeUnit.NANOSECONDS)
        }
    }

    @ExceptionHandler(ListApiException::class)
    fun onApiException(e: ListApiException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(e.status).body(mapOf("error" to e.code, "message" to (e.message ?: e.code)))

    private fun toItem(listed: ListedProperty, debug: Boolean): ListItem {
        val price = linkedMapOf<String, Any>(
            "supplierId" to listed.supplierId.value,
            "totalMinor" to listed.option.totalMinor,
            "currency" to listed.option.currency,
            "confirmedAtMs" to listed.confirmedAt.toEpochMilli(),
        )
        if (debug) {
            price["roomTypeId"] = listed.option.roomTypeId.value
            price["optionId"] = listed.option.optionId.value
            price["rateType"] = listed.option.rateType.value
        }
        val p = listed.property
        return ListItem(p.id.value, p.name, p.starRating, p.reviewScore, price)
    }

    private fun parseStay(checkin: String?, nights: String?, adults: String?, children: String?): StayQuery {
        val date = try {
            LocalDate.parse(checkin.orBadRequest("checkin"))
        } catch (e: DateTimeParseException) {
            throw badRequest("checkin 형식이 yyyy-MM-dd가 아님")
        }
        val today = LocalDate.now(clock)
        if (date.isBefore(today) || date.isAfter(today.plusDays(MAX_CHECKIN_DAYS))) {
            throw badRequest("checkin은 오늘부터 ${MAX_CHECKIN_DAYS}일 이내여야 한다")
        }
        val n = nights.orBadRequest("nights").toIntOrNull()?.takeIf { it in 1..7 } ?: throw badRequest("nights는 1..7")
        val a = adults.orBadRequest("adults").toIntOrNull()?.takeIf { it in 1..8 } ?: throw badRequest("adults는 1..8")
        val c = (children ?: "0").toIntOrNull()?.takeIf { it in 0..6 } ?: throw badRequest("children은 0..6")
        return StayQuery(date, n, Occupancy(a, c))
    }

    private fun parseFilter(regionId: RegionId, stars: String?, minReview: String?, subRegion: String?): ListFilter {
        val starSet = stars?.let { value ->
            value.split(",").map { it.trim().toIntOrNull()?.takeIf { n -> n in 1..5 } ?: throw badRequest("stars는 쉼표로 나눈 1..5") }
                .toSet()
        }.orEmpty()
        val review = minReview?.let { value ->
            value.trim().toDoubleOrNull()?.takeIf { it in 0.0..5.0 } ?: throw badRequest("minReview는 0.0..5.0")
        }
        val subRegions = subRegion?.let { value ->
            val known = catalog.subRegions(regionId).toSet()
            value.split(",").map { SubRegionId(it.trim()) }
                .onEach { if (it !in known) throw badRequest("region에 속하지 않는 subRegion: ${it.value}") }
                .toSet()
        }.orEmpty()
        return ListFilter(starSet, review, subRegions)
    }

    private fun String?.orBadRequest(name: String): String =
        this?.takeIf { it.isNotBlank() } ?: throw badRequest("$name 값이 필요하다")

    private fun badRequest(message: String) = ListApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", message)

    companion object {
        private const val MAX_CHECKIN_DAYS = 180L

        private fun listTimer(name: String, meters: MeterRegistry): Timer =
            Timer.builder(name).publishPercentileHistogram().serviceLevelObjectives(Duration.ofMillis(300)).register(meters)
    }
}
