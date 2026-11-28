package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate

@Configuration(proxyBeanMethods = false)
class BudgetConfig {
    @Bean
    fun budgetAcquirer(redis: StringRedisTemplate): BudgetAcquirer = RedisBudgetAcquirer(redis)

    /** 한도는 호출 때 어댑터의 능력 선언에서 읽는다. */
    @Bean
    fun budgetClient(
        acquirer: BudgetAcquirer,
        registry: AdapterRegistry,
        properties: BudgetProperties,
        meters: MeterRegistry,
    ): BudgetClient = LeasingBudgetClient(
        acquirer = acquirer,
        paramsOf = { sid ->
            val limit = registry.adapter(sid).capabilities.limit
            require(limit is LimitSpec.Rate) { "1단계는 rate 종류 한도만 지원한다: $sid" }
            BudgetParams.from(limit, properties.checkoutFloorOf(sid))
        },
        leaseTtlMs = properties.leaseTtlMs,
        meters = meters,
    )
}
