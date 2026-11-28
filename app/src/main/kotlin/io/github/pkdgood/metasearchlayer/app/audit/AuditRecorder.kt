package io.github.pkdgood.metasearchlayer.app.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord

/** 대조용 기록을 audit-events 토픽에 남긴다(08 문서 1절). 응답을 늦추거나 실패시키지 않는다. */
interface AuditRecorder {
    fun listSample(record: ListSample)

    fun coverageSnapshot(record: CoverageSnapshot)

    fun quote(record: QuoteRecord)
}
