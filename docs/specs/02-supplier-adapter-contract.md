# 02. 공급사 어댑터 계약

계약은 모듈 `core`, 패키지 `core.supplier`에 둔다. 구현은 `app.adapter.<방언>`에 둔다. 이 문서의 선언은 계약이다.

핵심 모듈(게이트웨이, 예산, 수집, 저장소, 탐색, 결제)은 이 계약만 안다. 공급사마다 다른 것은 전부 어댑터 안에 둔다.

**2단계(방언 B)에서 바뀌는 것.** `core.supplier`의 타입(인터페이스 규약)은 바꾸지 않는다. 방언 B에 필요한 것(차단, 응답에서 빠진 숙소를 품절로, 가격 확인을 요금 조회로 대신, 버전 없음, 묶음 크기 1)은 모두 지금의 타입으로 나타낼 수 있다. 바뀌는 것은 규칙의 설명(A5), 새 규칙 둘(A11, A12), 검증 묶음이 묶음 크기 1과 "한도 초과가 곧 차단"인 방언을 다루는 방법이다. 아래에서 **2단계**로 표시한다.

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

**2단계.** 방언별 능력 선언:

| 값 | 방언 A (S1) | 방언 B (S2) |
| --- | --- | --- |
| `batchSize` | 프로필 (250) | 프로필 (1) |
| `rateTypes` | 프로필 (`A`, `B`) | 프로필 (`A`) |
| `limit` | `Rate(600, 60s, windowAligned = true)` | `Rate(10, 1s, windowAligned = true)` |
| `priceCheck` | `Dedicated(priceCheckValidity)` | `ViaRates` |
| `providesVersion` | true | false |

방언 B의 차단 시간(프로필의 `limit.blockFor`)은 능력 선언에 넣지 않는다. 핵심 모듈은 차단 시간을 미리 알 필요가 없고, 어댑터가 돌려주는 `Blocked.until`만 본다(04 문서 3.2절).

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

**2단계: `Blocked.until`을 채우는 방법.** 위 순서로 정한다.

1. 공급사가 응답에 풀리는 시각이나 남은 시간을 알려 주면 그 값.
2. 알려 주지 않지만 방언 문서에 차단 시간이 정해져 있으면 `응답을 받은 시각 + 그 시간`. 방언 B가 여기에 해당한다(03 문서 8절). 공급사는 요청을 처리하는 때에 차단을 시작하고, 그 시각은 요청을 보낸 시각보다 늦고 응답을 받은 시각보다 이르다. 요청을 보낸 시각으로 계산하면 공급사의 차단이 끝나기 전에 예산이 풀려 다시 차단되고 차단 시간을 한 번 더 잃는다. 그래서 늦게 잡는 쪽인 응답을 받은 시각을 쓴다. 차단 중에 받은 응답이면 실제보다 더 늦게 잡히지만, 늦게 잡는 쪽은 한도를 넘지 않는다. 응답 시각은 관측의 `requestedAt`(A8)과 다른 값이다.
3. 둘 다 없으면 null. 예산이 기본 차단 시간을 쓴다(04 문서 3.3절).

## 어댑터가 지켜야 할 것

