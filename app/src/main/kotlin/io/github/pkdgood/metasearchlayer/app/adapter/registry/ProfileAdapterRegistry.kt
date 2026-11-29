package io.github.pkdgood.metasearchlayer.app.adapter.registry

import io.github.pkdgood.metasearchlayer.app.adapter.a.DialectAAdapter
import io.github.pkdgood.metasearchlayer.app.adapter.a.DialectAConfig
import io.github.pkdgood.metasearchlayer.app.adapter.b.DialectBAdapter
import io.github.pkdgood.metasearchlayer.app.adapter.b.DialectBConfig
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierIdMapping
import io.micrometer.core.instrument.MeterRegistry
import java.time.Clock

/**
 * 프로필의 dialect 값에 맞는 어댑터를 공급사마다 하나씩 만든다. 방언 이름과 어댑터 구현을 잇는 표는 이 클래스에만 있다.
 * 새 방언은 [create]의 when에 한 줄을 더한다.
 */
class ProfileAdapterRegistry(
    profiles: List<SupplierProfile>,
    mapping: SupplierIdMapping,
    clock: Clock,
    meterRegistry: MeterRegistry,
) : AdapterRegistry {
    private val adapters: Map<SupplierId, SupplierAdapter>

    init {
        val duplicated = profiles.groupBy { it.id }.filterValues { it.size > 1 }.keys
        require(duplicated.isEmpty()) { "공급사 ID가 겹침: ${duplicated.map { it.value }}" }
        adapters = profiles.associate { it.id to create(it, mapping, clock, meterRegistry) }
    }

    override fun adapter(supplierId: SupplierId): SupplierAdapter =
        adapters[supplierId] ?: throw NoSuchElementException("등록되지 않은 공급사: ${supplierId.value}")

    override fun supplierIds(): List<SupplierId> = adapters.keys.toList()

    private fun create(profile: SupplierProfile, mapping: SupplierIdMapping, clock: Clock, meters: MeterRegistry): SupplierAdapter =
        when (profile.dialect) {
            "a" -> DialectAAdapter(
                DialectAConfig(
                    profile.id, profile.batchSize, profile.rateTypes, profile.limit,
                    requireNotNull(profile.priceCheckValidity), profile.baseUrl, profile.authKey, requireNotNull(profile.authSecret),
                ),
                mapping, clock, meters,
            )
            "b" -> DialectBAdapter(
                DialectBConfig(
                    profile.id, profile.batchSize, profile.rateTypes, profile.limit,
                    requireNotNull(profile.blockFor), profile.baseUrl, profile.authKey,
                ),
                mapping, clock, meters,
            )
            else -> throw IllegalArgumentException("알 수 없는 방언: ${profile.dialect} (공급사 ${profile.id.value})")
        }
}
