package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.audit.AuditRecorder
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.sync.ChangeRates
import io.github.pkdgood.metasearchlayer.app.sync.DemandSignals
import io.github.pkdgood.metasearchlayer.app.sync.PiggybackQueue
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Configuration(proxyBeanMethods = false)
class DetailConfig {
    /** 재조회 호출 실행기. 대기열(256)이 차면 그 재조회는 곧바로 FAILED다(09 문서 3절). */
    @Bean(name = [REFETCH_EXECUTOR], destroyMethod = "shutdown")
    fun detailRefetchExecutor(props: DetailProperties): ThreadPoolExecutor {
        val seq = AtomicInteger()
        return ThreadPoolExecutor(
            props.refetchThreads, props.refetchThreads, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(REFETCH_QUEUE_SIZE),
            { r -> Thread(r, "detail-refetch-${seq.incrementAndGet()}").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
    }

    @Bean
    fun flightStore(redis: StringRedisTemplate, props: DetailProperties): FlightStore = RedisFlightStore(redis, props)

    @Bean(destroyMethod = "close")
    fun refetchFlights(
        store: FlightStore,
        gateway: SupplierGateway,
        publisher: ObservationPublisher,
        priceStore: PriceStore,
        piggyback: PiggybackQueue,
        props: DetailProperties,
        clock: Clock,
        meters: MeterRegistry,
        @Qualifier(REFETCH_EXECUTOR) executor: ThreadPoolExecutor,
    ): RefetchFlights =
        RefetchFlights(store, Refetcher(gateway, publisher, priceStore, props, executor, piggyback, meters), props, clock)

    @Bean
    fun clientRefetchCap(redis: StringRedisTemplate, props: DetailProperties, clock: Clock): ClientRefetchCap =
        RedisClientRefetchCap(redis, props, clock)

    @Bean
    fun detailService(
        catalog: Catalog,
        store: PriceStore,
        demand: DemandSignals,
        gateway: SupplierGateway,
        flights: RefetchFlights,
        cap: ClientRefetchCap,
        changeRates: ChangeRates,
        props: DetailProperties,
        clock: Clock,
        meters: MeterRegistry,
    ): DetailService = DefaultDetailService(
        catalog, store, demand, gateway,
        RefetchJudge(changeRates, clock, props),
        flights, cap,
        props, meters,
    )

    @Bean
    fun detailAuditor(recorder: AuditRecorder): DetailAuditor = DetailAuditor(recorder)

    companion object {
        const val REFETCH_EXECUTOR = "detailRefetchExecutor"
        const val REFETCH_QUEUE_SIZE = 256
    }
}
