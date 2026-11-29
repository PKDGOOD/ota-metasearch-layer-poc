package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.SupplierLimit
import tools.jackson.databind.DeserializationFeature
import tools.jackson.dataformat.yaml.YAMLMapper
import tools.jackson.module.kotlin.kotlinModule
import java.nio.file.Files
import java.nio.file.Path

/**
 * `deploy/suppliers/<id>.yaml`에서 실험 실행기가 쓰는 값만 읽는다(03 문서 3절). 나머지 필드는 무시한다.
 * 2단계 판정에 쓰는 `changeRatePerHour`, `priceCheckValidity`, `limit.blockFor`도 읽는다(읽기만 한다).
 * @property priceCheckValidityMs 가격 확인 결과를 고정하는 공급사(방언 A)의 유효 시간. 없으면 null(방언 B)
 * @property blockForMs 한도를 넘으면 차단하는 공급사의 차단 시간. 없으면 null
 * @property changeRatePerHour 프로필의 단위당 기본 변경률. 없으면 null
 * @property errorRate 프로필(과 `supplierOverrides`)의 503 비율. I3이 `errorRate` 장애를 가릴 때 쓴다
 * @property changeRateMultiplier 설정의 `supplierOverrides`가 거는 변경 빈도 배수(처음 값). 기본 1
 */
data class SupplierProfile(
    val id: String,
    val share: Double,
    val limit: SupplierLimit,
    val priceCheckValidityMs: Long? = null,
    val blockForMs: Long? = null,
    val changeRatePerHour: Double? = null,
    val changeRateMultiplier: Double = 1.0,
    val errorRate: Double = 0.0,
) {
    /** 가격 확인 결과를 고정하지 않으면 I4를 정답과 직접 비교한다(08 문서 6.4) */
    val pinsPriceCheck: Boolean get() = priceCheckValidityMs != null

    val blocks: Boolean get() = blockForMs != null

    companion object {
        private val mapper: YAMLMapper = YAMLMapper.builder()
            .addModule(kotlinModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()

        private data class Raw(
            val id: String, val share: Double = 1.0, val limit: RawLimit,
            val priceCheckValidity: String? = null, val changeRatePerHour: Double? = null,
            val errorRate: Double = 0.0,
        )
        private data class RawLimit(val permits: Int, val per: String, val blockFor: String? = null)

        fun load(dir: Path, sid: String, overrides: Map<String, Any> = emptyMap()): SupplierProfile {
            val file = dir.resolve("$sid.yaml")
            if (!Files.exists(file)) throw ScenarioException("공급사 프로필이 없음: $file")
            val raw = try {
                mapper.readValue(Files.readString(file), Raw::class.java)
            } catch (e: Exception) {
                throw ScenarioException("공급사 프로필을 읽지 못함: $file: ${e.message}", e)
            }
            val permits = (overrides["limitPermits"] as? Number)?.toInt() ?: raw.limit.permits
            val multiplier = (overrides["changeRateMultiplier"] as? Number)?.toDouble() ?: 1.0
            return SupplierProfile(
                raw.id, raw.share, SupplierLimit(permits, Durations.parseMs(raw.limit.per) / 1000.0),
                priceCheckValidityMs = raw.priceCheckValidity?.let { Durations.parseMs(it) },
                blockForMs = raw.limit.blockFor?.let { Durations.parseMs(it) },
                changeRatePerHour = raw.changeRatePerHour,
                changeRateMultiplier = multiplier,
                errorRate = (overrides["errorRate"] as? Number)?.toDouble() ?: raw.errorRate,
            )
        }
    }
}
