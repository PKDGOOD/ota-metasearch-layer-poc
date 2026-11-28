package io.github.pkdgood.metasearchlayer.core.model

/** 수집 엔진이 한 번의 공급사 호출로 갱신하려는 단위. */
data class Cell(
    val supplierId: SupplierId,
    val stay: StayQuery,
    /** 크기는 그 공급사의 묶음 크기 이하 */
    val propertyIds: List<PropertyId>,
)
