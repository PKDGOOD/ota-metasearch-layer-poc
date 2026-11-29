package io.github.pkdgood.metasearchlayer.app.audit

import io.github.pkdgood.metasearchlayer.core.event.CoverageSnapshot
import io.github.pkdgood.metasearchlayer.core.event.DetailSample
import io.github.pkdgood.metasearchlayer.core.event.ListSample
import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord

/** 대조용 기록을 audit-events 토픽에 남긴다(08 문서 1절). 응답을 늦추거나 실패시키지 않는다. */
interface AuditRecorder {
    fun listSample(record: ListSample)

    fun coverageSnapshot(record: CoverageSnapshot)

    fun quote(record: QuoteRecord)

    /**
     * 2단계(08 문서 1.1). Kafka 구현은 WP LAB이 넣는다. 그 전에는 부르는 곳이 없고,
     * 불리면 조용히 넘어가지 않도록 예외를 던진다. 테스트용 가짜는 그대로 컴파일된다.
     */
    fun detailSample(record: DetailSample) {
        throw UnsupportedOperationException("AuditRecorder.detailSample은 2단계 WP LAB에서 구현한다")
    }
}
