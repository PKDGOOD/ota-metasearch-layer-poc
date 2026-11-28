package io.github.pkdgood.metasearchlayer.app.config

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.app.adapter.registry.ProfileAdapterRegistry
import io.github.pkdgood.metasearchlayer.app.adapter.registry.SupplierProfile
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedConfig
import io.github.pkdgood.metasearchlayer.core.seed.SupplierSeed
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.dataformat.yaml.YAMLMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock

/**
 * 시드 카탈로그와 공급사 프로필 설정. mock-supplier(`metasearchlayer.mocksupplier.*`)와 같은 값을 줘야
 * 같은 카탈로그가 나온다. 기본값도 mock-supplier와 같게 둔다.
 */
@ConfigurationProperties("metasearchlayer.config")
data class CatalogProperties(
    val seed: Long = 42,
    val properties: Int = 20000,
    /** 없으면 SeedConfig의 기본값(properties / 500) */
    val regions: Int? = null,
    val days: Int = 180,
    val losRuleRatio: Double = 0.2,
    /** 공급사 프로필 yaml이 있는 디렉터리. 없으면 한 단계 위에서 찾는다(모듈 디렉터리에서 테스트를 돌릴 때). */
    val suppliersDir: String = "deploy/suppliers",
)

/**
 * 다른 WP가 만든 구현을 빈으로 잇는다. Catalog와 SupplierIdMapping은 같은 SeedCatalog 하나가 맡는다.
 * 원래 WP H(조립)의 일이지만, 이 빈들에 기대는 WP를 머지하려고 앞당겼다.
 */
@Configuration(proxyBeanMethods = false)
class SeedCatalogConfig {
    @Bean
    fun supplierProfiles(props: CatalogProperties): List<SupplierProfile> = SupplierProfile.loadAll(profileDir(props.suppliersDir))

    @Bean
    fun seedCatalog(props: CatalogProperties): SeedCatalog {
        val base = SeedConfig(
            seed = props.seed,
            properties = props.properties,
            suppliers = supplierShares(profileDir(props.suppliersDir)),
            days = props.days,
            losRuleRatio = props.losRuleRatio,
        )
        return SeedCatalog(props.regions?.let { base.copy(regions = it) } ?: base)
    }

    @Bean
    fun adapterRegistry(profiles: List<SupplierProfile>, catalog: SeedCatalog, clock: Clock, meterRegistry: MeterRegistry): AdapterRegistry =
        ProfileAdapterRegistry(profiles, catalog, clock, meterRegistry)

    companion object {
        private val yaml = YAMLMapper()

        internal fun profileDir(dir: String): Path {
            val path = Path.of(dir)
            return if (Files.isDirectory(path)) path else Path.of("..").resolve(dir)
        }

        /** 프로필의 share는 어댑터가 아니라 시드가 쓰는 값이라(03 문서 3절) 여기서 따로 읽는다. 파일 이름 순. */
        internal fun supplierShares(dir: Path): List<SupplierSeed> =
            Files.list(dir).use { files ->
                files.filter { it.toString().endsWith(".yaml") }.sorted().map { file ->
                    val root = yaml.readTree(Files.readString(file))
                    val id = requireNotNull(root.get("id")) { "id가 없음: $file" }.stringValue()
                    val share = requireNotNull(root.get("share")) { "share가 없음: $file" }.doubleValue()
                    SupplierSeed(SupplierId(id), share)
                }.toList()
            }
    }
}
