package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.listwait.ListFilter
import io.github.pkdgood.metasearchlayer.app.sync.SeenStays
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SubRegionId
import io.micrometer.core.instrument.DistributionSummary
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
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
    private val seenStays: SeenStays,
    private val clock: Clock,
    meters: MeterRegistry,
) {
    private val listTimer = Timer.builder("metasearchlayer.list").publishPercentileHistogram().register(meters)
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

            seenStays.touch(regionId, stay)
            val page = listService.list(regionId, stay, afterRank, filter)
            scannedSummary.record(page.scanned.toDouble())

            val requestId = requestIdHeader?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            auditor.record(requestId, clientIdHeader?.takeIf { it.isNotBlank() } ?: "anonymous", regionId, stay, cursor == null, page, filtered = !filter.isEmpty)

            val debug = debugOption.equals("true", ignoreCase = true)
            return ListResponse(page.items.map { toItem(it, debug) }, page.nextCursor)
        } finally {
            listTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS)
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
    }
}
