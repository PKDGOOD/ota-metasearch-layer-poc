package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.listwait.ListFilter
import io.github.pkdgood.metasearchlayer.app.store.PriceStore
import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.http.HttpStatus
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
class ListService(
    private val catalog: Catalog,
    private val priceStore: PriceStore,
) {
    /**
     * [afterRank]가 있으면 그 순위 다음 숙소부터 본다. 20개가 찰 때까지 살펴본다.
     * [filter]는 저장소를 읽기 전에 카탈로그 값으로 숙소를 거른다(06 문서 1.1). 커서는 걸러진 목록에서의 순위다.
     */
    fun list(regionId: RegionId, stay: StayQuery, afterRank: Int?, filter: ListFilter = ListFilter.NONE): ListPage {
        val all = catalog.propertiesInRegion(regionId).filter { matches(filter, it) }
        val remaining = if (afterRank == null) all else all.dropWhile { it.rank <= afterRank }

        val items = mutableListOf<ListedProperty>()
        var scanned = 0
        var last: PropertyInfo? = null
        for (chunk in remaining.chunked(CHUNK_SIZE)) {
            val stays = readChunk(chunk, stay)
            for (property in chunk) {
                scanned++
                last = property
                pick(property, stays[property.id].orEmpty())?.let(items::add)
                if (items.size == PAGE_SIZE) break
            }
            if (items.size == PAGE_SIZE) break
        }
        // 커서는 마지막으로 살펴본 숙소의 순위다. 마지막으로 실은 숙소가 아니다.
        val reachedEnd = last == null || last === all.last()
        return ListPage(items, if (reachedEnd) null else Cursor.encode(last.rank), scanned)
    }

    private fun matches(filter: ListFilter, p: PropertyInfo): Boolean =
        (filter.stars.isEmpty() || p.starRating in filter.stars) &&
            (filter.minReview == null || p.reviewScore >= filter.minReview) &&
            (filter.subRegions.isEmpty() || p.subRegionId in filter.subRegions)

    /** 그 조합에서 리스트에 실릴 수 있는 지역의 숙소 전부. 대조용 기록의 커버리지 표본에 쓴다. */
    fun listable(regionId: RegionId, stay: StayQuery): List<PropertyId> =
        catalog.propertiesInRegion(regionId).chunked(CHUNK_SIZE).flatMap { chunk ->
            val stays = readChunk(chunk, stay)
            chunk.filter { pick(it, stays[it.id].orEmpty()) != null }.map { it.id }
        }

    private fun readChunk(chunk: List<PropertyInfo>, stay: StayQuery): Map<PropertyId, Map<SupplierId, SupplierStay>> {
        val suppliers = chunk.associate { it.id to it.suppliers }
        return try {
            priceStore.getMany(chunk.map { it.id }, stay) { suppliers.getValue(it) }
        } catch (e: RuntimeException) {
            throw ListApiException(HttpStatus.SERVICE_UNAVAILABLE, "STORE_UNAVAILABLE", "가격 저장소에 닿지 않는다")
        }
    }

    /** 팔 수 있는 옵션 중 가장 싼 것. 금액이 같으면 supplierId가 사전순으로 앞선 것. 없으면 null. */
    private fun pick(property: PropertyInfo, stays: Map<SupplierId, SupplierStay>): ListedProperty? =
        stays.values
            .mapNotNull { s -> s.cheapest?.let { s to it } }
            .minWithOrNull(compareBy({ it.second.totalMinor }, { it.first.supplierId.value }))
            ?.let { (s, option) -> ListedProperty(property, s.supplierId, option, s.confirmedAt) }

    companion object {
        const val PAGE_SIZE = 20
        const val CHUNK_SIZE = 60
    }
}
