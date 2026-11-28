package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery

/** 한 번이라도 조회된 (지역, 조합)의 기록. 수집 대상을 정한다(07 문서 1절). */
interface SeenStays {
    /** 리스트 API가 조회마다 부른다. 실패해도 예외를 던지지 않는다. */
    fun touch(regionId: RegionId, stay: StayQuery)

    fun all(): List<Pair<RegionId, StayQuery>>
}
