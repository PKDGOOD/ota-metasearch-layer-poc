package io.github.pkdgood.metasearchlayer.core.event

// 토픽 audit-events의 값. 키는 requestId. JSON에서는 type 필드로 구분한다(08 문서 1절, 2단계 DETAIL_SAMPLE은 1.1).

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
    /** 2단계. 요청 헤더 X-Debug-Screen. 없으면 null(08 문서 1.1) */
    val screenId: String? = null,
    /** 2단계. 응답의 checkedAtMs(PriceCheck.requestedAt). UNVERIFIED면 null */
    val checkedAtMs: Long? = null,
)

/** type = "DETAIL_SAMPLE". 2단계. X-Debug-Screen이 있는 상세 요청마다 남긴다(08 문서 1.1). */
data class DetailSample(
    val requestId: String,
    /** 상세 요청을 받은 시각(앱 시계). 재조회 전 */
    val atMs: Long,
    val clientId: String,
    /** X-Debug-Screen */
    val screenId: String,
    /** 숙소의 지역(카탈로그) */
    val regionId: String,
    val propertyId: String,
    val stayKey: String,
    /** X-Debug-Listed가 있고 형식에 맞을 때만 */
    val listed: ListedPrice?,
    /** 응답의 suppliers와 같은 순서, 같은 수 */
    val suppliers: List<DetailSampleSupplier>,
)

data class ListedPrice(
    val supplierId: String,
    val totalMinor: Long,
    val confirmedAtMs: Long,
    /** atMs − 헤더의 경과 밀리초. 리스트 응답을 받은 시각의 앱 시계 추정 */
    val listedAtMs: Long,
)

data class DetailSampleSupplier(
    val supplierId: String,
    /** 응답의 available */
    val available: Boolean,
    /** 응답의 refetch(RefetchOutcome 이름) */
    val refetch: String,
    /** 팔 수 있는 옵션 중 가장 싼 것. 없으면 셋 다 null */
    val cheapestOptionId: String?,
    val cheapestRateType: String?,
    val cheapestTotalMinor: Long?,
    /** 응답의 공급사 confirmedAtMs */
    val confirmedAtMs: Long,
)
