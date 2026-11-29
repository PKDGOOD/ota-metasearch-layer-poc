package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class DetailConfig {
    @Bean
    fun detailService(catalog: Catalog, store: PriceStore, demand: DemandSignals): DetailService =
        DefaultDetailService(catalog, store, demand)

    @Bean
    fun detailAuditor(recorder: AuditRecorder): DetailAuditor = DetailAuditor(recorder)
}
