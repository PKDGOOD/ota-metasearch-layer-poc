package io.github.pkdgood.metasearchlayer.app.adapter

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierIdMapping
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef

/**
 * 테스트용 ID 표. 실제 구현(SeedCatalog)은 core.seed에 있고 이 WP에서는 쓰지 않는다.
 * 숙소 p000001 <-> s1-h-1001, p000002 <-> s1-h-1002. 객실 -rNN <-> rmNN, 옵션 -oNN <-> rtNN.
 */
class FakeSupplierIdMapping : SupplierIdMapping {
    private val hotels = mapOf("p000001" to "s1-h-1001", "p000002" to "s1-h-1002")
    private val services = hotels.entries.associate { (k, v) -> v to k }

    override fun toSupplier(supplierId: SupplierId, propertyId: PropertyId): String? = hotels[propertyId.value]

    override fun toService(supplierId: SupplierId, supplierPropertyId: String): PropertyId? =
        services[supplierPropertyId]?.let(::PropertyId)

    override fun toSupplierOption(supplierId: SupplierId, optionId: OptionId): SupplierOptionRef? {
        val m = OPTION.matchEntire(optionId.value) ?: return null
        val hotel = hotels[m.groupValues[1]] ?: return null
        return SupplierOptionRef(hotel, "rm${m.groupValues[2]}", "rt${m.groupValues[3]}")
    }

    override fun toServiceOption(supplierId: SupplierId, ref: SupplierOptionRef): Pair<RoomTypeId, OptionId>? {
        val property = services[ref.propertyId] ?: return null
        if (!ref.roomId.startsWith("rm") || !ref.rateId.startsWith("rt")) return null
        val room = ref.roomId.removePrefix("rm")
        val rate = ref.rateId.removePrefix("rt")
        return RoomTypeId("$property-r$room") to OptionId("$property-r$room-o$rate")
    }

    private companion object {
        val OPTION = Regex("(p\\d{6})-r(\\d{2})-o(\\d{2})")
    }
}
