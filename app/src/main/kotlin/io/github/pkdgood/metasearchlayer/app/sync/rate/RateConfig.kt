package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.sync.ChangeRates
import io.github.pkdgood.metasearchlayer.app.sync.SyncProperties
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.kafka.core.ConsumerFactory
import java.time.Clock
import java.time.Duration

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateProperties::class)
class RateConfig {
    @Bean
    fun rateStats(
        redis: StringRedisTemplate,
        clock: Clock,
        props: RateProperties,
        sync: SyncProperties,
    ): RateStats = RedisRateStats(redis, clock, props.maxIntervals, Duration.ofMillis(sync.seenTtlMs))

    @Bean
    fun rateEstimator(
        consumerFactory: ConsumerFactory<String, String>,
        stats: RateStats,
        meters: MeterRegistry,
    ): RateEstimator = RateEstimator(consumerFactory, stats, meters)

    @Bean
    fun changeRates(redis: StringRedisTemplate, props: RateProperties, gateway: SupplierGateway): ChangeRates =
        RedisChangeRates(redis, RateMath(props.initialPerHour, props.priorIntervals)) { gateway.capabilities(it).rateTypes.size }
}
