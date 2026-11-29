package io.github.pkdgood.metasearchlayer.mocksupplier.dialect.b

/** 03 문서 8절의 방언 B 응답. 요금 조회가 성공이면 `status: "ok"`와 중첩된 `data`, 오류면 `status: "error"`와 `error`다. */
data class AvailabilityResponse(val data: AvailabilityData, val status: String = "ok")

data class AvailabilityData(val hotels: List<HotelOffer>)

data class HotelOffer(val code: String, val rooms: List<RoomOffer>)

data class RoomOffer(val roomCode: String, val rates: List<RateOffer>)

/** 금액은 주 단위 10진수 문자열이다. `amount + tax`가 엔진의 총액이다. */
data class RateOffer(val rateCode: String, val amount: String, val tax: String, val currency: String)

data class ErrorDetail(val code: String, val message: String)

data class ErrorResponseB(val error: ErrorDetail, val status: String = "error")
