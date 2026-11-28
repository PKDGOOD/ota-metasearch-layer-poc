package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.app.budget.BudgetClient
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class GatewayConfig {
    /** 레지스트리는 처음 쓸 때 찾는다. 레지스트리 빈이 없는 컨텍스트도 뜰 수 있게 한다. */
    @Bean
    fun supplierGateway(
        registry: ObjectProvider<AdapterRegistry>,
        budget: BudgetClient,
        meters: MeterRegistry,
    ): SupplierGateway = DefaultSupplierGateway({ registry.getObject().adapter(it) }, budget, meters)
}
