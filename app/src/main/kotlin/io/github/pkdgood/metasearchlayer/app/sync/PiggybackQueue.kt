package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 상세 재조회가 같은 조합의 숙소를 끼워 실을 때 수집 대기열을 쓰는 창구(09 문서 4절, 2단계). 구현은 WP POLICY가 넣는다. */
interface PiggybackQueue {
    /**
     * 조합의 수집 대기열에서 마감이 이른 숙소를 count개까지 꺼낸다. 꺼낸 것에 exclude가 섞여 있으면
     * 그것은 돌려주지 않고 버린다(어차피 이번 호출에 실린다). 대기열이 없으면 빈 목록.
     */
    fun take(supplierId: SupplierId, stay: StayQuery, count: Int, exclude: PropertyId): List<PropertyId>

    /** take로 꺼낸 숙소를 07 문서 4절의 "되돌리기"와 같이 다시 넣는다. */
    fun giveBack(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>)
}
