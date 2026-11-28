# 02. 공급사 어댑터 계약

계약은 모듈 `core`, 패키지 `core.supplier`에 둔다. 구현은 `app.adapter.<방언>`에 둔다. 이 문서의 선언은 계약이다.

핵심 모듈(게이트웨이, 예산, 수집, 저장소, 탐색, 결제)은 이 계약만 안다. 공급사마다 다른 것은 전부 어댑터 안에 둔다.

## 계약

```kotlin
interface SupplierAdapter {
    val supplierId: SupplierId
    val capabilities: Capabilities

    /** 조합 하나, 요금 유형 하나에 대해 숙소 묶음의 가격과 재고를 묻는다. */
    fun fetchRates(request: RateRequest): AdapterResult<List<Observation>>

    /** 옵션 하나의 지금 가격과 재고를 확인한다. */
    fun priceCheck(request: PriceCheckRequest): AdapterResult<PriceCheck>
}

data class RateRequest(
    val stay: StayQuery,
    val propertyIds: List<PropertyId>,   // 크기는 capabilities.batchSize 이하. 넘으면 IllegalArgumentException
    val rateType: RateType,              // capabilities.rateTypes 중 하나
    val source: ObservationSource,       // 관측에 그대로 실어 준다
    val timeout: Duration,
)

data class PriceCheckRequest(
    val propertyId: PropertyId,
    val roomTypeId: RoomTypeId,
    val optionId: OptionId,
    val rateType: RateType,
    val stay: StayQuery,
    val timeout: Duration,
)

data class PriceCheck(
    val state: StockState,
    val totalMinor: Long?,          // SOLD_OUT이면 null
    val currency: String?,
    val version: Long,
    val validUntil: Instant?,       // 이 시각까지 같은 값이 유효하다고 공급사가 보장. 보장이 없으면 null
    val requestedAt: Instant,
)
```

## 능력 선언

```kotlin
data class Capabilities(
    val batchSize: Int,                  // 한 번에 물을 수 있는 숙소 수. 1 이상
    val rateTypes: List<RateType>,       // 유형마다 따로 호출해야 한다. 비어 있지 않다
    val limit: LimitSpec,
    val priceCheck: PriceCheckSupport,
    val providesVersion: Boolean,        // false면 어댑터가 요청 시각을 버전으로 쓴다
)

sealed interface LimitSpec {
    /** 일정 시간에 몇 번까지. windowAligned가 true면 공급사가 시계에 맞춘 고정 구간으로 센다. */
    data class Rate(val permits: Int, val per: Duration, val windowAligned: Boolean) : LimitSpec
    /** 동시에 몇 개까지. */
    data class Concurrency(val permits: Int) : LimitSpec
}

sealed interface PriceCheckSupport {
    /** 전용 API가 있고 응답이 validity 동안 유효하다. */
    data class Dedicated(val validity: Duration) : PriceCheckSupport
    /** 전용 API가 없다. 어댑터가 요금 조회로 대신하고 유효 시간은 없다. */
    data object ViaRates : PriceCheckSupport
}
```

능력 선언의 값은 공급사 프로필(03 문서)에서 읽는다. 어댑터가 코드에 박아 두지 않는다. 예외는 방언의 성질 자체인 것(`priceCheck`가 `Dedicated`인지 `ViaRates`인지, `providesVersion`)이다.

## 결과

```kotlin
sealed interface AdapterResult<out T> {
    data class Ok<T>(val value: T) : AdapterResult<T>
    /** 한도를 넘었다고 공급사가 알렸다. */
    data class Throttled(val retryAfter: Duration?) : AdapterResult<Nothing>
    /** 일정 시간 전부 거부된다고 공급사가 알렸다. */
    data class Blocked(val until: Instant?) : AdapterResult<Nothing>
    /** 그 밖의 실패: 시간 초과, 연결 실패, 5xx, 형식이 깨진 응답, 인증 실패. */
    data class Failed(val kind: FailureKind, val detail: String) : AdapterResult<Nothing>
}

enum class FailureKind { TIMEOUT, CONNECT, SERVER_ERROR, MALFORMED, AUTH, OTHER }
```

## 어댑터가 지켜야 할 것

| # | 규칙 |
| --- | --- |
| A1 | 예외를 밖으로 던지지 않는다. 잘못된 인자(`IllegalArgumentException`)만 예외다. 그 밖의 모든 실패는 `AdapterResult`로 돌려준다 |
| A2 | 스스로 다시 시도하지 않는다. 예외는 인증 토큰 만료 한 가지로, 재발급 뒤 한 번만 다시 보낸다 |
| A3 | `request.timeout` 안에 반드시 돌아온다 |
| A4 | 공급사 쪽 ID를 서비스 쪽 ID로 바꿔서 낸다. 바꾸지 못한 항목은 버리고 개수를 지표로 센다. 바꾸는 표는 `SupplierIdMapping`에서 얻는다 |
| A5 | 공급사가 한도 초과나 차단을 어떤 상태 코드나 본문으로 알리든 `Throttled`나 `Blocked`로 돌려준다 |
| A6 | 품절은 방언의 규칙대로 판단한다. 판단할 수 없으면 관측을 내지 않는다. 요청한 숙소 수와 돌려준 관측 수가 달라도 된다 |
| A7 | 응답의 한 항목이라도 형식이 깨졌으면 전체를 `Failed(MALFORMED)`로 돌려준다. 일부만 반영하지 않는다 |
| A8 | `Observation.requestedAt`과 버전 없는 공급사의 `version`에는 요청을 보내기 직전의 시각을 쓴다 |
| A9 | 상태를 갖지 않는다. 예외는 인증 토큰 캐시다 |
| A10 | 예산, 격벽, 저장소, Kafka를 알지 못한다 |

