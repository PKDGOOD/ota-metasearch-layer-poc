package io.github.pkdgood.metasearchlayer.app.sync.demand

import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.app.sync.SeenStays
import io.github.pkdgood.metasearchlayer.app.sync.SyncProperties
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class DemandConfig {
    @Bean
    fun demandSignals(
        props: DemandProperties,
        redis: StringRedisTemplate,
        clock: Clock,
        seen: SeenStays,
        catalog: Catalog,
        meters: MeterRegistry,
        sync: SyncProperties,
    ): DemandSignals = RedisDemandSignals(props, redis, clock, seen, catalog, meters, sync.seenTtlMs)
}
