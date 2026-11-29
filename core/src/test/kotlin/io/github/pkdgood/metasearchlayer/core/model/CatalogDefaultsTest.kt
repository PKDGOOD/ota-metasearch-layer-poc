package io.github.pkdgood.metasearchlayer.core.model

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CatalogDefaultsTest {
    private fun property(n: Int, sub: String?) = PropertyInfo(
        id = PropertyId("p%06d".format(n)), name = "p$n", regionId = RegionId("rg001"),
        starRating = 3, reviewScore = 4.0, rank = n, suppliers = listOf(SupplierId("S1")),
    ).let { if (sub == null) it else it.copy(subRegionId = SubRegionId(sub)) }

    private class ListCatalog(private val items: List<PropertyInfo>) : Catalog {
        override fun property(id: PropertyId) = items.find { it.id == id }
        override fun propertiesInRegion(regionId: RegionId) = items.filter { it.regionId == regionId }
        override fun propertiesOfSupplier(supplierId: SupplierId) = items.map { it.id }
        override fun regions() = listOf(RegionId("rg001"))
    }

    @Test
    fun `subRegionId를 주지 않으면 지역 전체를 하위 지역 하나로 본다`() {
        assertThat(property(1, null).subRegionId).isEqualTo(SubRegionId("rg001-s01"))
    }

    @Test
    fun `subRegions의 기본 구현은 지역 숙소들의 하위 지역을 겹치지 않게 정렬해 돌려준다`() {
        val catalog = ListCatalog(listOf(property(1, "rg001-s03"), property(2, "rg001-s01"), property(3, "rg001-s03")))

        assertThat(catalog.subRegions(RegionId("rg001"))).containsExactly(SubRegionId("rg001-s01"), SubRegionId("rg001-s03"))
    }

    @Test
    fun `숙소가 없는 지역의 하위 지역은 비어 있다`() {
        assertThat(ListCatalog(emptyList()).subRegions(RegionId("rg009"))).isEmpty()
    }
}
