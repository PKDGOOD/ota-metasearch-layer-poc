package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SubRegionId
import java.time.Duration

/**
 * 리스트 대기(06 문서 1.2, 2단계). 리스트가 부를 수 있는 유일한 공급사 쪽 기능이다.
 * 부른 스레드에서 게이트웨이를 부르지 않는다. 구현은 WP LIST가 넣는다.
 */
interface ListWait {
    /**
     * (지역, 조합)의 채우기를 시작하거나 진행 중인 것에 합류하고, 끝나거나 maxWait가 지나면 돌아온다.
     * 최근에 끝난 채우기 기록(DONE, FAILED)이 있으면 기다리지 않고 바로 RECENT를 돌려준다. 진행 중(RUNNING)이면 합류한다.
     * filter는 1.1의 필터. 채울 숙소를 고르는 데만 쓴다.
     */
    fun await(regionId: RegionId, stay: StayQuery, filter: ListFilter, maxWait: Duration): ListWaitOutcome
}

enum class ListWaitOutcome { FILLED, PARTIAL, TIMED_OUT, NO_BUDGET, FAILED, RECENT, DISABLED }

/** 리스트 필터(06 문서 1.1). 비어 있으면 필터 없음. */
data class ListFilter(
    val stars: Set<Int> = emptySet(),
    val minReview: Double? = null,
    val subRegions: Set<SubRegionId> = emptySet(),
) {
    val isEmpty: Boolean get() = stars.isEmpty() && minReview == null && subRegions.isEmpty()

    companion object {
        val NONE = ListFilter()
    }
}
