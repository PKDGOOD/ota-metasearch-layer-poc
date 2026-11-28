package io.github.pkdgood.metasearchlayer.app.adapter.registry

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter

/** 공급사 프로필의 dialect 값에 맞는 어댑터를 공급사마다 하나씩 둔다(02 문서). */
interface AdapterRegistry {
    /** 없으면 NoSuchElementException */
    fun adapter(supplierId: SupplierId): SupplierAdapter

    fun supplierIds(): List<SupplierId>
}
