package io.github.pkdgood.metasearchlayer.app.partner

import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Configuration(proxyBeanMethods = false)
class PartnerConfig {
    /** 저장소 읽기를 시한 안에 기다리려고 요청 스레드 밖에서 읽는다. 가득 차면 거절하고, 서비스는 시한 초과로 답한다. */
    @Bean(name = ["partnerReadExecutor"], destroyMethod = "shutdown")
    fun partnerReadExecutor(): ThreadPoolExecutor =
        ThreadPoolExecutor(
            8, 32, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(64),
            { r -> Thread(r, "partner-read").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )

    @Bean
    fun partnerService(
        catalog: Catalog,
        priceStore: PriceStore,
        partnerReadExecutor: Executor,
        props: PartnerProperties,
        meters: MeterRegistry,
    ): PartnerService = PartnerService(catalog, priceStore, partnerReadExecutor, props, meters)

    @Bean
    fun partnerBrowseMarkerFilter(): PartnerBrowseMarkerFilter = PartnerBrowseMarkerFilter()
}
