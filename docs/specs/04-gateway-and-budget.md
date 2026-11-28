# 04. 게이트웨이와 예산

패키지 `app.budget`, `app.gateway`. 범위는 1단계: `rate` 종류 한도, 등급 둘(`CHECKOUT`, `BACKGROUND`), 인스턴스 하나. 2단계에서 등급 넷과 한도 적응이, 3단계에서 `concurrency` 종류와 다중 인스턴스 검증이 더해진다. 그때 이 문서를 고친다.

1단계는 인스턴스가 하나지만 구현은 여러 인스턴스를 전제로 한다. 예산의 상태는 Redis에만 둔다.

## 1. 예산의 모양

공급사마다 토큰 버킷 하나다. 설정값은 어댑터의 능력 선언(`LimitSpec.Rate`)에서 계산한다.

| 값 | 계산 |
| --- | --- |
| `burst` | `max(1, permits / per초)` (1초 분량) |
| `ratePerSec` | `windowAligned`가 true면 `(permits − burst) / per초`, 아니면 `permits / per초` |
| `checkoutFloor` | 결제 확인을 위해 남겨 두는 토큰 수. 설정 `metasearchlayer.budget.checkout-floor`(기본 2)와 공급사별 오버라이드 `metasearchlayer.budget.checkout-floor-by-supplier.<sid>`. 음수는 기동 때 거부한다 |

`windowAligned`일 때 `burst`만큼 빼는 이유: 버킷이 가득 찬 상태에서 구간이 시작되면 그 구간에 `ratePerSec × per + burst`까지 나갈 수 있다. 그 합이 `permits`를 넘지 않게 한다.

예: `permits 600, per 60s, windowAligned` → `burst 10`, `ratePerSec 9.83`.

## 2. Redis 키

```
budget:{<sid>}     hash   tokens(실수), updatedAtMs, ratePerSec, burst, checkoutFloor
```

키가 없으면 첫 호출이 `tokens = burst`로 만든다.

## 3. Lua 스크립트 `budget_acquire.lua`

```
KEYS[1] = budget:{<sid>}
ARGV[1] = budgetClass   "CHECKOUT" | "BACKGROUND"
ARGV[2] = want          정수 1 이상
ARGV[3] = ratePerSec
ARGV[4] = burst
ARGV[5] = checkoutFloor

반환: { granted(정수), nowMs }
```

동작:

1. Redis `TIME`으로 지금 시각을 얻는다. 인자로 시각을 받지 않는다.
2. `tokens = min(burst, tokens + (now − updatedAtMs) / 1000 × ratePerSec)`, `updatedAtMs = now`.
3. 줄 수 있는 양:
   - `CHECKOUT`: `floor(tokens)`
   - `BACKGROUND`: `floor(tokens − checkoutFloor)`. 음수면 0
4. `granted = min(want, 줄 수 있는 양)`. `tokens −= granted`.
5. 해시를 저장하고 TTL을 1시간으로 둔다.

`ratePerSec`, `burst`, `checkoutFloor`는 호출마다 인자로 받아 해시에 덮어쓴다. 설정이 바뀌면 다음 호출부터 반영된다.

## 4. 임대 클라이언트

```kotlin
interface BudgetClient {
    /** 호출 한 번의 허가를 얻는다. 얻으면 true. */
    fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean
}
```

- `CHECKOUT`: 부를 때마다 Lua를 `want = 1`로 실행한다.
- `BACKGROUND`: 로컬에 임대를 둔다. 임대가 없거나 다 썼거나 만료됐으면 Lua를 `want = ceil(ratePerSec × 1초)`로 실행해 받은 만큼을 임대로 둔다. 임대는 받은 시각부터 `metasearchlayer.budget.lease-ttl-ms`(기본 2000) 동안만 유효하고, 만료되면 남은 것을 버린다. `windowAligned`인 한도에서는 임대의 만료를 Lua가 돌려준 `nowMs` 기준 다음 구간 경계(`per`로 나눈 epoch 구간의 끝)로 더 이르게 자른다. 구간 경계 직전에 받은 임대 토큰이 다음 구간에서 쓰여 그 구간의 호출이 `permits`를 넘는 것을 막는다.
- 받은 양이 0이면 false를 돌려준다. 기다리거나 다시 시도하지 않는다. 다시 시도는 부르는 쪽의 일이다.
- 임대의 만료는 로컬의 단조 시계(`System.nanoTime`)로 잰다.
- 1단계의 `DETAIL`, `LIST_WAIT`는 `IllegalArgumentException`.

## 5. 게이트웨이

```kotlin
interface SupplierGateway {
    fun fetchRates(supplierId: SupplierId, request: RateRequest, budgetClass: BudgetClass): GatewayResult<List<Observation>>
    fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck>   // 항상 CHECKOUT
    fun capabilities(supplierId: SupplierId): Capabilities
}

sealed interface GatewayResult<out T> {
    data class Ok<T>(val value: T) : GatewayResult<T>
    /** 예산이 없어 공급사를 부르지 않았다. */
    data object NoBudget : GatewayResult<Nothing>
    /** 공급사가 한도 초과나 차단을 알렸다. */
    data class Throttled(val blockedUntil: Instant?) : GatewayResult<Nothing>
    data class Failed(val kind: FailureKind, val detail: String) : GatewayResult<Nothing>
}
```

