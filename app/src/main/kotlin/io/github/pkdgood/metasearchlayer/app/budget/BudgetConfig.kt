package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock

/** 공급사의 능력 선언과 설정에서 예산 설정값을 만든다. 한도는 부를 때 어댑터에서 읽는다. */
class BudgetParamsResolver(private val registry: AdapterRegistry, private val properties: BudgetProperties) {
    fun paramsOf(supplierId: SupplierId): BudgetParams {
        val capabilities = registry.adapter(supplierId).capabilities
        val limit = capabilities.limit
        require(limit is LimitSpec.Rate) { "2단계는 rate 종류 한도만 지원한다: $supplierId" }
        return BudgetParams.from(limit, properties.checkoutFloorOf(supplierId), properties.share.detail, properties.share.listWait, properties.adaptParams(), capabilities.rateTypes.size)
    }
}

/** 기동 때 공급사마다 설정을 검증하고(04 문서 1절), 몫이 있는데 칸이 0인 등급이 있으면 경고를 한 번 남긴다. */
class BudgetStartupCheck(private val registry: AdapterRegistry, private val resolver: BudgetParamsResolver) :
    SmartInitializingSingleton {
    override fun afterSingletonsInstantiated() {
        registry.supplierIds().forEach { sid ->
            val params = resolver.paramsOf(sid)
            val empty = params.classesWithoutCap()
            if (empty.isNotEmpty()) {
                log.warn("[budget] 몫이 있는데 칸이 0인 등급: sid={} classes={} burst={} rateTypes={}", sid.value, empty, params.burst(), params.rateTypes)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(BudgetStartupCheck::class.java)
    }
}

@Configuration(proxyBeanMethods = false)
class BudgetConfig {
    @Bean
    fun budgetAcquirer(redis: StringRedisTemplate): BudgetAcquirer = RedisBudgetAcquirer(redis)

    @Bean
    fun budgetReporter(redis: StringRedisTemplate): BudgetReporter = RedisBudgetReporter(redis)

    @Bean
    fun budgetReader(redis: StringRedisTemplate, resolver: BudgetParamsResolver, clock: Clock): BudgetReader =
        RedisBudgetReader(redis, resolver::paramsOf, clock)

    @Bean
    fun budgetParamsResolver(registry: AdapterRegistry, properties: BudgetProperties) =
        BudgetParamsResolver(registry, properties)

    @Bean
    fun budgetStartupCheck(registry: AdapterRegistry, resolver: BudgetParamsResolver) =
        BudgetStartupCheck(registry, resolver)

    @Bean
    fun budgetClient(
        acquirer: BudgetAcquirer,
        reporter: BudgetReporter,
        resolver: BudgetParamsResolver,
        properties: BudgetProperties,
        meters: MeterRegistry,
    ): BudgetClient = LeasingBudgetClient(
        acquirer = acquirer,
        reporter = reporter,
        paramsOf = resolver::paramsOf,
        leaseTtlMs = properties.leaseTtlMs,
        meters = meters,
    )
}
