package io.github.pkdgood.metasearchlayer.core.seed

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SeedSubRegionTest {
    private val config = SeedConfig(seed = 7, properties = 2000, regions = 4, suppliers = listOf(SupplierSeed(SupplierId("S1"), 1.0)))

    @Test
    fun `같은 시드면 하위 지역 배정이 같다`() {
        val a = SeedCatalog(config)
        val b = SeedCatalog(config)

        a.regions().forEach { region ->
            assertThat(a.propertiesInRegion(region).map { it.id to it.subRegionId })
                .isEqualTo(b.propertiesInRegion(region).map { it.id to it.subRegionId })
        }
    }

    @Test
    fun `하위 지역 수는 지역마다 min(8, 1 + 숙소 수 나누기 100) 이하이고 ID는 지역 ID에 -s와 2자리를 붙인다`() {
        val catalog = SeedCatalog(config)

        catalog.regions().forEach { region ->
            val size = catalog.propertiesInRegion(region).size
            val subs = catalog.subRegions(region)
            assertThat(subs.size).isBetween(1, minOf(8, 1 + size / 100))
            assertThat(subs).allMatch { it.value.matches(Regex("${region.value}-s\\d{2}")) }
            assertThat(subs.map { it.value }).isSorted
        }
    }

    @Test
    fun `모든 숙소는 자기 지역의 하위 지역 하나에 속한다`() {
        val catalog = SeedCatalog(config)

        catalog.regions().forEach { region ->
            val subs = catalog.subRegions(region).toSet()
            assertThat(catalog.propertiesInRegion(region)).allMatch { it.subRegionId in subs }
        }
    }

    @Test
    fun `숙소가 100개 미만인 지역은 하위 지역이 하나다`() {
        val catalog = SeedCatalog(config.copy(properties = 200, regions = 4))

        catalog.regions().filter { catalog.propertiesInRegion(it).size < 100 }.forEach { region ->
            assertThat(catalog.subRegions(region)).hasSize(1)
        }
    }
}
