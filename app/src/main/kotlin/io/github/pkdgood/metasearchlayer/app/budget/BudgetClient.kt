package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import java.time.Instant

/** 공급사 호출 예산의 임대 클라이언트(04 문서 4절). */
interface BudgetClient {
    /** 호출 한 번의 허가를 얻는다. 얻으면 true. 기다리거나 다시 시도하지 않는다. */
    fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean

    /**
     * 공급사가 한도 초과나 차단을 알렸다. 이 인스턴스의 임대를 버리고 예산에 기록한다. 예외를 밖으로 던지지 않는다(04 문서 4절, 2단계).
     * 구현은 WP BUD가 넣는다. 그 전에는 부르는 곳이 없고, 불리면 조용히 넘어가지 않도록 예외를 던진다.
     */
    fun report(supplierId: SupplierId, signal: LimitSignal) {
        throw UnsupportedOperationException("BudgetClient.report는 2단계 WP BUD에서 구현한다")
    }
}

/** 공급사가 알린 한도 신호(04 문서 4절, 2단계). */
sealed interface LimitSignal {
    data object Throttled : LimitSignal

    /** until은 어댑터의 Blocked.until 그대로. 모르면 null */
    data class Blocked(val until: Instant?) : LimitSignal
}
