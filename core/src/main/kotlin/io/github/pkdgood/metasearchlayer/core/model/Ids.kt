package io.github.pkdgood.metasearchlayer.core.model

/** "S1" */
@JvmInline value class SupplierId(val value: String)

/** 서비스 쪽 숙소 ID. "p000123" */
@JvmInline value class PropertyId(val value: String)

/** 서비스 쪽 객실 ID. "p000123-r02" */
@JvmInline value class RoomTypeId(val value: String)

/** 서비스 쪽 옵션 ID. "p000123-r02-o03" */
@JvmInline value class OptionId(val value: String)

/** "rg017" */
@JvmInline value class RegionId(val value: String)

/** 지역 안의 하위 지역. "rg017-s02". 리스트 필터에 쓴다(2단계, 01 문서). */
@JvmInline value class SubRegionId(val value: String)

/** 공급사의 요금 유형. "A", "B". 유형이 하나인 공급사는 "A" */
@JvmInline value class RateType(val value: String)
