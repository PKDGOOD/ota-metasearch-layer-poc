package io.github.pkdgood.metasearchlayer.core.seed

import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 전체 숙소 중 이 공급사가 파는 비율. */
data class SupplierSeed(val id: SupplierId, val share: Double) {
    init {
        require(share in 0.0..1.0) { "share 범위를 벗어남: $share" }
    }
}

data class SeedConfig(
    val seed: Long,
    /** 숙소 수. 기본 20000 (로컬), 200000 (측정) */
    val properties: Int = 20000,
    /** 기본: properties / 500 */
    val regions: Int = maxOf(1, properties / 500),
    val suppliers: List<SupplierSeed> = listOf(SupplierSeed(SupplierId("S1"), 1.0)),
    /** 오늘부터 며칠. */
    val days: Int = 180,
    /** 박수 규칙이 있는 옵션의 비율. */
    val losRuleRatio: Double = 0.2,
) {
    init {
        require(properties in 1..999_999) { "숙소 수 범위를 벗어남: $properties" }
        require(regions in 1..properties) { "지역 수 범위를 벗어남: $regions" }
        require(suppliers.isNotEmpty()) { "공급사가 하나도 없음" }
        require(suppliers.map { it.id }.distinct().size == suppliers.size) { "공급사 ID가 겹침" }
        require(days >= 1) { "days는 1 이상: $days" }
        require(losRuleRatio in 0.0..1.0) { "losRuleRatio 범위를 벗어남: $losRuleRatio" }
    }
}
