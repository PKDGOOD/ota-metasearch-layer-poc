package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 공급사 호출 예산의 임대 클라이언트(04 문서 4절). */
interface BudgetClient {
    /** 호출 한 번의 허가를 얻는다. 얻으면 true. 기다리거나 다시 시도하지 않는다. */
    fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean
}