| # | 규칙 |
| --- | --- |
| A1 | 예외를 밖으로 던지지 않는다. 잘못된 인자(`IllegalArgumentException`)만 예외다. 그 밖의 모든 실패는 `AdapterResult`로 돌려준다 |
| A2 | 스스로 다시 시도하지 않는다. 예외는 인증 토큰 만료 한 가지로, 재발급 뒤 한 번만 다시 보낸다 |
| A3 | `request.timeout` 안에 반드시 돌아온다 |
| A4 | 공급사 쪽 ID를 서비스 쪽 ID로 바꿔서 낸다. 바꾸지 못한 항목은 버리고 개수를 지표로 센다. 바꾸는 표는 `SupplierIdMapping`에서 얻는다 |
| A5 | 공급사가 한도 초과나 차단을 어떤 상태 코드나 본문으로 알리든 `Throttled`나 `Blocked`로 돌려준다. 200 응답의 본문으로 알리는 방언(방언 B)도 같다. 넘는 즉시 일정 시간 차단하는 방언은 `Throttled` 없이 `Blocked`만 돌려준다 (2단계에 설명을 더함) |
| A6 | 품절은 방언의 규칙대로 판단한다. 판단할 수 없으면 관측을 내지 않는다. 요청한 숙소 수와 돌려준 관측 수가 달라도 된다 |
| A7 | 응답의 한 항목이라도 형식이 깨졌으면 전체를 `Failed(MALFORMED)`로 돌려준다. 일부만 반영하지 않는다 |
| A8 | `Observation.requestedAt`과 버전 없는 공급사의 `version`에는 요청을 보내기 직전의 시각을 쓴다 |
| A9 | 상태를 갖지 않는다. 예외는 인증 토큰 캐시다 |
| A10 | 예산, 격벽, 저장소, Kafka를 알지 못한다 |
| A11 | (2단계) `priceCheck`가 `ViaRates`인 어댑터는 `priceCheck` 한 번에 공급사 호출을 한 번만 한다. 게이트웨이가 예산을 호출 하나 분량만 받기 때문이다(04 문서 5절). 그 옵션의 숙소 하나를 요금 조회로 묻고, 응답에 그 객실과 요금이 있으면 `AVAILABLE`, 성공 응답인데 없으면 `SOLD_OUT`이다. `validUntil`은 null, `version`과 `requestedAt`은 요청을 보내기 직전의 시각이다 |
| A12 | (2단계) 응답에서 빠진 숙소를 품절로 보는 방언은 성공 응답일 때만, 요청한 숙소에 대해서만 `SOLD_OUT` 관측을 낸다. 오류 응답, 형식이 깨진 응답, 시간 초과에서는 관측을 하나도 내지 않는다(A7, 설계 FR-22). 응답에 있는 숙소의 옵션을 하나도 서비스 쪽 ID로 바꾸지 못하면 그 숙소는 관측을 내지 않는다(판단할 수 없음, A6) |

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
    /** (2단계) 한도를 넘는 즉시 차단되는 방언이면 true. C3이 Throttled 대신 Blocked를 기대한다. */
    open val overLimitIsBlocked: Boolean = false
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

검증 묶음의 조합(체크인 날짜)은 고정 날짜가 아니라 오늘 기준 상대 날짜(예: 오늘 + 40일)로 만든다. 고정 날짜는 시간이 지나면 판매 기간 밖이 된다. 지금 구현(`AdapterContractTest`의 `2027-01-10`)은 후속에서 맞춘다.

**2단계: 검증 묶음을 고치는 것.** 방언 B를 붙이려면 검증 묶음 자체를 아래처럼 고쳐야 한다. 기존 테스트를 바꾸는 것이므로 여기에 적어 둔다. 방언 A의 기대는 바뀌지 않는다.

| 고칠 것 | 이유 |
| --- | --- |
| 요금 조회에 싣는 숙소를 `[PROPERTY_1, PROPERTY_2]`에서 그 앞의 `min(2, batchSize)`개로 | 묶음 크기 1인 어댑터에 숙소 둘을 실으면 C10의 `IllegalArgumentException`이 나서 C1, C2, C8, C11, C14를 돌릴 수 없다 |
| C1: "관측 2개"를 "요청한 숙소마다 관측 하나"로 | 위와 같음. 묶음 크기 2 이상이면 지금과 같다 |
| C2: 묶음 크기가 1이면 `PROPERTY_2`(품절 쪽) 하나만 요청하고 품절 쪽만 확인 | 팔 수 있는 쪽은 C1이 이미 본다 |
| C3: `overLimitIsBlocked`가 true면 `Blocked`를 기대 | 방언 B는 넘는 즉시 차단되고, 넘은 것과 차단 중인 것을 같은 코드로 알린다(03 문서 8절). 둘을 구분할 정보가 없다 |
| `soldOutIsExplicit`의 설명: "방언이 응답에 품절을 명시하는가"가 아니라 "어댑터가 품절을 `SOLD_OUT` 관측으로 내는가" | 방언 B는 응답에서 빠지는 것으로 알리지만 어댑터가 `SOLD_OUT` 관측을 낸다(A12). 그래서 방언 B는 true다 |

`Situation`의 목록은 바꾸지 않는다. 방언마다 스텁이 각 상황을 어떻게 만드는지는 그 방언의 테스트 클래스가 정한다. 방언 B의 스텁:

| 상황 | 방언 B 스텁의 응답 |
| --- | --- |
| `TWO_PROPERTIES_AVAILABLE` | 요청한 숙소가 객실 하나, 요금 하나 이상으로 실린 성공 응답 |
| `ONE_AVAILABLE_ONE_SOLD_OUT` | `"hotels": []`인 성공 응답 (요청은 `PROPERTY_2` 하나) |
| `OVER_LIMIT`, `BLOCKED` | 200 `RATE_LIMIT_EXCEEDED` |
| `SERVER_ERROR` | 503, 텍스트 본문 |
| `SLOW` | `timeout`보다 늦게 성공 응답 |
| `MALFORMED_ITEM` | 요금 하나의 `amount`가 `"12a00.00"` |
| `UNKNOWN_SUPPLIER_ID` | 요청한 숙소와, 매핑에 없는 `code`의 숙소가 함께 실린 성공 응답 |
| `AUTH_REJECTED` | 200 `INVALID_API_KEY` |
| `PRICE_CHECK_AVAILABLE` | 대상 객실과 요금이 실린 성공 응답 |
| `PRICE_CHECK_SOLD_OUT` | 그 숙소의 다른 객실만 실린 성공 응답 |

