package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.sync.SeenStays
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 리스트 API가 기대는 인터페이스의 구현은 다른 작업 묶음에서 온다. 그것이 아직 없는 동안에도
 * `@SpringBootTest` 컨텍스트가 뜨도록, 구현 빈이 없을 때만 빈 가짜를 넣는다.
 * 실제 구현이 모두 머지된 뒤에는 필요 없으니 지워도 된다.
 */
@Configuration(proxyBeanMethods = false)
class CatalogTestBeans {
    @Bean
    @ConditionalOnMissingBean
    fun emptyCatalog(): Catalog = FakeCatalog(emptyList())

    @Bean
    @ConditionalOnMissingBean
    fun emptyPriceStore(): PriceStore = FakePriceStore()

    @Bean
    @ConditionalOnMissingBean
    fun noopSeenStays(): SeenStays = RecordingSeenStays()

    @Bean
    @ConditionalOnMissingBean
    fun noopAuditRecorder(): AuditRecorder = RecordingAuditRecorder()
}
