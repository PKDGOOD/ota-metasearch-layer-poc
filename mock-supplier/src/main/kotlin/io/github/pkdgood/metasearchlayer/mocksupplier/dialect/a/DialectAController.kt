package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.PriceEngine
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.SupplierProfile
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.LocalDate

@RestController
class DialectAController(
    profiles: List<SupplierProfile>,
    private val catalog: SeedCatalog,
    private val engine: PriceEngine,
    private val clock: Clock,
    private val mapper: JsonMapper,
) {
    private val profiles: Map<String, SupplierProfile> = profiles.filter { it.dialect == "a" }.associateBy { it.id }

    @PostMapping("/a/{sid}/rates", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun rates(@PathVariable sid: String, @RequestBody(required = false) body: String?): ResponseEntity<Any> {
        val profile = profiles[sid] ?: return json(HttpStatus.NOT_FOUND, ErrorResponse("NOT_FOUND"))
        val request = parse(body, RatesRequest::class.java)
        val hotelIds = request?.hotelIds
        val stay = request?.let { stayOf(it.checkIn, it.nights, it.adults, it.children) }
        val rateType = request?.rateType?.takeIf { it in profile.rateTypes }
        if (hotelIds.isNullOrEmpty() || stay == null || rateType == null) return badRequest()

        val supplierId = SupplierId(profile.id)
        val now = clock.millis()
        val results = hotelIds.distinct().mapNotNull { hotelId ->
            val propertyId = catalog.toService(supplierId, hotelId) ?: return@mapNotNull null
            val quote = engine.propertyQuote(supplierId, propertyId, RateType(rateType), stay, now)
            if (quote.sellable.isEmpty()) {
                listOf(RateItem(hotelId, available = false, version = quote.version))
            } else {
                quote.sellable.map { q ->
                    val ref = catalog.toSupplierOption(supplierId, q.option.optionId)!!
                    RateItem(hotelId, ref.roomId, ref.rateId, q.total, "KRW", true, q.version)
                }
            }
        }.flatten()
        return json(HttpStatus.OK, RatesResponse(results))
    }

    private fun stayOf(checkIn: String?, nights: Int?, adults: Int?, children: Int?): StayQuery? {
        if (checkIn == null || nights == null || adults == null || children == null) return null
        return try {
            StayQuery(LocalDate.parse(checkIn), nights, Occupancy(adults, children))
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun <T> parse(body: String?, type: Class<T>): T? {
        if (body.isNullOrBlank()) return null
        return try {
            mapper.readValue(body, type)
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun badRequest() = json(HttpStatus.BAD_REQUEST, ErrorResponse("BAD_REQUEST"))

    private fun json(status: HttpStatus, body: Any): ResponseEntity<Any> = ResponseEntity.status(status).body(body)
}
