package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery

enum class DemandChannel { LIST, DETAIL, PARTNER }

/** 수요 신호(07 문서 7절, 2단계). 리스트, 상세, 서버 간 조회가 부른다. 구현은 WP DEM이 넣는다. */
interface DemandSignals {
    /**
     * 요청 하나에 한 번 부른다. 실패해도 예외를 던지지 않고, 요청 처리를 기다리게 하지 않는다.
     * regionId: 리스트는 조회한 지역. 상세와 서버 간 조회는 null(숙소의 지역을 카탈로그에서 찾는다).
     * propertyIds: 리스트는 응답에 실은 숙소, 상세는 그 숙소 하나, 서버 간 조회는 요청한 숙소.
     */
    fun record(clientId: String, channel: DemandChannel, stay: StayQuery, regionId: RegionId?, propertyIds: List<PropertyId>)

    /** 조합 하나의 수요를 지금 시각으로 감쇠해 돌려준다. 일정 계산이 쓴다. */
    fun read(stay: StayQuery): StayDemand
}

data class StayDemand(
    val byProperty: Map<PropertyId, Double>,
    val byRegion: Map<RegionId, Double>,
)
