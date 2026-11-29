package io.github.pkdgood.metasearchlayer.app.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import tools.jackson.module.kotlin.kotlinModule

/** 대조용 기록을 `type` 필드가 붙은 JSON으로 바꾼다(08 문서 1절). */
object AuditJson {
    const val LIST_SAMPLE = "LIST_SAMPLE"
    const val COVERAGE_SNAPSHOT = "COVERAGE_SNAPSHOT"
    const val QUOTE = "QUOTE"
    const val DETAIL_SAMPLE = "DETAIL_SAMPLE"

    private val mapper: JsonMapper = JsonMapper.builder().addModule(kotlinModule()).build()

    fun encode(record: ListSample): String = encode(LIST_SAMPLE, record)

    fun encode(record: CoverageSnapshot): String = encode(COVERAGE_SNAPSHOT, record)

    fun encode(record: QuoteRecord): String = encode(QUOTE, record)

    fun encode(record: DetailSample): String = encode(DETAIL_SAMPLE, record)

    private fun encode(type: String, record: Any): String {
        val body = mapper.valueToTree<ObjectNode>(record)
        val out = mapper.createObjectNode()
        out.put("type", type)
        out.setAll(body)
        return mapper.writeValueAsString(out)
    }
}