```kotlin
interface SupplierIdMapping {
    fun toSupplier(supplierId: SupplierId, propertyId: PropertyId): String?
    fun toService(supplierId: SupplierId, supplierPropertyId: String): PropertyId?
    fun toSupplierOption(supplierId: SupplierId, optionId: OptionId): SupplierOptionRef?
    fun toServiceOption(supplierId: SupplierId, ref: SupplierOptionRef): Pair<RoomTypeId, OptionId>?
}
data class SupplierOptionRef(val propertyId: String, val roomId: String, val rateId: String)
```

`SupplierIdMapping`의 구현은 `core.seed`에 있다(03 문서).

## 등록

```kotlin
interface AdapterRegistry {
    fun adapter(supplierId: SupplierId): SupplierAdapter     // 없으면 NoSuchElementException
    fun supplierIds(): List<SupplierId>
}
```

`app.adapter.registry`는 공급사 프로필을 읽어, 프로필의 `dialect` 값에 맞는 어댑터를 공급사마다 하나씩 만든다. 방언 이름과 어댑터 구현을 잇는 표는 이 패키지에만 있다.

## 검증 묶음

`app/src/test/kotlin/.../adapter/AdapterContractTest.kt`의 추상 클래스다. 방언마다 이것을 상속한 테스트 클래스를 두고, 03 문서의 형식대로 응답하는 HTTP 스텁을 붙여 돌린다.

상속하는 쪽이 채우는 것:

```kotlin
abstract class AdapterContractTest {
    abstract fun adapter(): SupplierAdapter
    /** 스텁이 다음 요청에 아래 상황으로 답하게 한다. */
    abstract fun stub(situation: Situation)
    /** C2에서 품절을 SOLD_OUT 관측으로 명시하는 방언이면 true, 관측을 빼는 방언이면 false. */
    abstract val soldOutIsExplicit: Boolean
    /** 방언에 차단이 없으면 false로 두고, C4를 건너뛴다. */
    open val supportsBlocked: Boolean = true
}

enum class Situation {
    TWO_PROPERTIES_AVAILABLE,     // 요청한 숙소 둘 다 팔 수 있음
    ONE_AVAILABLE_ONE_SOLD_OUT,   // 하나는 방언의 방식대로 품절
    OVER_LIMIT,                   // 방언의 방식대로 한도 초과
    BLOCKED,                      // 방언에 차단이 있으면 그 방식대로. 없으면 이 경우는 건너뜀
    SERVER_ERROR,
    SLOW,                         // timeout보다 늦게 응답
    MALFORMED_ITEM,               // 항목 하나의 금액 필드가 깨짐
    UNKNOWN_SUPPLIER_ID,          // 매핑에 없는 공급사 쪽 ID가 섞여 있음
    AUTH_REJECTED,                // 인증 거부
    PRICE_CHECK_AVAILABLE,        // 가격 확인 대상 옵션을 팔 수 있음 (C12)
    PRICE_CHECK_SOLD_OUT,         // 가격 확인 대상 옵션이 품절 (C13)
}
```

모든 어댑터가 통과해야 하는 경우:

| # | 상황 | 기대 |
| --- | --- | --- |
| C1 | `TWO_PROPERTIES_AVAILABLE` | `Ok`, 관측 2개, 모두 `AVAILABLE`, ID는 서비스 쪽 ID, 금액은 최소 단위 `Long` |
| C2 | `ONE_AVAILABLE_ONE_SOLD_OUT` | `Ok`. 품절인 숙소는 `SOLD_OUT` 관측이거나 관측 없음 중 방언이 선언한 쪽 |
| C3 | `OVER_LIMIT` | `Throttled` |
| C4 | `BLOCKED` | `Blocked` |
| C5 | `SERVER_ERROR` | `Failed(SERVER_ERROR)` |
| C6 | `SLOW` | `timeout` + 200ms 안에 `Failed(TIMEOUT)` |
| C7 | `MALFORMED_ITEM` | `Failed(MALFORMED)`. 관측을 하나도 내지 않음 |
| C8 | `UNKNOWN_SUPPLIER_ID` | `Ok`. 모르는 ID의 항목만 빠짐 |
| C9 | `AUTH_REJECTED` | `Failed(AUTH)` |
| C10 | 묶음 크기를 넘는 요청 | `IllegalArgumentException` |
| C11 | 버전 | `providesVersion`이 false면 `version == requestedAt`의 epoch 밀리초 |
| C12 | 가격 확인, 팔 수 있음 | `Ok`, `AVAILABLE`, 금액 있음. `Dedicated`면 `validUntil`이 있고 `ViaRates`면 null |
| C13 | 가격 확인, 품절 | `Ok`, `SOLD_OUT`, 금액 null |
| C14 | 어떤 상황에서도 | 예외가 밖으로 나오지 않음 |

C2에서 방언이 어느 쪽인지는 상속하는 쪽이 `soldOutIsExplicit`로, C4를 돌릴지는 `supportsBlocked`로 알려 준다.

## 새 공급사를 붙이는 절차

1. 기존 방언과 같은 방식이면 `deploy/suppliers/`에 프로필만 더한다.
2. 새 방식이면 `app.adapter.<방언>`에 어댑터를 쓰고, 검증 묶음을 상속한 테스트를 통과시키고, `app.adapter.registry`의 표에 한 줄을 더하고, 프로필을 더한다.
3. 2번을 하는 커밋이 `app.adapter..` 밖의 `app` 코드를 고쳐야 한다면 계약이 모자란 것이다. 멈추고 보고한다.
