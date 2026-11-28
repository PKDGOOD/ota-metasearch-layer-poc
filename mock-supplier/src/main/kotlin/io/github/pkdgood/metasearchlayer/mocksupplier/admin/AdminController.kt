package io.github.pkdgood.metasearchlayer.mocksupplier.admin

import com.fasterxml.jackson.annotation.JsonInclude
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.mocksupplier.Chaos
import io.github.pkdgood.metasearchlayer.mocksupplier.SupplierRuntimes
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.ChangingUnitValues
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PriceCheckItem(
    val atMs: Long,
    val propertyId: String,
    val optionId: String,
    val rateType: String,
    val stayKey: String,
    val available: Boolean,
    val total: Long?,
    val validUntil: Long,
)

data class PriceCheckItems(val items: List<PriceCheckItem>)

/** 혼란 주입, 가격 확인 기록, 초기화. 방언과 무관하고 인증이 없으며 실험 실행기만 부른다. */
@RestController
class AdminController(
    private val runtimes: SupplierRuntimes,
    private val units: ChangingUnitValues,
    private val clock: Clock,
    private val mapper: JsonMapper,
) {
    /** 보낸 필드만 바뀌고 다음 요청부터 적용된다. 바뀐 뒤의 전체 값을 돌려준다. */
    @PutMapping("/admin/suppliers/{sid}/chaos", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun chaos(@PathVariable sid: String, @RequestBody(required = false) body: String?): ResponseEntity<Any> {
        val runtime = runtimes[sid] ?: return bad()
        val patch = parse(body) ?: return bad()
        val current = runtime.chaos
        val next = try {
            Chaos(
                latencyMultiplier = patch.number("latencyMultiplier", current.latencyMultiplier) { it >= 0 },
                errorRate = patch.number("errorRate", current.errorRate) { it in 0.0..1.0 },
                limitPermits = patch.number("limitPermits", current.limitPermits.toDouble()) { it >= 0 }.toInt(),
                changeRateMultiplier = patch.number("changeRateMultiplier", current.changeRateMultiplier) { it >= 0 },
                outage = patch.flag("outage", current.outage),
            )
        } catch (e: IllegalArgumentException) {
            return bad()
        }
        if (next.changeRateMultiplier != current.changeRateMultiplier) {
            units.setChangeRateMultiplier(SupplierId(sid), clock.millis(), next.changeRateMultiplier)
        }
        runtime.chaos = next
        return ResponseEntity.ok(next)
    }

    /** 그 구간에 내준 가격 확인 응답 전부. 서비스 쪽 ID. */
    @GetMapping("/admin/price-checks", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun priceChecks(@RequestParam sid: String, @RequestParam from: Long, @RequestParam to: Long): ResponseEntity<Any> {
        val runtime = runtimes[sid] ?: return bad()
        if (from > to) return bad()
        val items = runtime.priceChecks.between(from, to).map {
            PriceCheckItem(it.atMs, it.propertyId, it.optionId, it.rateType, it.stayKey, it.available, it.total, it.validUntil)
        }
        return ResponseEntity.ok(PriceCheckItems(items))
    }

    /** 상태를 비우고 시드부터 다시 시작한다. 혼란 값은 프로필 값으로 돌아간다. */
    @PostMapping("/admin/reset", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun reset(): ResponseEntity<Any> {
        units.reset(clock.millis())
        for (runtime in runtimes.all()) runtime.reset()
        return ResponseEntity.ok(mapOf("status" to "reset"))
    }

    private fun parse(body: String?): JsonNode? {
        if (body.isNullOrBlank()) return null
        return try {
            mapper.readTree(body).takeIf { it.isObject }
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun JsonNode.number(name: String, fallback: Double, valid: (Double) -> Boolean): Double {
        val node = get(name) ?: return fallback
        require(node.isNumber) { "$name 숫자가 아님" }
        return node.asDouble().also { require(valid(it)) { "$name 범위를 벗어남" } }
    }

    private fun JsonNode.flag(name: String, fallback: Boolean): Boolean {
        val node = get(name) ?: return fallback
        require(node.isBoolean) { "$name 불리언이 아님" }
        return node.asBoolean()
    }

    private fun bad(): ResponseEntity<Any> = ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to "BAD_REQUEST"))
}
