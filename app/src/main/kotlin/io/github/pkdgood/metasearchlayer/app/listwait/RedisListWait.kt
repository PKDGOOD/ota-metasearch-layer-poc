package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 리스트 대기(06 문서 1.2). 채우기는 (지역, 조합)마다 한 번이고 `listwait:` 키가 그 상태를 가진다.
 *
 * 부른 스레드는 게이트웨이를 부르지 않는다. 호출은 [executor]의 작업자가 내보내고,
 * 호출 하나하나는 [callExecutor]의 별도 스레드에서 동시에 나간다.
 */
class RedisListWait(
    private val props: ListWaitProperties,
    private val redis: StringRedisTemplate,
    private val catalog: Catalog,
    private val gateway: SupplierGateway,
    private val publisher: ObservationPublisher,
    private val store: PriceStore,
    private val clock: Clock,
    private val meters: MeterRegistry,
    queueCapacity: Int = QUEUE_CAPACITY,
    /** 발행 쪽 시한(05 문서 3절). 호출 하나의 시한에 더한다. */
    private val publishTimeoutMs: Long = DEFAULT_PUBLISH_TIMEOUT_MS,
) : ListWait, AutoCloseable {
    private val log = LoggerFactory.getLogger(RedisListWait::class.java)
    private val instanceId = UUID.randomUUID().toString()

    private val executor = ThreadPoolExecutor(
        props.threads, props.threads, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(queueCapacity),
        namedDaemon("listwait"),
        ThreadPoolExecutor.AbortPolicy(),
    )
    private val callExecutor: ExecutorService = Executors.newThreadPerTaskExecutor(
        Thread.ofVirtual().name("listwait-call-", 0).factory(),
    )
    private val renewer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(namedDaemon("listwait-renew"))

    /** 이 인스턴스에서 진행 중인 채우기. 같은 인스턴스의 요청은 키를 읽지 않고 이 결과를 함께 기다린다. */
    private val inflight = ConcurrentHashMap<String, CompletableFuture<ListWaitOutcome>>()

    private val waitTimer = Timer.builder("metasearchlayer.list.wait").register(meters)

    private val renewScript = script("lua/listwait_renew.lua")
    private val finishScript = script("lua/listwait_finish.lua")

    override fun await(regionId: RegionId, stay: StayQuery, filter: ListFilter, maxWait: Duration): ListWaitOutcome {
        val started = System.nanoTime()
        val outcome = if (!props.enabled) {
            ListWaitOutcome.DISABLED
        } else {
            try {
                join(regionId, stay, filter, started + maxWait.toNanos())
            } catch (e: Exception) {
                log.warn("[listwait] 대기 실패: region={} stay={} error={}", regionId.value, stay.key, e.toString())
                ListWaitOutcome.FAILED
            }
        }
        meters.counter("metasearchlayer_list_wait_total", "outcome", outcome.name).increment()
        if (outcome != ListWaitOutcome.RECENT && outcome != ListWaitOutcome.DISABLED) {
            waitTimer.record(System.nanoTime() - started, TimeUnit.NANOSECONDS)
        }
        return outcome
    }

    private fun join(regionId: RegionId, stay: StayQuery, filter: ListFilter, deadlineNanos: Long): ListWaitOutcome {
        val key = key(regionId, stay)
        inflight[key]?.let { return waitFor(it, deadlineNanos) }

        val token = "$instanceId-${UUID.randomUUID()}"
        val startedAtMs = clock.millis()
        val acquired = redis.opsForValue()
            .setIfAbsent(key, "RUNNING|$token|$startedAtMs|-|-", Duration.ofMillis(props.leaseMs)) == true
        if (!acquired) {
            val record = read(key) ?: return ListWaitOutcome.FAILED
            return if (record.running) joinRunning(key, deadlineNanos) else ListWaitOutcome.RECENT
        }

        val future = CompletableFuture<ListWaitOutcome>()
        inflight[key] = future
        val lease = Lease(key, token, startedAtMs)
        lease.renewal = renewer.scheduleAtFixedRate(
            { renew(lease) }, props.leaseMs / 3, props.leaseMs / 3, TimeUnit.MILLISECONDS,
        )
        try {
            executor.execute { runFill(lease, regionId, stay, filter, future) }
        } catch (e: RejectedExecutionException) {
            log.warn("[listwait] 실행기 대기열이 가득 찼다: region={} stay={}", regionId.value, stay.key)
            finishFill(lease, ListWaitOutcome.FAILED, future)
        }
        return waitFor(future, deadlineNanos)
    }

    private fun waitFor(future: CompletableFuture<ListWaitOutcome>, deadlineNanos: Long): ListWaitOutcome =
        try {
            future.get(maxOf(deadlineNanos - System.nanoTime(), 0L), TimeUnit.NANOSECONDS)
        } catch (e: TimeoutException) {
            ListWaitOutcome.TIMED_OUT
        } catch (e: ExecutionException) {
            ListWaitOutcome.FAILED
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            ListWaitOutcome.FAILED
        }

    /** 다른 인스턴스가 잡은 키가 끝날 때까지 키를 읽는다. 끝난 키의 outcome을 그대로 돌려준다. */
    private fun joinRunning(key: String, deadlineNanos: Long): ListWaitOutcome {
        while (true) {
            val record = read(key) ?: return ListWaitOutcome.FAILED
            val remainingNanos = deadlineNanos - System.nanoTime()
            // 마감이 지난 뒤에 본 완료는 받아들이지 않는다.
            if (remainingNanos <= 0) return ListWaitOutcome.TIMED_OUT
            if (!record.running) return record.outcome ?: ListWaitOutcome.FAILED
            sleepMs(minOf(props.reflectPollMs, remainingNanos / 1_000_000 + 1))
        }
    }

    // ---- 실행기 쪽 ----

    private fun runFill(lease: Lease, regionId: RegionId, stay: StayQuery, filter: ListFilter, future: CompletableFuture<ListWaitOutcome>) {
        val outcome = try {
            fill(lease, regionId, stay, filter)
        } catch (e: Throwable) {
            log.warn("[listwait] 채우기 실패: region={} stay={} error={}", regionId.value, stay.key, e.toString())
            ListWaitOutcome.FAILED
        }
        finishFill(lease, outcome, future)
    }

    /** 키를 DONE이나 FAILED로 바꾸고 기다리는 요청을 깨운다. 임대를 잃었으면 키를 건드리지 않는다. */
    private fun finishFill(lease: Lease, outcome: ListWaitOutcome, future: CompletableFuture<ListWaitOutcome>) {
        try {
            lease.renewal?.cancel(false)
            if (!lease.lost) {
                val failed = outcome == ListWaitOutcome.NO_BUDGET || outcome == ListWaitOutcome.FAILED
                val state = if (failed) "FAILED" else "DONE"
                val ttl = if (failed) props.retryAfterMs else props.refillAfterMs
                val value = "$state|${lease.token}|${lease.startedAtMs}|${clock.millis()}|${outcome.name}"
                redis.execute(finishScript, listOf(lease.key), lease.token, value, ttl.toString())
            }
        } catch (e: Exception) {
            log.warn("[listwait] 채우기 기록 실패: key={} error={}", lease.key, e.toString())
        } finally {
            inflight.remove(lease.key, future)
            // 임대를 잃은 채우기는 원래 결과가 아니라 FAILED로 돌려준다(06 문서 1.2).
            future.complete(if (lease.lost) ListWaitOutcome.FAILED else outcome)
        }
    }

    private fun renew(lease: Lease) {
        if (lease.lost) return
        try {
            if (redis.execute(renewScript, listOf(lease.key), lease.token, props.leaseMs.toString()) != 1L) {
                lease.lost = true
                log.warn("[listwait] 임대를 잃었다: key={}", lease.key)
            }
        } catch (e: Exception) {
            log.warn("[listwait] 임대 연장 실패: key={} error={}", lease.key, e.toString())
        }
    }

    private fun fill(lease: Lease, regionId: RegionId, stay: StayQuery, filter: ListFilter): ListWaitOutcome {
        // 임대를 잃었는데 아직 공급사를 부르기 전이면 부르지 않는다.
        if (lease.lost) return ListWaitOutcome.FAILED
        val calls = plan(regionId, filter)
        if (calls.isEmpty()) return ListWaitOutcome.FILLED

        val futures = calls.map { call -> CompletableFuture.supplyAsync({ fetch(stay, call) }, callExecutor) }
        // 호출들은 하나의 마감을 나눠 쓴다. 마감이 지나면 남은 호출은 기다리지 않는다(이미 시작한 호출은 끝까지 간다).
        val deadline = System.nanoTime() + Duration.ofMillis(props.fetchTimeoutMs + publishTimeoutMs + props.waitCapMs).toNanos()
        val results = futures.map { f ->
            try {
                f.get(maxOf(deadline - System.nanoTime(), 0L), TimeUnit.NANOSECONDS)
            } catch (e: Exception) {
                CallResult.Failed
            }
        }

        val published = results.filterIsInstance<CallResult.Published>()
        if (published.isEmpty()) {
            return if (results.all { it == CallResult.NoBudget }) ListWaitOutcome.NO_BUDGET else ListWaitOutcome.FAILED
        }
        val reflected = awaitReflected(stay, published.flatMap { it.observations })
        return when {
            !reflected -> ListWaitOutcome.TIMED_OUT
            published.size == results.size -> ListWaitOutcome.FILLED
            else -> ListWaitOutcome.PARTIAL
        }
    }

    /** 공급사마다, 그 공급사가 파는 숙소를 순위순으로 batchSize개까지 요금 유형마다 한 번씩. */
    private fun plan(regionId: RegionId, filter: ListFilter): List<Call> {
        val properties = catalog.propertiesInRegion(regionId).filter { matches(filter, it) }
        val suppliers = properties.flatMap { it.suppliers }.distinct().sortedBy { it.value }
        return suppliers.flatMap { sid ->
            val capabilities = gateway.capabilities(sid)
            val ids = properties.filter { sid in it.suppliers }.take(capabilities.batchSize).map { it.id }
            capabilities.rateTypes.map { Call(sid, it, ids) }
        }
    }

    private fun matches(filter: ListFilter, p: PropertyInfo): Boolean =
        (filter.stars.isEmpty() || p.starRating in filter.stars) &&
            (filter.minReview == null || p.reviewScore >= filter.minReview) &&
            (filter.subRegions.isEmpty() || p.subRegionId in filter.subRegions)

    private fun fetch(stay: StayQuery, call: Call): CallResult {
        val request = RateRequest(stay, call.propertyIds, call.rateType, ObservationSource.SYNC, Duration.ofMillis(props.fetchTimeoutMs))
        return when (val result = gateway.fetchRates(call.supplierId, request, BudgetClass.LIST_WAIT)) {
            is GatewayResult.Ok ->
                if (publisher.publish(result.value)) {
                    CallResult.Published(result.value)
                } else {
                    log.warn("[listwait] 관측 발행 실패: sid={} stay={}", call.supplierId.value, stay.key)
                    CallResult.Failed
                }

            GatewayResult.NoBudget -> CallResult.NoBudget
            is GatewayResult.Throttled -> CallResult.Failed
            is GatewayResult.Failed -> {
                log.warn("[listwait] 호출 실패: sid={} stay={} kind={}", call.supplierId.value, stay.key, result.kind)
                CallResult.Failed
            }
        }
    }

    /** 발행한 관측마다 저장소의 요금 유형 버전이 발행한 버전 이상이 될 때까지 기다린다. [waitCapMs]까지만 본다. */
    private fun awaitReflected(stay: StayQuery, observations: List<Observation>): Boolean {
        val expected = observations.groupBy { it.propertyId }
        if (expected.isEmpty()) return true
        val deadline = System.nanoTime() + Duration.ofMillis(props.waitCapMs).toNanos()
        while (true) {
            val reflected = try {
                isReflected(stay, expected)
            } catch (e: RuntimeException) {
                false
            }
            if (reflected) return true
            val remainingNanos = deadline - System.nanoTime()
            if (remainingNanos <= 0) return false
            sleepMs(minOf(props.reflectPollMs, remainingNanos / 1_000_000 + 1))
        }
    }

    private fun isReflected(stay: StayQuery, expected: Map<PropertyId, List<Observation>>): Boolean {
        val stored = store.getMany(expected.keys.toList(), stay) { catalog.property(it)?.suppliers.orEmpty() }
        return expected.all { (propertyId, observations) ->
            observations.all { o ->
                val version = stored[propertyId]?.get(o.supplierId)?.byRateType?.get(o.rateType)?.version
                version != null && version >= o.version
            }
        }
    }

    // ---- 키 ----

    private fun key(regionId: RegionId, stay: StayQuery) = "listwait:${regionId.value}:${stay.key}"

    private fun read(key: String): KeyRecord? {
        val value = redis.opsForValue().get(key) ?: return null
        val parts = value.split("|")
        if (parts.size < 5) return null
        return KeyRecord(parts[0] == "RUNNING", ListWaitOutcome.entries.firstOrNull { it.name == parts[4] })
    }

    private fun sleepMs(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() {
        renewer.shutdownNow()
        executor.shutdownNow()
        callExecutor.shutdownNow()
    }

    private class Lease(val key: String, val token: String, val startedAtMs: Long) {
        @Volatile
        var lost = false

        @Volatile
        var renewal: ScheduledFuture<*>? = null
    }

    private data class Call(val supplierId: SupplierId, val rateType: RateType, val propertyIds: List<PropertyId>)

    private sealed interface CallResult {
        data class Published(val observations: List<Observation>) : CallResult
        data object NoBudget : CallResult
        data object Failed : CallResult
    }

    private data class KeyRecord(val running: Boolean, val outcome: ListWaitOutcome?)

    private fun namedDaemon(name: String) = ThreadFactory { r -> Thread(r, name).apply { isDaemon = true } }

    companion object {
        const val QUEUE_CAPACITY = 64
        const val DEFAULT_PUBLISH_TIMEOUT_MS = 3000L

        private fun script(path: String) = DefaultRedisScript<Long>().apply {
            setLocation(ClassPathResource(path))
            resultType = Long::class.java
        }
    }
}
