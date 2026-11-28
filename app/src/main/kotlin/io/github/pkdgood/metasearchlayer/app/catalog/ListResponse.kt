package io.github.pkdgood.metasearchlayer.app.catalog

/** `GET /api/properties`의 200 응답(06 문서 1절). */
data class ListResponse(val items: List<ListItem>, val nextCursor: String?)

data class ListItem(
    val propertyId: String,
    val name: String,
    val starRating: Int,
    val reviewScore: Double,
    /** supplierId, totalMinor, currency, confirmedAtMs. 디버그 헤더가 있으면 roomTypeId, optionId, rateType도 */
    val price: Map<String, Any>,
)
