package io.github.pkdgood.metasearchlayer.app.catalog

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Configuration(proxyBeanMethods = false)
class CatalogConfig {
    /** 커버리지 표본은 응답 경로 밖에서 만든다. 밀리면 그 표본을 버린다. */
    @Bean(name = [ListAuditor.COVERAGE_EXECUTOR], destroyMethod = "shutdown")
    fun catalogCoverageExecutor(): ThreadPoolExecutor =
        ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16),
            { r -> Thread(r, "catalog-coverage").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardPolicy(),
        )
}
