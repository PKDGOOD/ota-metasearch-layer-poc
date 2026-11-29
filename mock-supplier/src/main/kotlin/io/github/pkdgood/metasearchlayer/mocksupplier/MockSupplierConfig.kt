package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedConfig
import io.github.pkdgood.metasearchlayer.core.seed.SeedPricing
import io.github.pkdgood.metasearchlayer.core.seed.SupplierSeed
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.ChangingUnitValues
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.PriceEngine
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.SalesWindow
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.ProfileLoader
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.SupplierProfile
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.util.concurrent.ThreadLocalRandom
import java.util.random.RandomGenerator

/** 접두사 `metasearchlayer.mocksupplier`. 시드 설정은 `app`과 같은 값을 써야 같은 카탈로그가 나온다. */
@ConfigurationProperties("metasearchlayer.mocksupplier")
data class MockSupplierProperties(
    val seed: Long = 42,
    val properties: Int = 20000,
    val regions: Int? = null,
    val days: Int = 180,
    val losRuleRatio: Double = 0.2,
    /** 공급사 프로필 yaml이 있는 디렉터리 */
    val suppliersDir: String = "deploy/suppliers",
    /** 변경 빈도의 인기 편중. 0이면 숙소와 무관하게 같다 */
    val changeSkew: Double = 1.0,
)

@Configuration
@EnableConfigurationProperties(MockSupplierProperties::class)
class MockSupplierConfig {
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun supplierProfiles(props: MockSupplierProperties): List<SupplierProfile> = ProfileLoader.loadDirectory(props.suppliersDir)

    @Bean
    fun supplierRuntimes(profiles: List<SupplierProfile>) = SupplierRuntimes(profiles)

    @Bean
    fun randomGenerator(): RandomGenerator = ThreadLocalRandomGenerator

    @Bean
    fun seedCatalog(props: MockSupplierProperties, profiles: List<SupplierProfile>): SeedCatalog {
        val suppliers = profiles.map { SupplierSeed(SupplierId(it.id), it.share) }
        val base = SeedConfig(
            seed = props.seed, properties = props.properties, suppliers = suppliers.ifEmpty { listOf(SupplierSeed(SupplierId("S1"), 1.0)) },
            days = props.days, losRuleRatio = props.losRuleRatio,
        )
        return SeedCatalog(props.regions?.let { base.copy(regions = it) } ?: base)
    }

    @Bean
    fun seedPricing(catalog: SeedCatalog) = SeedPricing(catalog)

    @Bean
    fun changingUnitValues(
        props: MockSupplierProperties,
        catalog: SeedCatalog,
        pricing: SeedPricing,
        profiles: List<SupplierProfile>,
        clock: Clock,
    ) = ChangingUnitValues(catalog, pricing, profiles.associate { SupplierId(it.id) to it.changeRatePerHour }, props.changeSkew, clock.millis())

    @Bean
    fun salesWindow(props: MockSupplierProperties) = SalesWindow(props.days)

    @Bean
    fun priceEngine(catalog: SeedCatalog, pricing: SeedPricing, units: ChangingUnitValues) = PriceEngine(catalog, pricing, units)
}

/** 스레드마다 따로 난수를 뽑아 여러 요청 스레드가 함께 써도 된다. */
private object ThreadLocalRandomGenerator : RandomGenerator {
    override fun nextLong(): Long = ThreadLocalRandom.current().nextLong()

    override fun nextDouble(): Double = ThreadLocalRandom.current().nextDouble()

    override fun nextGaussian(): Double = ThreadLocalRandom.current().nextGaussian()
}