순서:

1. `BudgetClient.tryAcquire`. false면 `NoBudget`. 어댑터를 부르지 않는다.
2. 어댑터를 부른다. `request.timeout`이 비어 있지 않으므로 게이트웨이가 따로 시간을 재지 않는다.
3. 결과를 바꿔 돌려준다: `Ok → Ok`, `Throttled/Blocked → Throttled`, `Failed → Failed`.
4. 지표를 올린다(08 문서).

**탐색 표시.** 탐색 요청을 처리하는 스레드에서 게이트웨이가 불리면 안 된다(불변식 I1). 이를 실행 중에도 확인하기 위한 객체를 둔다.

```kotlin
/** app.gateway에 둔다. 묶음 1이 선언하고 구현까지 넣는다(ThreadLocal 하나를 감싼 것). */
object BrowseMarker {
    fun <T> during(endpoint: String, block: () -> T): T   // block이 도는 동안 이 스레드에 표시를 단다
    fun current(): String?                                  // 표시가 있으면 endpoint 이름
}
```

게이트웨이는 호출될 때 `BrowseMarker.current()`가 null이 아니면 `metasearchlayer_gateway_calls_on_browse_total{endpoint}`를 올린다. 호출을 막지는 않는다. 막는 것은 구조 규칙 R5의 일이고, 이 지표는 새는 곳이 있는지 보는 용도다.

1단계의 게이트웨이는 한도 적응과 격벽을 하지 않는다. `Throttled`를 받으면 지표와 경고 로그만 남긴다. 이것이 0건인지가 판정 대상이다.

기본 타임아웃은 `metasearchlayer.gateway.timeout-ms`(기본 5000)이고, 부르는 쪽이 `RateRequest.timeout`에 넣는다.

## 6. 테스트로 확인할 것

`budget_acquire.lua` (Redis 통합 테스트):

| # | 상황 | 기대 |
| --- | --- | --- |
| B1 | 빈 키에 `CHECKOUT` 1 | 1을 받음. `tokens = burst − 1` |
| B2 | `BACKGROUND`가 `burst`만큼 요청 | `burst − checkoutFloor`만 받음 |
| B3 | B2 직후 `CHECKOUT` 요청 | `checkoutFloor`번까지 받음 |
| B4 | 토큰이 0일 때 요청 | 0 |
| B5 | 1초 뒤 | `ratePerSec`만큼 다시 참 (`burst`를 넘지 않음) |
| B6 | 스레드 50개가 동시에 10초간 `BACKGROUND` 요청 | 받은 합이 `burst + ratePerSec × 경과초` 이하 |
| B7 | `windowAligned` 설정으로 3분간 쉬지 않고 요청 | 시계에 맞춘 어느 1분 구간에서도 받은 합이 `permits` 이하 |

`BudgetClient`:

| # | 상황 | 기대 |
| --- | --- | --- |
| L1 | 임대를 받은 뒤 `lease-ttl-ms`가 지남 | 남은 임대가 버려지고 다음 호출이 Lua를 다시 실행 |
| L5 | `windowAligned`에서 구간 경계 직전에 임대를 받음 | 경계가 지나면 남은 임대가 버려지고 다음 호출이 Lua를 다시 실행 |
| L2 | 임대를 다 씀 | 다음 호출이 Lua를 다시 실행 |
| L3 | Lua가 0을 돌려줌 | false. 대기 없음 |
| L4 | Redis에 닿지 않음 | false. 예외를 밖으로 던지지 않음. 경고 로그 |

게이트웨이 (어댑터와 `BudgetClient`를 가짜로 바꿔서):

| # | 상황 | 기대 |
| --- | --- | --- |
| G1 | 예산 없음 | `NoBudget`. 어댑터 호출 0회 |
| G2 | 어댑터가 `Throttled` | `Throttled`. 지표 증가 |
| G3 | 어댑터가 `Ok` | `Ok`. 관측이 그대로 전달됨 |

## 7. 알려진 한계 (2단계에서 다룸)

1단계 공급사(S1, 600건/60초)에서는 일어나지 않는다.

- 예산 키의 TTL(1시간)이 버킷이 다시 차는 시간보다 짧은 느린 한도(예: 하루 10건)에서는 상태가 사라져 다음 호출이 가득 찬 버킷으로 시작한다.
- `checkoutFloor`가 `burst` 이상이면 BACKGROUND가 토큰을 받지 못한다. 설정을 거부할지 줄일지 정한다.
- `per`가 1초보다 짧은 `windowAligned` 한도에서는 `burst`가 `permits`보다 커져 `ratePerSec`이 음수가 된다.
