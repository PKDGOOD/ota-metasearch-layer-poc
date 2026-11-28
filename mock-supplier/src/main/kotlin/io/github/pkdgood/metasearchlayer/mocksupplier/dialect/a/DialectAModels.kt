package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a

import com.fasterxml.jackson.annotation.JsonInclude

/** 요청 본문. 빠진 필드를 400으로 돌려주려고 모두 널 허용으로 받는다. */
data class RatesRequest(
    val hotelIds: List<String>? = null,
    val checkIn: String? = null,
    val nights: Int? = null,
    val adults: Int? = null,
    val children: Int? = null,
    val rateType: String? = null,
)

data class PriceCheckRequest(
    val hotelId: String? = null,
    val roomId: String? = null,
    val rateId: String? = null,
    val checkIn: String? = null,
    val nights: Int? = null,
    val adults: Int? = null,
    val children: Int? = null,
    val rateType: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class RateItem(
    val hotelId: String,
    val roomId: String? = null,
    val rateId: String? = null,
    val total: Long? = null,
    val currency: String? = null,
    val available: Boolean,
    val version: Long,
)

data class RatesResponse(val results: List<RateItem>)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PriceCheckResponse(
    val available: Boolean,
    val total: Long? = null,
    val currency: String? = null,
    val version: Long,
    val validUntil: Long,
)

data class ErrorResponse(val error: String)
