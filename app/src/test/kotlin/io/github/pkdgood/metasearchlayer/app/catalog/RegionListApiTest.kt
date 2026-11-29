package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder

class RegionListApiTest {
    private fun mvc(catalog: Catalog) = MockMvcBuilders
        .standaloneSetup(RegionListController(catalog))
        .addFilters<StandaloneMockMvcBuilder>(BrowseMarkerFilter())
        .build()

    @Test
    fun `RG1 시드 카탈로그는 지역 10개와 숙소 수, 하위 지역을 카탈로그 순서대로 돌려준다`() {
        val catalog = SeedCatalog(SeedConfig(seed = 7, properties = 500, regions = 10))

        val result = mvc(catalog).perform(get("/api/regions"))

        result.andExpect(status().isOk).andExpect(jsonPath("$.regions.length()").value(10))
        val regions = catalog.regions()
        regions.forEachIndexed { i, region ->
            result
                .andExpect(jsonPath("$.regions[$i].regionId").value(region.value))
                .andExpect(jsonPath("$.regions[$i].propertyCount").value(catalog.propertiesInRegion(region).size))
                .andExpect(jsonPath("$.regions[$i].subRegions").value(catalog.subRegions(region).map { it.value }))
        }
        assertThat(regions.sumOf { catalog.propertiesInRegion(it).size }).isEqualTo(500)
    }

    @Test
    fun `RG2 컨트롤러는 카탈로그만 받고, 처리 중 탐색 표시가 달려 있다`() {
        var markerSeen: String? = null
        val base = FakeCatalog(listOf(property(0)))
        val catalog = object : Catalog by base {
            override fun regions(): List<RegionId> {
                markerSeen = BrowseMarker.current()
                return base.regions()
            }
        }

        mvc(catalog).perform(get("/api/regions")).andExpect(status().isOk)

        // 저장소, 게이트웨이, 수요 신호를 받을 수 없는 구조라서 부를 수도 없다.
        val params = RegionListController::class.java.constructors.single().parameterTypes.toList()
        assertThat(params).containsExactly(Catalog::class.java)
        assertThat(markerSeen).isEqualTo("regions")
    }
}
