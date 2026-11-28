package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule

/** `audit-events` 토픽에서 모은 기록. 한 줄에 JSON 하나(`audit-events.jsonl`)로 저장한다. */
data class AuditLog(
    val listSamples: List<ListSample> = emptyList(),
    val coverageSnapshots: List<CoverageSnapshot> = emptyList(),
    val quotes: List<QuoteRecord> = emptyList(),
) {
    companion object {
        private val mapper: JsonMapper = JsonMapper.builder()
            .addModule(kotlinModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()

        /** `type` 필드로 셋을 구분한다. 빈 줄은 건너뛰고, 모르는 `type`이나 깨진 줄은 오류로 끝낸다. */
        fun parse(lines: Sequence<String>): AuditLog {
            val lists = mutableListOf<ListSample>()
            val coverages = mutableListOf<CoverageSnapshot>()
            val quotes = mutableListOf<QuoteRecord>()
            lines.filter { it.isNotBlank() }.forEach { line ->
                val node = mapper.readTree(line)
                when (val type = node.get("type")?.asString()) {
                    "LIST_SAMPLE" -> lists += mapper.treeToValue(node, ListSample::class.java)
                    "COVERAGE_SNAPSHOT" -> coverages += mapper.treeToValue(node, CoverageSnapshot::class.java)
                    "QUOTE" -> quotes += mapper.treeToValue(node, QuoteRecord::class.java)
                    else -> throw IllegalArgumentException("모르는 대조용 기록 type: $type")
                }
            }
            return AuditLog(lists, coverages, quotes)
        }
    }
}
