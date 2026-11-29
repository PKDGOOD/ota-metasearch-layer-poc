package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.sync.PiggybackQueue
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** 재조회 하나의 끝. [called]는 게이트웨이가 `NoBudget`이 아닌 결과를 돌려줬는지(어댑터까지 갔는지) */
data class RefetchResult(val outcome: RefetchOutcome, val called: Boolean)

/**
 * 공급사 하나를 다시 묻는다(09 문서 3절). 요금 유형마다 호출을 실행기에 내고, 받은 관측을 발행하고,
 * 대상 숙소의 관측이 저장소에 반영될 때까지 확인한다. 요청 스레드는 게이트웨이를 부르지 않는다.
 *
 * 끼워 싣기(09 문서 6절)는 호출의 `propertyIds` 구성에 붙고, 합치기(4절)는 [RefetchFlights]가 [start] 앞에 붙인다. 요청 스레드가 기다리는 상한은 이 클래스가 모른다.
 */
class Refetcher(
    private val gateway: SupplierGateway,
    private val publisher: ObservationPublisher,
    private val store: PriceStore,
    private val props: DetailProperties,
    private val executor: Executor,
    private val piggyback: PiggybackQueue,
    private val meters: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(Refetcher::class.java)

    /**
     * 실행기가 가득 차면 그 호출은 곧바로 FAILED다. 상한에 닿아도 호출은 끝까지 간다.
     * [onNoBudget]은 요금 유형 하나가 `NoBudget`을 받자마자 실행기 스레드에서 불린다(09 문서 3절의 이른 NO_BUDGET). 나머지 호출은 끝까지 간다.
     * [guard]는 호출마다 게이트웨이를 부르기 직전에 실행기 스레드에서 불린다. false면 부르지 않고 FAILED다(임대를 잃은 재조회, 09 문서 4절).
     */
    fun start(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        budgetClass: BudgetClass,
        guard: () -> Boolean = { true },
        onNoBudget: () -> Unit = {},
    ): CompletableFuture<RefetchResult> {
        // 받아들인 호출 중 하나라도 어댑터에 닿았는지. 거절로 곧바로 끝낼 때 called에 쓴다(그 시점까지 닿은 것만 센다)
        val reached = AtomicBoolean(false)
        val extras = Extras { takeExtras(supplierId, propertyId, stay) }
        val calls = mutableListOf<CompletableFuture<RefetchResult>>()
        try {
            gateway.capabilities(supplierId).rateTypes.forEach {
                calls += submit(supplierId, propertyId, stay, it, budgetClass, reached, guard, extras, onNoBudget)
            }
        } catch (e: RejectedExecutionException) {
            // 제출 하나라도 거절되면 기다리지 않고 FAILED다. 이미 받은 호출은 끝까지 가서 관측을 발행한다.
            log.warn("[detail] 재조회 실행기가 가득 참: sid={} propertyId={}", supplierId.value, propertyId.value)
            // 거절된 요금 유형은 수집되지 않았으므로 받아들인 호출이 성공해도 꺼낸 숙소를 모두 되돌린다
            allOf(calls).thenAccept { giveBack(supplierId, stay, extras) }
            return CompletableFuture.completedFuture(RefetchResult(RefetchOutcome.FAILED, called = reached.get()))
        }
        return allOf(calls).thenApply {
            val results = calls.map { it.join() }
            giveBackIfNotAllRefreshed(supplierId, stay, extras, results)
            merge(results)
        }
    }

    private fun allOf(calls: List<CompletableFuture<RefetchResult>>) = CompletableFuture.allOf(*calls.toTypedArray())

    /**
     * 같은 조합에서 마감이 가까운 숙소를 꺼낸다(09 문서 6절). 호출 하나에 한 번이고 요금 유형들이 나눠 쓴다.
     * 묶음 크기가 1이면 대기열을 건드리지 않는다.
     */
    private fun takeExtras(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): List<PropertyId> {
        val count = minOf(gateway.capabilities(supplierId).batchSize - 1, props.piggybackMax)
        if (count <= 0) return emptyList()
        val taken = try {
            piggyback.take(supplierId, stay, count, propertyId).filter { it != propertyId }.distinct().take(count)
        } catch (e: RuntimeException) {
            log.warn("[detail] 끼워 실을 숙소를 꺼내지 못함: sid={} error={}", supplierId.value, e.toString())
            emptyList()
        }
        meters.summary("metasearchlayer_detail_piggyback_items", "sid", supplierId.value).record(taken.size.toDouble())
        return taken
    }

    /** 요금 유형 중 하나라도 `Ok`로 끝나지 않았으면 꺼낸 숙소를 모두 되돌린다. 모두 `Ok`면 다음 일정 계산이 마감을 정한다. */
    private fun giveBackIfNotAllRefreshed(supplierId: SupplierId, stay: StayQuery, extras: Extras, results: List<RefetchResult>) {
        if (results.all { it.outcome == RefetchOutcome.REFRESHED }) return
        giveBack(supplierId, stay, extras)
    }

    private fun giveBack(supplierId: SupplierId, stay: StayQuery, extras: Extras) {
        val taken = extras.takenOrEmpty()
        if (taken.isEmpty()) return
        try {
            piggyback.giveBack(supplierId, stay, taken)
        } catch (e: RuntimeException) {
            log.warn("[detail] 끼워 실은 숙소를 되돌리지 못함: sid={} count={} error={}", supplierId.value, taken.size, e.toString())
        }
    }

    /** 첫 호출이 실행기에서 한 번 꺼내고 나머지 요금 유형이 같은 목록을 쓴다. */
    private class Extras(private val loader: () -> List<PropertyId>) {
        private var taken: List<PropertyId>? = null

        @Synchronized
        fun get(): List<PropertyId> = taken ?: loader().also { taken = it }

        @Synchronized
        fun takenOrEmpty(): List<PropertyId> = taken.orEmpty()
    }

    private fun submit(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        rateType: RateType,
        budgetClass: BudgetClass,
        reached: AtomicBoolean,
        guard: () -> Boolean,
        extras: Extras,
        onNoBudget: () -> Unit,
    ): CompletableFuture<RefetchResult> =
        CompletableFuture.supplyAsync({ call(supplierId, propertyId, stay, rateType, budgetClass, reached, guard, extras, onNoBudget) }, executor)

    private fun call(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        rateType: RateType,
        budgetClass: BudgetClass,
        reached: AtomicBoolean,
        guard: () -> Boolean,
        extras: Extras,
        onNoBudget: () -> Unit,
    ): RefetchResult {
        if (!guard()) return RefetchResult(RefetchOutcome.FAILED, called = false)
        val source = if (budgetClass == BudgetClass.CHECKOUT) ObservationSource.CHECKOUT else ObservationSource.DETAIL
        val request = RateRequest(stay, listOf(propertyId) + extras.get(), rateType, source, Duration.ofMillis(props.fetchTimeoutMs))
        return try {
            val result = gateway.fetchRates(supplierId, request, budgetClass)
            if (result != GatewayResult.NoBudget) reached.set(true)
            when (result) {
                is GatewayResult.Ok -> publishAndReflect(result.value, propertyId)
                GatewayResult.NoBudget -> {
                    onNoBudget()
                    RefetchResult(RefetchOutcome.NO_BUDGET, called = false)
                }
                is GatewayResult.Throttled -> RefetchResult(RefetchOutcome.THROTTLED, called = true)
                is GatewayResult.Failed -> RefetchResult(RefetchOutcome.FAILED, called = true)
            }
        } catch (e: RuntimeException) {
            log.warn("[detail] 재조회 실패: sid={} propertyId={} rateType={} error={}", supplierId.value, propertyId.value, rateType.value, e.toString())
            RefetchResult(RefetchOutcome.FAILED, called = false)
        }
    }

    private fun publishAndReflect(observations: List<Observation>, propertyId: PropertyId): RefetchResult {
        if (observations.isNotEmpty() && !publisher.publish(observations)) {
            log.warn("[detail] 관측 발행 실패: propertyId={}", propertyId.value)
            return RefetchResult(RefetchOutcome.FAILED, called = true)
        }
        val target = observations.filter { it.propertyId == propertyId }
        if (target.isEmpty()) return RefetchResult(RefetchOutcome.FAILED, called = true)
        awaitReflected(target)
        return RefetchResult(RefetchOutcome.REFRESHED, called = true)
    }

    /** 반영 확인은 발행 뒤 상한까지만 한다. 그래도 안 되면 발행은 된 것이므로 그대로 끝낸다(반영기가 늦을 뿐이다). */
    private fun awaitReflected(target: List<Observation>) {
        val deadline = System.nanoTime() + Duration.ofMillis(props.waitCapMs).toNanos()
        while (!target.all(::reflected) && System.nanoTime() < deadline) {
            Thread.sleep(props.reflectPollMs)
        }
    }

    /** 저장소의 그 요금 유형이 발행한 관측과 같거나 더 새롭다 */
    private fun reflected(observation: Observation): Boolean {
        val bySupplier = try {
            store.get(observation.propertyId, observation.stay, listOf(observation.supplierId))
        } catch (e: RuntimeException) {
            return false
        }
        val stored = bySupplier[observation.supplierId]?.byRateType?.get(observation.rateType) ?: return false
        // 저장소는 확인 시각을 밀리초로 담으므로 같은 정밀도로 견준다
        return stored.version > observation.version ||
            (stored.version == observation.version &&
                stored.requestedAt.toEpochMilli() >= observation.requestedAt.toEpochMilli())
    }

    /** 여러 이유가 겹치면 NO_BUDGET, THROTTLED, FAILED 순으로 앞선 것을 적는다. */
    private fun merge(results: List<RefetchResult>): RefetchResult {
        val outcome = PRECEDENCE.firstOrNull { p -> results.any { it.outcome == p } } ?: RefetchOutcome.REFRESHED
        return RefetchResult(outcome, results.any { it.called })
    }

    private companion object {
        val PRECEDENCE = listOf(RefetchOutcome.NO_BUDGET, RefetchOutcome.THROTTLED, RefetchOutcome.FAILED)
    }
}