방언 B 어댑터의 테스트 클래스(`DialectBAdapterTest`)는 검증 묶음을 상속하고 `soldOutIsExplicit = true`, `supportsBlocked = true`, `overLimitIsBlocked = true`로 둔다. 검증 묶음 밖에서 방언 B만의 경우를 따로 확인한다.

| # | 상황 | 기대 |
| --- | --- | --- |
| BB1 | 요청이 보내는 것 | `GET /b/{sid}/availability`, 쿼리 `hotel`, `arrival`, `departure = arrival + nights`, `adults`, `children`, 헤더 `X-Api-Key` |
| BB2 | `amount "167273.00"`, `tax "16727.00"` | `totalMinor = 184000` |
| BB3 | `amount "100.50"`(최소 단위로 떨어지지 않음), `currency "USD"` | 각각 `Failed(MALFORMED)` |
| BB4 | `RATE_LIMIT_EXCEEDED` | `Blocked(until = 응답을 받은 시각 + blockFor)`. 고정 시계를 요청과 응답 사이에 앞으로 돌려, `until`이 요청 직전 시각 + `blockFor`가 아니라 응답 시각 + `blockFor`임을 확인 |
| BB5 | `INVALID_PARAMETER`, 모르는 `code`, `status` 없음 | `Failed(OTHER)`, `Failed(MALFORMED)`, `Failed(MALFORMED)` |
| BB6 | 가격 확인에서 숙소가 응답에 없음(`"hotels": []`) | `Ok`, `SOLD_OUT`, `validUntil` null |
| BB7 | 가격 확인 한 번 | 스텁이 받은 요청이 한 번 (A11) |
| BB8 | 응답에 있는 숙소의 옵션이 모두 매핑에 없음 | 그 숙소의 관측 없음. `metasearchlayer_adapter_unmapped_total` 증가 (A12) |
| BB9 | 요금 유형 `B`로 요청 | `IllegalArgumentException` (능력 선언 밖) |
| BB10 | 프로필에 `blockFor`가 없음, `batchSize`가 1이 아님 | 등록부가 기동 때 거부 |

## 새 공급사를 붙이는 절차

1. 기존 방언과 같은 방식이면 `deploy/suppliers/`에 프로필만 더한다.
2. 새 방식이면 `app.adapter.<방언>`에 어댑터를 쓰고, 검증 묶음을 상속한 테스트를 통과시키고, `app.adapter.registry`의 표에 한 줄을 더하고, 프로필을 더한다.
3. 2번을 하는 커밋이 `app.adapter..` 밖의 `app` 코드를 고쳐야 한다면 계약이 모자란 것이다. 멈추고 보고한다.

**2단계: 방언 B를 붙이는 순서.**

| 작업 | 바꾸는 곳 |
| --- | --- |
| 2-4 mock 방언 B | `mock-supplier`의 `dialect.b` 패키지, 프로필 읽기(방언별 필수 필드), 지표의 `outcome`, outage 필터의 경로. 테스트는 테스트용 프로필로 한다. `deploy/suppliers/S2.yaml`은 아직 더하지 않는다 |
| 2-5 방언 B 어댑터 | `app.adapter.b`, `app.adapter.registry`(표에 `"b"` 한 줄, 프로필 읽기의 방언별 필수 필드와 `blockFor`), 검증 묶음(위 "검증 묶음을 고치는 것"), `deploy/suppliers/S2.yaml` |

S2 프로필을 2-5에서 더하는 이유: `app`은 프로필 디렉터리의 파일을 모두 읽어 어댑터를 만든다. 어댑터보다 프로필이 먼저 들어가면 그 사이의 `main`에서 `app`이 기동하지 못한다.

2-5의 "핵심 모듈 변경 0줄"은 `app.adapter..` 밖의 `app/src/main`을 고치지 않는다는 뜻이다. 검증 묶음(`app/src/test/.../adapter/`)과 프로필은 핵심 모듈이 아니다. 예산과 게이트웨이의 2단계 변경(04 문서, 작업 2-1 ~ 2-3)은 방언 B와 무관하게 필요한 것이라 2-5보다 먼저 별도 커밋으로 들어간다.
