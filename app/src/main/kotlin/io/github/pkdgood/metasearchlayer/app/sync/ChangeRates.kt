package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 대상별 변경 빈도 추정(07 문서 8절, 2단계). 수집 정책과 상세 재조회 판단(09 문서 2절)이 읽는다. 구현은 WP RATE가 넣는다. */
interface ChangeRates {
    /** 대상의 변경 빈도(초당). 요금 유형을 합친 값이고 항상 0보다 크다. */
    fun perSec(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): Double

    /** 같은 조합의 숙소 여럿. 파이프라인으로 읽어 Redis 왕복은 숙소 수와 무관하게 한 번이다. */
    fun perSecMany(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>): Map<PropertyId, Double>
}
