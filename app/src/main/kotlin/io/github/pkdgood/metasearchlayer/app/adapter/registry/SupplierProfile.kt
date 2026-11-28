package io.github.pkdgood.metasearchlayer.app.adapter.registry

import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import tools.jackson.databind.JsonNode
import tools.jackson.dataformat.yaml.YAMLMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * deploy/suppliers 디렉터리의 yaml 파일 중 app이 쓰는 값(03 문서 3절). latency, errorRate 같은 mock 공급사용 값은 읽지 않는다.
 */
data class SupplierProfile(
    val id: SupplierId,
    val dialect: String,
    val batchSize: Int,
    val rateTypes: List<RateType>,
    val limit: LimitSpec,
    val priceCheckValidity: Duration,
    val baseUrl: String,
    val authKey: String,
    val authSecret: String,
) {
    companion object {
        private val mapper = YAMLMapper()

        /** 디렉터리의 yaml 파일을 파일 이름 순으로 읽는다. 형식이 틀리면 IllegalArgumentException. */
        fun loadAll(dir: Path): List<SupplierProfile> =
            Files.list(dir).use { files -> files.filter { it.toString().endsWith(".yaml") }.sorted().map(::load).toList() }

        fun load(file: Path): SupplierProfile {
            try {
                return parse(mapper.readTree(Files.readString(file)))
            } catch (e: RuntimeException) {
                throw IllegalArgumentException("공급사 프로필을 읽지 못함: $file (${e.message})", e)
            }
        }

        private fun parse(root: JsonNode): SupplierProfile {
            val limit = root.required("limit")
            val kind = limit.text("kind")
            require(kind == "rate") { "지원하지 않는 한도 종류: $kind" }
            require(root.required("rateTypes").size() > 0) { "rateTypes가 비어 있다" }
            require(root.required("batchSize").intValue() >= 1) { "batchSize는 1 이상이어야 한다" }
            require(limit.required("permits").intValue() >= 1) { "limit.permits는 1 이상이어야 한다" }
            require(!parseDuration(limit.text("per")).isZero) { "limit.per는 0보다 커야 한다" }
            return SupplierProfile(
                id = SupplierId(root.text("id")),
                dialect = root.text("dialect"),
                batchSize = root.required("batchSize").intValue(),
                rateTypes = root.required("rateTypes").values().map { RateType(it.stringValue()) },
                limit = LimitSpec.Rate(
                    permits = limit.required("permits").intValue(),
                    per = parseDuration(limit.text("per")),
                    windowAligned = limit.required("windowAligned").booleanValue(),
                ),
                priceCheckValidity = parseDuration(root.text("priceCheckValidity")),
                baseUrl = root.text("baseUrl"),
                authKey = root.required("auth").text("key"),
                authSecret = root.required("auth").text("secret"),
            )
        }

        private fun JsonNode.required(field: String): JsonNode =
            requireNotNull(get(field)?.takeUnless { it.isNull }) { "필드가 없음: $field" }

        private fun JsonNode.text(field: String): String = required(field).stringValue()

        /** "60s", "400ms", "2m", "1h" */
        internal fun parseDuration(text: String): Duration {
            val m = requireNotNull(DURATION.matchEntire(text)) { "시간 형식이 아님: $text" }
            val amount = m.groupValues[1].toLong()
            return when (m.groupValues[2]) {
                "ms" -> Duration.ofMillis(amount)
                "s" -> Duration.ofSeconds(amount)
                "m" -> Duration.ofMinutes(amount)
                else -> Duration.ofHours(amount)
            }
        }

        private val DURATION = Regex("(\\d+)(ms|s|m|h)")
    }
}
