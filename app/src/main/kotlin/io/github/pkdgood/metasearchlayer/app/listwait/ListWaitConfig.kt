package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.projector.ProjectorProperties
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class ListWaitConfig {
    /** `metasearchlayer.listwait.enabled=false`여도 빈은 있고, 늘 DISABLED를 돌려준다(06 문서 1.2). */
    @Bean(destroyMethod = "close")
    fun listWait(
        props: ListWaitProperties,
        redis: StringRedisTemplate,
        catalog: Catalog,
        gateway: SupplierGateway,
        publisher: ObservationPublisher,
        store: PriceStore,
        clock: Clock,
        meters: MeterRegistry,
        projector: ProjectorProperties,
    ): ListWait = RedisListWait(
        props, redis, catalog, gateway, publisher, store, clock, meters,
        publishTimeoutMs = projector.publishTimeoutMs,
    )
}
