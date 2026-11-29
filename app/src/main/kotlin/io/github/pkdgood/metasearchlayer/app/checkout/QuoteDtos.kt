package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.app.detail.DetailResponse

/** POST /api/checkout/quote 요청 본문(06 문서 2절). */
data class QuoteRequest(
    val supplierId: String,
    val propertyId: String,
    val roomTypeId: String,
    val optionId: String,
    val rateType: String,
    val checkin: String,
    val nights: Int,
    val adults: Int,
    val children: Int,
    val displayedTotalMinor: Long,
)

/** 200 응답. result는 MATCH | CHANGED | SOLD_OUT. */
data class QuoteResponse(
    val result: String,
    /** SOLD_OUT이면 null */
    val totalMinor: Long?,
    val currency: String?,
    val checkedAtMs: Long,
    /** 공급사가 유효 시간을 주지 않으면 null */
    val validUntilMs: Long?,
    /** 06 문서 2.1. CHANGED, SOLD_OUT이면 전체 재조회 결과(4절 모양). MATCH면 null */
    val refreshed: DetailResponse? = null,
)

/** 503 응답. */
data class UnverifiedResponse(
    val result: String = "UNVERIFIED",
    val reason: String,
    val retryAfterMs: Long,
)

data class ErrorResponse(val error: String, val message: String)
