package io.github.pkdgood.metasearchlayer.app.catalog

import io.github.pkdgood.metasearchlayer.core.model.Catalog
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

data class RegionItem(val regionId: String, val propertyCount: Int, val subRegions: List<String>)

data class RegionListResponse(val regions: List<RegionItem>)

/** `GET /api/regions` (06 문서 3.1절). 카탈로그만 읽는다. */
@RestController
class RegionListController(private val catalog: Catalog) {
    @GetMapping("/api/regions")
    fun regions(): RegionListResponse =
        RegionListResponse(
            catalog.regions().map { region ->
                RegionItem(
                    regionId = region.value,
                    propertyCount = catalog.propertiesInRegion(region).size,
                    subRegions = catalog.subRegions(region).map { it.value },
                )
            },
        )
}
