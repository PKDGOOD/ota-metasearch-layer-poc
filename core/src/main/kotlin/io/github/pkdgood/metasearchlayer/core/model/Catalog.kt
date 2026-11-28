package io.github.pkdgood.metasearchlayer.core.model

data class PropertyInfo(
    val id: PropertyId,
    val name: String,
    val regionId: RegionId,
    /** 1..5 */
    val starRating: Int,
    /** 0.0..5.0 */
    val reviewScore: Double,
    /** 지역 안 추천 순위. 0이 가장 앞. 지역 안에서 유일 */
    val rank: Int,
    /** 이 숙소를 파는 공급사 */
    val suppliers: List<SupplierId>,
)

/** 구현은 core.seed에 있고 메모리에 올려 둔다. 1단계에서 카탈로그는 실행 중에 바뀌지 않는다. */
interface Catalog {
    fun property(id: PropertyId): PropertyInfo?

    /** rank 오름차순 */
    fun propertiesInRegion(regionId: RegionId): List<PropertyInfo>

    fun propertiesOfSupplier(supplierId: SupplierId): List<PropertyId>

    fun regions(): List<RegionId>
}
