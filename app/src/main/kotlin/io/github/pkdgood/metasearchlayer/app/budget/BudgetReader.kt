package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/**
 * 예산을 쓰지 않고 읽기만 한다(04 문서 4절, 2단계). 수집 일정(07 문서 3절)이 BACKGROUND 몫을 읽는 데 쓴다.
 * 1단계처럼 다른 모듈이 예산 식을 복사하지 않게 식을 app.budget에만 둔다. 구현은 WP BUD가 넣는다.
 */
interface BudgetReader {
    /** 지금 실효 한도에서 BACKGROUND 칸에 채워지는 속도(초당 토큰). = ratePerSec(effectivePermits) × backgroundShare */
    fun backgroundRatePerSec(supplierId: SupplierId): Double
}
