package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary

/** 컨텍스트를 띄우는 예산 테스트가 쓰는 빈 레지스트리. 어댑터는 이 테스트들에서 불리지 않는다. */
@TestConfiguration(proxyBeanMethods = false)
class FakeAdapterRegistryConfig {
    @Bean
    @Primary
    fun fakeAdapterRegistry(): AdapterRegistry = object : AdapterRegistry {
        override fun adapter(supplierId: SupplierId): SupplierAdapter = throw NoSuchElementException(supplierId.value)

        override fun supplierIds(): List<SupplierId> = emptyList()
    }
}
