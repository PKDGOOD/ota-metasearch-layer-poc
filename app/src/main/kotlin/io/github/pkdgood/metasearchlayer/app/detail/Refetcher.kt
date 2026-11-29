package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.projector.ObservationPublisher
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.ObservationSource
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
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
 * 합치기와 끼워 싣기(09 문서 4, 6절)는 [start] 앞뒤에 붙인다. 요청 스레드가 기다리는 상한은 이 클래스가 모른다.
 */
class Refetcher(
    private val gateway: SupplierGateway,
    private val publisher: ObservationPublisher,
    private val store: PriceStore,
    private val props: DetailProperties,
    private val executor: Executor,
) {
    private val log = LoggerFactory.getLogger(Refetcher::class.java)

    /**
     * 실행기가 가득 차면 그 호출은 곧바로 FAILED다. 상한에 닿아도 호출은 끝까지 간다.
     * [guard]는 호출마다 게이트웨이를 부르기 직전에 실행기 스레드에서 불린다. false면 부르지 않고 FAILED다(임대를 잃은 재조회, 09 문서 4절).
     */
    fun start(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        budgetClass: BudgetClass,
        guard: () -> Boolean = { true },
    ): CompletableFuture<RefetchResult> {
        // 받아들인 호출 중 하나라도 어댑터에 닿았는지. 거절로 곧바로 끝낼 때 called에 쓴다(그 시점까지 닿은 것만 센다)
        val reached = AtomicBoolean(false)
        val calls = try {
            gateway.capabilities(supplierId).rateTypes.map { submit(supplierId, propertyId, stay, it, budgetClass, reached, guard) }
        } catch (e: RejectedExecutionException) {
            // 제출 하나라도 거절되면 기다리지 않고 FAILED다. 이미 받은 호출은 끝까지 가서 관측을 발행한다.
            log.warn("[detail] 재조회 실행기가 가득 참: sid={} propertyId={}", supplierId.value, propertyId.value)
            return CompletableFuture.completedFuture(RefetchResult(RefetchOutcome.FAILED, called = reached.get()))
        }
        return CompletableFuture.allOf(*calls.toTypedArray()).thenApply { merge(calls.map { it.join() }) }
    }

    private fun submit(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        rateType: RateType,
        budgetClass: BudgetClass,
        reached: AtomicBoolean,
        guard: () -> Boolean,
    ): CompletableFuture<RefetchResult> =
        CompletableFuture.supplyAsync({ call(supplierId, propertyId, stay, rateType, budgetClass, reached, guard) }, executor)

    private fun call(
        supplierId: SupplierId,
        propertyId: PropertyId,
        stay: StayQuery,
        rateType: RateType,
        budgetClass: BudgetClass,
        reached: AtomicBoolean,
        guard: () -> Boolean,
    ): RefetchResult {
        if (!guard()) return RefetchResult(RefetchOutcome.FAILED, called = false)
        val source = if (budgetClass == BudgetClass.CHECKOUT) ObservationSource.CHECKOUT else ObservationSource.DETAIL
        val request = RateRequest(stay, listOf(propertyId), rateType, source, Duration.ofMillis(props.fetchTimeoutMs))
        return try {
            val result = gateway.fetchRates(supplierId, request, budgetClass)
            if (result != GatewayResult.NoBudget) reached.set(true)
            when (result) {
                is GatewayResult.Ok -> publishAndReflect(result.value, propertyId)
                GatewayResult.NoBudget -> RefetchResult(RefetchOutcome.NO_BUDGET, called = false)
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
