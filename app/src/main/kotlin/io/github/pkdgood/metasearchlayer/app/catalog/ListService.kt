package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.stereotype.Service
import java.time.Instant

/** 리스트에 실린 숙소 하나와 그 숙소의 가장 싼 옵션. */
data class ListedProperty(
    val property: PropertyInfo,
    val supplierId: SupplierId,
    val option: OptionPrice,
    val confirmedAt: Instant,
)

data class ListPage(
    val items: List<ListedProperty>,
    val nextCursor: String?,
    /** 이 요청이 살펴본 숙소 수 */
    val scanned: Int,
)

/** 리스트(추천순) 처리(06 문서 1절). 저장소만 읽고 공급사를 부르지 않는다. */
@Service
class ListService {
    fun list(regionId: RegionId, stay: StayQuery): ListPage = ListPage(emptyList(), null, 0)
}
