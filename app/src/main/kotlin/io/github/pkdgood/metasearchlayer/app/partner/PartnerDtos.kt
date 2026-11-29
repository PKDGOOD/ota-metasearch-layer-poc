package io.github.pkdgood.metasearchlayer.app.partner

import org.springframework.http.HttpStatus

/** POST /api/partner/availability 요청 본문(06 문서 5절). 빠진 값은 컨트롤러가 400으로 거른다. */
data class PartnerRequest(
    val propertyIds: List<String>? = null,
    val checkin: String? = null,
    val nights: Int? = null,
    val adults: Int? = null,
    val children: Int? = null,
)

data class PartnerResponse(val items: List<PartnerItem>)

/** 가격이 없으면 [price]는 null이다. */
data class PartnerItem(val propertyId: String, val price: PartnerPrice?)

data class PartnerPrice(
    val supplierId: String,
    val totalMinor: Long,
    val currency: String,
    val confirmedAtMs: Long,
)

/** 오류 응답 `{ "error": 코드, "message": 설명 }`이 되는 예외 */
class PartnerApiException(val status: HttpStatus, val code: String, message: String) : RuntimeException(message)
