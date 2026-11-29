package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.app.budget.BudgetClient
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class GatewayConfig {
    @Bean
    fun supplierGateway(
        registry: AdapterRegistry,
        budget: BudgetClient,
        meters: MeterRegistry,
        bulkhead: BulkheadProperties,
    ): SupplierGateway = DefaultSupplierGateway({ registry.adapter(it) }, budget, meters, registry.supplierIds(), bulkhead)
}
