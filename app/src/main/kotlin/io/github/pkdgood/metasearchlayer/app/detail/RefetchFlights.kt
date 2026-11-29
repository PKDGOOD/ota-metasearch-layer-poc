package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.slf4j.LoggerFactory
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 재조회 하나를 기다리는 쪽의 손잡이. [joined]는 이 요청이 새로 시작하지 않고 남의 재조회에 합류했는지다.
 * 합류한 요청의 결과는 `called = false`다. 호출을 일으키지 않았기 때문이다(09 문서 8절).
 */
class Flight(val joined: Boolean, private val waiter: (deadlineNanos: Long) -> RefetchResult) {
    fun await(deadlineNanos: Long): RefetchResult = waiter(deadlineNanos)
}

/**
 * 재조회 합치기(09 문서 4절). 같은 (숙소, 공급사, 조합)의 재조회는 한 번이다.
 * 이 인스턴스의 진행 중 표와 Redis `flight:` 키를 함께 쓴다. 키의 소유자가 임대를 연장하며 끝낼 때 결과를 남긴다.
 */
class RefetchFlights(
    private val store: FlightStore,
    private val refetcher: Refetcher,
    private val props: DetailProperties,
    private val clock: Clock,
) : AutoCloseable {
    private val log = LoggerFactory.getLogger(RefetchFlights::class.java)
    private val instanceId = UUID.randomUUID().toString()
    private val inflight = ConcurrentHashMap<String, Running>()
    private val renewer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "detail-flight-renew").apply { isDaemon = true }
    }

    private val closer: ExecutorService = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("detail-flight-finish-", 0).factory())

    /**
     * 이 인스턴스의 진행 중 재조회. [done]은 호출과 발행이 모두 끝난 결과이고, [early]는 요금 유형 하나가 `NoBudget`을 받았을 때
     * 기다리는 요청에 곧바로 돌려줄 "이른 결과"다(09 문서 4절). 둘 중 먼저 끝난 것이 기다리는 쪽의 결과다.
     */
    private class Running(
        val done: CompletableFuture<RefetchResult> = CompletableFuture(),
        val early: CompletableFuture<RefetchResult> = CompletableFuture(),
    )

    /** 이미 진행 중이면 그 재조회에 합류하는 손잡이를, 없으면 null. 새로 시작하지 않는다. */
    fun find(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): Flight? {
        val key = flightKey(propertyId, supplierId, stay)
        inflight[key]?.let { return localJoin(it) }
        val record = try {
            store.read(key)
        } catch (e: RuntimeException) {
            return null
        }
        return when (record?.state) {
            null -> null
            FlightState.RUNNING ->
                // 이른 결과(NO_BUDGET)가 이미 적혀 있으면 다시 읽지 않고 읽은 결과로 돌아온다
                if (record.reason == RefetchOutcome.NO_BUDGET) {
                    Flight(joined = true) { RefetchResult(RefetchOutcome.NO_BUDGET, called = false) }
                } else {
                    remoteJoin(key)
                }
            // 이미 읽은 결과를 들고 간다. 다시 읽다가 TTL이 지나면 본 결과가 FAILED로 바뀐다.
            else -> Flight(joined = true) { resultOf(record) }
        }
    }

    /**
     * 키를 잡아 재조회를 시작한다. 그 사이 남이 잡았으면 합류한다. Redis에 닿지 않으면 FAILED다.
     * 키를 잡은 때 [notAfterNanos](요청의 마감 D', `System.nanoTime` 기준)가 이미 지났으면 요청은 이 재조회를 포기하고 돌아갔다.
     * 호출을 내지 않고 키를 FAILED로 끝낸다(09 문서 3절, 재조회 시작 전에 마감을 넘으면 시작하지 않는다).
     */
    fun start(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        budgetClass: BudgetClass,
        notAfterNanos: Long = Long.MAX_VALUE,
    ): Flight {
        val key = flightKey(propertyId, supplierId, stay)
        val token = "$instanceId-${UUID.randomUUID()}"
        val startedAtMs = clock.millis()
        val acquired = try {
            store.tryStart(key, FlightRecord(FlightState.RUNNING, token, startedAtMs, null, null))
        } catch (e: RuntimeException) {
            log.warn("[detail] flight 키를 잡지 못함: key={} error={}", key, e.toString())
            return Flight(joined = false) { RefetchResult(RefetchOutcome.FAILED, called = false) }
        }
        if (!acquired) return remoteJoin(key)
        if (System.nanoTime() - notAfterNanos > 0) {
            log.warn("[detail] 마감을 넘겨 재조회를 시작하지 않음: key={}", key)
            finish(key, token, startedAtMs, RefetchOutcome.FAILED)
            return Flight(joined = false) { RefetchResult(RefetchOutcome.FAILED, called = false) }
        }

        val running = Running()
        inflight[key] = running
        val renewal = renewer.scheduleAtFixedRate(
            { renew(key, token) }, props.flightLeaseMs / 3, props.flightLeaseMs / 3, TimeUnit.MILLISECONDS,
        )
        // 제출이 거절돼 재조회가 먼저 끝났어도, 이미 받아들인 호출은 끝까지 가서 발행한다
        val ended = AtomicBoolean(false)
        val guard = { ended.get() || renew(key, token) }
        // 요금 유형 하나가 NoBudget이면 기다리는 요청에 곧바로 NO_BUDGET을 돌려주고, 키는 RUNNING인 채로 reason만 바꾼다.
        // 나간 호출은 끝까지 가고 임대도 계속 늘린다. 끝나면 아래에서 FAILED|...|NO_BUDGET으로 바꾼다.
        // 이 인스턴스의 기다리는 요청을 먼저 깨운다. Redis가 느려도 요청이 막히지 않게 키 갱신은 그 뒤에 한다.
        // 다른 인스턴스의 합류자는 키가 늦게 바뀌면 자기 마감에서 TIMED_OUT으로 끝난다.
        val earlySent = AtomicBoolean(false)
        val onNoBudget = {
            if (earlySent.compareAndSet(false, true)) {
                running.early.complete(RefetchResult(RefetchOutcome.NO_BUDGET, called = false))
                renew(key, token, RefetchOutcome.NO_BUDGET)
            }
        }
        // 정리(키 갱신)는 별도 실행기에서 한다. 이미 끝난 future여도 느린 Redis가 요청의 시작 단계 반환을 막지 않게 한다.
        refetcher.start(supplierId, propertyId, stay, budgetClass, guard, onNoBudget).whenCompleteAsync({ result, error ->
            val outcome = result ?: RefetchResult(RefetchOutcome.FAILED, called = true)
            try {
                ended.set(true)
                renewal.cancel(false)
                finish(key, token, startedAtMs, outcome.outcome)
            } finally {
                inflight.remove(key, running)
                running.done.complete(outcome)
            }
            if (error != null) log.warn("[detail] 재조회 비정상 종료: key={} error={}", key, error.toString())
        }, closer)
        return Flight(joined = false) { deadline -> wait(running, deadline, called = true) }
    }

    private fun localJoin(running: Running) =
        Flight(joined = true) { deadline -> wait(running, deadline, called = false).copy(called = false) }

    private fun wait(running: Running, deadlineNanos: Long, called: Boolean): RefetchResult =
        try {
            @Suppress("UNCHECKED_CAST")
            val first = CompletableFuture.anyOf(running.done, running.early) as CompletableFuture<RefetchResult>
            first.get(maxOf(deadlineNanos - System.nanoTime(), 0L), TimeUnit.NANOSECONDS)
        } catch (e: TimeoutException) {
            RefetchResult(RefetchOutcome.TIMED_OUT, called)
        } catch (e: ExecutionException) {
            RefetchResult(RefetchOutcome.FAILED, called = false)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            RefetchResult(RefetchOutcome.FAILED, called = false)
        }

    /** 다른 인스턴스의 재조회를 키로 따라간다. 완료는 저장값이 아니라 소유자가 키에 쓴 결과로 안다. */
    private fun remoteJoin(key: String) = Flight(joined = true) { deadline ->
        var result: RefetchResult? = null
        while (result == null) {
            // 키 읽기도 요청 스레드의 Redis 단계라 마감 D'를 넘지 않는다(09 문서 3절). 넘으면 상한에 닿은 것으로 본다.
            val read = try {
                BoundedCall.run(deadline + TimeUnit.MILLISECONDS.toNanos(props.tailMs) - System.nanoTime()) { store.read(key) }
            } catch (e: RuntimeException) {
                Staged.Done(null)
            }
            val record = (read as? Staged.Done)?.value
            result = when {
                read is Staged.TimedOut -> RefetchResult(RefetchOutcome.TIMED_OUT, called = false)
                record == null -> RefetchResult(RefetchOutcome.FAILED, called = false)
                record.state != FlightState.RUNNING -> resultOf(record)
                // 소유자가 요금 유형 하나의 NoBudget을 알렸다. 나간 다른 호출이 끝나기를 기다리지 않는다(이른 결과).
                record.reason == RefetchOutcome.NO_BUDGET -> RefetchResult(RefetchOutcome.NO_BUDGET, called = false)
                else -> {
                    val remainingMs = (deadline - System.nanoTime()) / 1_000_000
                    if (remainingMs <= 0) {
                        RefetchResult(RefetchOutcome.TIMED_OUT, called = false)
                    } else {
                        sleep(minOf(props.reflectPollMs, remainingMs + 1))
                        null
                    }
                }
            }
        }
        result
    }

    private fun resultOf(record: FlightRecord) =
        if (record.state == FlightState.DONE) {
            RefetchResult(RefetchOutcome.REFRESHED, called = false)
        } else {
            RefetchResult(record.reason ?: RefetchOutcome.FAILED, called = false)
        }

    private fun renew(key: String, token: String, earlyReason: RefetchOutcome? = null): Boolean =
        try {
            store.renew(key, token, earlyReason).also { if (!it) log.warn("[detail] flight 임대를 잃음: key={}", key) }
        } catch (e: RuntimeException) {
            log.warn("[detail] flight 임대 연장 실패: key={} error={}", key, e.toString())
            false
        }

    /** 이미 불렀다면 받은 결과는 발행됐다. 키가 남의 것이면 바꾸지 않는다(store가 거절한다). */
    private fun finish(key: String, token: String, startedAtMs: Long, outcome: RefetchOutcome) {
        val record = if (outcome == RefetchOutcome.REFRESHED) {
            FlightRecord(FlightState.DONE, token, startedAtMs, clock.millis(), null)
        } else {
            FlightRecord(FlightState.FAILED, token, startedAtMs, clock.millis(), failureReason(outcome))
        }
        try {
            store.finish(key, token, record, props.waitCapMs)
        } catch (e: RuntimeException) {
            log.warn("[detail] flight 키를 끝내지 못함: key={} error={}", key, e.toString())
        }
    }

    private fun failureReason(outcome: RefetchOutcome) =
        if (outcome == RefetchOutcome.NO_BUDGET || outcome == RefetchOutcome.THROTTLED) outcome else RefetchOutcome.FAILED

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() {
        renewer.shutdownNow()
        closer.shutdown()
    }
}
