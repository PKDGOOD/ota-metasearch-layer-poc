package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.DetailSample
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
    /** `firstPage`가 없는 예전 `LIST_SAMPLE` 건수. `listSamples`에는 `firstPage=false`로 들어 있어 `emptyListWithBookable`에서 빠진다. */
    val listSamplesWithoutFirstPage: Int = 0,
    /** 2단계. 1단계 기록만 있으면 비어 있다 */
    val detailSamples: List<DetailSample> = emptyList(),
) {
    companion object {
        /** `atMs`가 `[fromMs, toMs]`인 줄만 남긴다. `atMs`를 읽지 못하는 줄은 오류로 끝낸다. */
        fun inWindow(lines: List<String>, fromMs: Long, toMs: Long): List<String> = lines.filter { line ->
            if (line.isBlank()) return@filter false
            val at = mapper.readTree(line).get("atMs")?.asLong() ?: throw IllegalArgumentException("atMs가 없는 대조용 기록: $line")
            at in fromMs..toMs
        }

        private val mapper: JsonMapper = JsonMapper.builder()
            .addModule(kotlinModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build()

        /** `type` 필드로 셋을 구분한다. 빈 줄은 건너뛰고, 모르는 `type`이나 깨진 줄은 오류로 끝낸다. */
        fun parse(lines: Sequence<String>): AuditLog {
            val lists = mutableListOf<ListSample>()
            val coverages = mutableListOf<CoverageSnapshot>()
            val quotes = mutableListOf<QuoteRecord>()
            val details = mutableListOf<DetailSample>()
            var withoutFirstPage = 0
            lines.filter { it.isNotBlank() }.forEach { line ->
                val node = mapper.readTree(line)
                when (val type = node.get("type")?.asString()) {
                    "LIST_SAMPLE" -> {
                        // 예전 기록에는 firstPage가 없다. false로 읽어 emptyListWithBookable에서 빼고 건수만 남긴다
                        if (node.get("firstPage") == null) {
                            withoutFirstPage++
                            (node as tools.jackson.databind.node.ObjectNode).put("firstPage", false)
                        }
                        lists += mapper.treeToValue(node, ListSample::class.java)
                    }
                    "COVERAGE_SNAPSHOT" -> coverages += mapper.treeToValue(node, CoverageSnapshot::class.java)
                    "QUOTE" -> quotes += mapper.treeToValue(node, QuoteRecord::class.java)
                    "DETAIL_SAMPLE" -> details += mapper.treeToValue(node, DetailSample::class.java)
                    else -> throw IllegalArgumentException("모르는 대조용 기록 type: $type")
                }
            }
            return AuditLog(lists, coverages, quotes, listSamplesWithoutFirstPage = withoutFirstPage, detailSamples = details)
        }
    }
}
