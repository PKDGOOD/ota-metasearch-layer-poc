package io.github.pkdgood.metasearchlayer.core.supplier

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 서비스 쪽 ID와 공급사 쪽 ID를 바꾸는 표. 구현은 core.seed에 있다(03 문서). 바꾸지 못하면 null. */
interface SupplierIdMapping {
    fun toSupplier(supplierId: SupplierId, propertyId: PropertyId): String?

    fun toService(supplierId: SupplierId, supplierPropertyId: String): PropertyId?

    fun toSupplierOption(supplierId: SupplierId, optionId: OptionId): SupplierOptionRef?

    fun toServiceOption(supplierId: SupplierId, ref: SupplierOptionRef): Pair<RoomTypeId, OptionId>?
}

/** 공급사 쪽 옵션 참조. 공급사 쪽 ID는 어댑터 밖으로 나오지 않는다. */
data class SupplierOptionRef(val propertyId: String, val roomId: String, val rateId: String)
