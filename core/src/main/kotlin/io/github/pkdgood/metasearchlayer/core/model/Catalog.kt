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
    /**
     * 속한 하위 지역. 모든 숙소에 하나씩(2단계). 시드 카탈로그는 03 문서의 규칙대로 채운다.
     * 기본값은 지역 전체를 하위 지역 하나로 보는 값으로, 하위 지역을 쓰지 않는 테스트용 가짜를 위한 것이다.
     */
    val subRegionId: SubRegionId = SubRegionId("${regionId.value}-s01"),
)

/** 구현은 core.seed에 있고 메모리에 올려 둔다. 1단계에서 카탈로그는 실행 중에 바뀌지 않는다. */
interface Catalog {
    fun property(id: PropertyId): PropertyInfo?

    /** rank 오름차순 */
    fun propertiesInRegion(regionId: RegionId): List<PropertyInfo>

    fun propertiesOfSupplier(supplierId: SupplierId): List<PropertyId>

    fun regions(): List<RegionId>

    /** 그 지역의 하위 지역. 번호 오름차순(2단계). 숙소가 없는 하위 지역은 없다. */
    fun subRegions(regionId: RegionId): List<SubRegionId> =
        propertiesInRegion(regionId).map { it.subRegionId }.distinct().sortedBy { it.value }
}
