package io.github.pkdgood.metasearchlayer.core.event

// 토픽 audit-events의 값. 키는 requestId. JSON에서는 type 필드로 셋을 구분한다(08 문서 1절).

/** type = "LIST_SAMPLE" */
data class ListSample(
    val requestId: String,
    val atMs: Long,
    val clientId: String,
    val regionId: String,
    val stayKey: String,
    val firstPage: Boolean, // 커서 없이 부른 요청이면 true
    val items: List<ListSampleItem>,
)

data class ListSampleItem(
    val propertyId: String,
    val supplierId: String,
    val roomTypeId: String,
    val optionId: String,
    val rateType: String,
    val totalMinor: Long,
    val confirmedAtMs: Long,
)

/** type = "COVERAGE_SNAPSHOT" */
data class CoverageSnapshot(
    val requestId: String,
    val atMs: Long,
    val regionId: String,
    val stayKey: String,
    /** 그 시각에 리스트에 실릴 수 있는 숙소 전부 */
    val listablePropertyIds: List<String>,
)

/** type = "QUOTE" */
data class QuoteRecord(
    val requestId: String,
    val atMs: Long,
    val clientId: String,
    val supplierId: String,
    val propertyId: String,
    val roomTypeId: String,
    val optionId: String,
    val rateType: String,
    val stayKey: String,
    val displayedTotalMinor: Long,
    /** MATCH | CHANGED | SOLD_OUT | UNVERIFIED */
    val result: String,
    /** UNVERIFIED일 때 */
    val reason: String?,
    val totalMinor: Long?,
    val validUntilMs: Long?,
)
