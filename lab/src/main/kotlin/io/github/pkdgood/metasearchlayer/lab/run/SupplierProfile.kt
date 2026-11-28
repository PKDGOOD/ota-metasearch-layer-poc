package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.SupplierLimit
import tools.jackson.databind.DeserializationFeature
import tools.jackson.dataformat.yaml.YAMLMapper
import tools.jackson.module.kotlin.kotlinModule
import java.nio.file.Files
import java.nio.file.Path

/** `deploy/suppliers/<id>.yaml`에서 실험 실행기가 쓰는 값만 읽는다(03 문서 3절). 나머지 필드는 무시한다. */
data class SupplierProfile(val id: String, val share: Double, val limit: SupplierLimit) {
    companion object {
        private val mapper: YAMLMapper = YAMLMapper.builder()
            .addModule(kotlinModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()

        private data class Raw(val id: String, val share: Double = 1.0, val limit: RawLimit)
        private data class RawLimit(val permits: Int, val per: String)

        fun load(dir: Path, sid: String, overrides: Map<String, Any> = emptyMap()): SupplierProfile {
            val file = dir.resolve("$sid.yaml")
            if (!Files.exists(file)) throw ScenarioException("공급사 프로필이 없음: $file")
            val raw = try {
                mapper.readValue(Files.readString(file), Raw::class.java)
            } catch (e: Exception) {
                throw ScenarioException("공급사 프로필을 읽지 못함: $file: ${e.message}", e)
            }
            val permits = (overrides["limitPermits"] as? Number)?.toInt() ?: raw.limit.permits
            return SupplierProfile(raw.id, raw.share, SupplierLimit(permits, Durations.parseMs(raw.limit.per) / 1000.0))
        }
    }
}
