package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.store.RateTypeStay
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.StockState

/** 06 문서 4절의 응답. 상세 API와 결제 확인의 `refreshed`가 같은 모양을 쓰도록 변환은 [toResponse] 하나만 둔다. */
data class DetailResponse(
    val propertyId: String,
    val name: String,
    val starRating: Int,
    val reviewScore: Double,
    val suppliers: List<SupplierBody>,
)

data class SupplierBody(
    val supplierId: String,
    val available: Boolean,
    val confirmedAtMs: Long,
    val refetch: String,
    val rooms: List<RoomBody>,
)

data class RoomBody(val roomTypeId: String, val options: List<OptionBody>)

data class OptionBody(
    val optionId: String,
    val rateType: String,
    val totalMinor: Long,
    val currency: String,
    val confirmedAtMs: Long,
)

fun DetailView.toResponse(): DetailResponse =
    DetailResponse(
        propertyId = property.id.value,
        name = property.name,
        starRating = property.starRating,
        reviewScore = property.reviewScore,
        suppliers = suppliers.map { it.toBody() },
    )

private fun SupplierDetail.toBody(): SupplierBody {
    val sellable = stay.byRateType.values
        .filter { it.state == StockState.AVAILABLE }
        .flatMap { rate -> rate.options.map { it to rate } }
    val rooms = sellable
        .groupBy { (option, _) -> option.roomTypeId.value }
        .toSortedMap()
        .map { (roomTypeId, entries) ->
            RoomBody(
                roomTypeId,
                entries
                    .sortedWith(compareBy({ it.first.totalMinor }, { it.first.optionId.value }))
                    .map { (option, rate) -> option.toBody(rate) },
            )
        }
    return SupplierBody(stay.supplierId.value, stay.available, stay.confirmedAt.toEpochMilli(), refetch.name, rooms)
}

private fun OptionPrice.toBody(rate: RateTypeStay) =
    OptionBody(optionId.value, rateType.value, totalMinor, currency, rate.requestedAt.toEpochMilli())
