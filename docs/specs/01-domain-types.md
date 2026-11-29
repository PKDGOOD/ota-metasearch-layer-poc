# 01. 도메인 타입

모듈 `core`, 패키지 `core.model`. 다른 모든 스펙이 이 타입을 쓴다. 이 문서의 선언은 계약이다.

## 식별자

```kotlin
@JvmInline value class SupplierId(val value: String)    // "S1"
@JvmInline value class PropertyId(val value: String)    // 서비스 쪽 숙소 ID. "p000123"
@JvmInline value class RoomTypeId(val value: String)    // 서비스 쪽 객실 ID. "p000123-r02"
@JvmInline value class OptionId(val value: String)      // 서비스 쪽 옵션 ID. "p000123-r02-o03"
@JvmInline value class RegionId(val value: String)      // "rg017"
@JvmInline value class SubRegionId(val value: String)   // 지역 안의 하위 지역. "rg017-s02" (2단계)
@JvmInline value class RateType(val value: String)      // 공급사의 요금 유형. "A", "B". 유형이 하나인 공급사는 "A". `:`를 쓰지 않는다(저장소 필드 이름의 구분자, 05 문서 4절)
```

서비스 쪽 ID와 공급사 쪽 ID는 다르다. 공급사 쪽 ID는 어댑터 밖으로 나오지 않는다(02 문서).

## 조합

```kotlin
data class Occupancy(val adults: Int, val children: Int) {
    init { require(adults in 1..8 && children in 0..6) }
    val code: String get() = "$adults-$children"            // "2-0"
    companion object { fun parse(code: String): Occupancy }
}

data class StayQuery(val checkin: LocalDate, val nights: Int, val occupancy: Occupancy) {
    init { require(nights in 1..7) }
    val checkout: LocalDate get() = checkin.plusDays(nights.toLong())
    val key: String get() = "$checkin:$nights:${occupancy.code}"     // "2027-01-10:2:2-0"
    companion object { fun parse(key: String): StayQuery }
}
```

`StayQuery.key`는 Redis 키와 Kafka 메시지에 그대로 쓰는 표기다. 형식을 바꾸면 계약 변경이다.

## 관측

공급사가 조합 하나에 대해 숙소 하나에 관해 답한 것이다.

```kotlin
enum class StockState { AVAILABLE, SOLD_OUT }

enum class ObservationSource { SYNC, DETAIL, CHECKOUT }

data class OptionPrice(
    val roomTypeId: RoomTypeId,
    val optionId: OptionId,
    val rateType: RateType,
    val totalMinor: Long,        // 숙박 전체 금액. 통화 최소 단위
    val currency: String,        // ISO 4217. 1단계는 "KRW"만
    val version: Long,           // 공급사가 준 버전. 없으면 요청을 보낸 시각(epoch 밀리초)
)

data class Observation(
    val supplierId: SupplierId,
    val propertyId: PropertyId,
    val stay: StayQuery,
    val rateType: RateType,              // 이 관측이 다루는 요금 유형
    val state: StockState,               // 이 요금 유형에서 팔 수 있는 옵션이 하나라도 있으면 AVAILABLE
    val options: List<OptionPrice>,      // SOLD_OUT이면 빈 목록
    val version: Long,                   // 이 관측 전체의 버전. 규칙은 OptionPrice.version과 같다
    val requestedAt: Instant,            // 게이트웨이가 요청을 보낸 시각
    val source: ObservationSource,
)
```

규칙:

- 관측 하나는 (공급사, 숙소, 조합, 요금 유형) 하나에 대한 것이다. 요금 유형이 둘인 공급사는 같은 숙소와 조합에 대해 관측이 둘 나온다.
- 어댑터가 "이 숙소는 이 조합에 팔 것이 없다"고 판단했을 때만 `SOLD_OUT` 관측을 낸다. 응답에 그 숙소가 없고 그것이 품절을 뜻하는지 알 수 없으면 관측을 내지 않는다.
- `version`은 같은 (공급사, 숙소, 조합, 요금 유형) 안에서 뒤에 일어난 것이 더 크다. 저장소는 이 값이 더 큰 관측만 반영한다.

## 셀

수집 엔진이 한 번의 공급사 호출로 갱신하려는 단위다.

```kotlin
data class Cell(
    val supplierId: SupplierId,
    val stay: StayQuery,
    val propertyIds: List<PropertyId>,   // 크기는 그 공급사의 묶음 크기 이하
)
```

## 예산 등급

```kotlin
enum class BudgetClass { CHECKOUT, DETAIL, LIST_WAIT, BACKGROUND }
```

1단계에서 쓰는 것은 `CHECKOUT`과 `BACKGROUND`뿐이다. 나머지 둘은 선언만 해 둔다.

## 카탈로그 읽기 계약

숙소와 객실, 지역, 공급사 매핑은 시드로 만든다(03 문서). `app`과 `mock-supplier`는 같은 시드에서 같은 카탈로그를 얻는다.

```kotlin
data class PropertyInfo(
    val id: PropertyId,
    val name: String,
    val regionId: RegionId,
    val starRating: Int,           // 1..5
    val reviewScore: Double,       // 0.0..5.0
    val rank: Int,                 // 지역 안 추천 순위. 0이 가장 앞. 지역 안에서 유일
    val suppliers: List<SupplierId>,   // 이 숙소를 파는 공급사
    val subRegionId: SubRegionId,  // 속한 하위 지역. 모든 숙소에 하나씩 (2단계, 리스트 필터 06 문서 1.1)
)

interface Catalog {
    fun property(id: PropertyId): PropertyInfo?
    fun propertiesInRegion(regionId: RegionId): List<PropertyInfo>     // rank 오름차순
    fun propertiesOfSupplier(supplierId: SupplierId): List<PropertyId>
    fun regions(): List<RegionId>
    fun subRegions(regionId: RegionId): List<SubRegionId>     // 그 지역의 하위 지역. 번호 오름차순 (2단계)
}
```

`Catalog`의 구현은 `core.seed`에 있고 메모리에 올려 둔다. 1단계에서 카탈로그는 실행 중에 바뀌지 않는다.
