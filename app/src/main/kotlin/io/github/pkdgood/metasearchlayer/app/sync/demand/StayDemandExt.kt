package io.github.pkdgood.metasearchlayer.app.sync.demand

import io.github.pkdgood.metasearchlayer.app.sync.StayDemand
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.PropertyId

/**
 * 대상의 수요 μ = d(p:<p>) + d(r:<p의 지역>) ÷ n (07 문서 7절).
 * n은 카탈로그에서 그 지역의 숙소 수다. 공급사와 무관하다.
 */
fun StayDemand.demandOf(propertyId: PropertyId, catalog: Catalog): Double {
    val property = catalog.property(propertyId) ?: return 0.0
    val n = catalog.propertiesInRegion(property.regionId).size
    val regional = if (n == 0) 0.0 else (byRegion[property.regionId] ?: 0.0) / n
    return (byProperty[propertyId] ?: 0.0) + regional
}
