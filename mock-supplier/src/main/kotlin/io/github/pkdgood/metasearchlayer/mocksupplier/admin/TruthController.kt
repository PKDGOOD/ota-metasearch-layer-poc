package io.github.pkdgood.metasearchlayer.mocksupplier.admin

import com.fasterxml.jackson.annotation.JsonInclude
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef
import io.github.pkdgood.metasearchlayer.mocksupplier.SupplierRuntimes
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.ChangingUnitValues
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.PriceEngine
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.SalesWindow
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate

@JsonInclude(JsonInclude.Include.NON_NULL)
data class TruthOption(val available: Boolean, val total: Long? = null, val version: Long)

data class TruthBookable(val propertyIds: List<String>)

data class TruthChanges(val units: Int, val changes: Int)

/**
 * 정답 조회. 방언과 무관하고 인증이 없다. 정답은 엔진의 이력이며 가격 확인의 고정은 반영되지 않는다.
 * `at`은 과거 시각만 받는다. 지금보다 뒤이면 400. 판매 기간 밖의 숙박(03 문서 9절)은 판매 불가로 답하고 엔진을 건드리지 않는다.
 */
@RestController
class TruthController(
    private val runtimes: SupplierRuntimes,
    private val catalog: SeedCatalog,
    private val engine: PriceEngine,
    private val window: SalesWindow,
    private val units: ChangingUnitValues,
    private val clock: Clock,
) {
    @GetMapping("/admin/truth/option", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun option(
        @RequestParam sid: String,
        @RequestParam(required = false) hotelId: String?,
        @RequestParam(required = false) roomId: String?,
        @RequestParam(required = false) rateId: String?,
        @RequestParam(required = false) propertyId: String?,
        @RequestParam(required = false) roomTypeId: String?,
        @RequestParam(required = false) optionId: String?,
        @RequestParam rateType: String,
        @RequestParam checkIn: String,
        @RequestParam nights: Int,
        @RequestParam adults: Int,
        @RequestParam children: Int,
        @RequestParam(required = false) at: Long?,
    ): ResponseEntity<Any> {
        val runtime = runtimes[sid] ?: return bad()
        val supplierId = SupplierId(sid)
        val atMs = at ?: clock.millis()
        if (atMs > clock.millis() || rateType !in runtime.profile.rateTypes) return bad()
        val stay = stayOf(checkIn, nights, adults, children) ?: return bad()

        val serviceOption = when {
            optionId != null -> OptionId(optionId).takeIf { catalog.toSupplierOption(supplierId, it) != null }
            hotelId != null && roomId != null && rateId != null ->
                catalog.toServiceOption(supplierId, SupplierOptionRef(hotelId, roomId, rateId))?.second
            else -> null
        } ?: return bad()
        if (propertyId != null && !serviceOption.value.startsWith("$propertyId-")) return bad()
        if (roomTypeId != null && !serviceOption.value.startsWith("$roomTypeId-")) return bad()

        if (window.position(stay.checkin, atMs) != SalesWindow.Position.OPEN) return ok(TruthOption(available = false, version = 0))
        val quote = engine.optionQuote(supplierId, catalog.option(serviceOption)!!, RateType(rateType), stay, atMs)
        return ok(TruthOption(quote.available, quote.total, quote.version))
    }

    @GetMapping("/admin/truth/bookable", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun bookable(
        @RequestParam region: String,
        @RequestParam checkIn: String,
        @RequestParam nights: Int,
        @RequestParam adults: Int,
        @RequestParam children: Int,
        @RequestParam(required = false) at: Long?,
    ): ResponseEntity<Any> {
        val atMs = at ?: clock.millis()
        if (atMs > clock.millis()) return bad()
        val stay = stayOf(checkIn, nights, adults, children) ?: return bad()
        val properties = catalog.propertiesInRegion(RegionId(region)).ifEmpty { return bad() }
        if (window.position(stay.checkin, atMs) != SalesWindow.Position.OPEN) return ok(TruthBookable(emptyList()))

        val ids = properties.filter { property ->
            property.suppliers.any { supplierId ->
                val profile = runtimes[supplierId.value]?.profile ?: return@any false
                profile.rateTypes.any { rateType ->
                    engine.propertyQuote(supplierId, property.id, RateType(rateType), stay, atMs).sellable.isNotEmpty()
                }
            }
        }.map { it.id.value }
        return ok(TruthBookable(ids))
    }

    @GetMapping("/admin/truth/changes", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun changes(@RequestParam sid: String, @RequestParam from: Long, @RequestParam to: Long): ResponseEntity<Any> {
        if (runtimes[sid] == null || from > to || to > clock.millis()) return bad()
        val (unitCount, changeCount) = units.countChanges(SupplierId(sid), from, to)
        return ok(TruthChanges(unitCount, changeCount))
    }

    private fun stayOf(checkIn: String, nights: Int, adults: Int, children: Int): StayQuery? = try {
        StayQuery(LocalDate.parse(checkIn), nights, Occupancy(adults, children))
    } catch (e: RuntimeException) {
        null
    }

    private fun ok(body: Any): ResponseEntity<Any> = ResponseEntity.ok(body)

    private fun bad(): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to "BAD_REQUEST"))
}
