# 03. 시드 데이터와 mock 공급사

범위: 시드 카탈로그와 가격·재고 생성(`core.seed`), mock 공급사 앱(`mock-supplier`), 방언 A(1단계), 방언 B와 시드 기간 밖의 날짜(2단계, 8절과 9절). 방언 C는 3단계를 시작할 때 이 문서에 더한다.

모든 수치는 가상의 값이다.

## 1. 시드 카탈로그 (`core.seed`)

같은 설정과 시드면 언제 어디서 만들어도 같은 결과가 나와야 한다. `app`과 `mock-supplier`가 각자 만들어 쓰기 때문이다. `java.util.Random`을 공유하지 않고, 항목마다 `(seed, 종류, 번호)`에서 해시로 값을 뽑는다.

```kotlin
data class SeedConfig(
    val seed: Long,
    val properties: Int,            // 숙소 수. 기본 20000 (로컬), 200000 (측정)
    val regions: Int,               // 기본: properties / 500
    val suppliers: List<SupplierSeed>,
    val days: Int,                  // 오늘부터 며칠. 기본 180
    val losRuleRatio: Double,       // 박수 규칙이 있는 옵션의 비율. 기본 0.2
)
data class SupplierSeed(val id: SupplierId, val share: Double)   // 전체 숙소 중 이 공급사가 파는 비율

class SeedCatalog(config: SeedConfig) : Catalog, SupplierIdMapping
```

규칙:

| 항목 | 규칙 |
| --- | --- |
| 숙소 ID | `p` + 6자리 번호. 지역은 번호를 지역 수로 나눈 나머지에 따라 배정하되 지역 크기가 고르지 않게(지프 분포) |
| 하위 지역 (2단계) | 지역마다 하위 지역 `min(8, 1 + 지역 숙소 수 ÷ 100)`개. ID는 지역 ID + `-s` + 2자리. 숙소는 `(seed, 숙소 번호)`의 해시로 하위 지역 하나에 고르게 나눈다. 숙소가 없는 하위 지역은 만들지 않는다. 같은 시드면 같은 배정이다 |
| 추천 순위 | 지역 안에서 0부터. 순위가 앞일수록 조회가 몰린다(부하 스크립트가 같은 순위를 쓴다) |
| 등급, 평점 | 숙소마다 해시로. 등급 1~5, 평점 2.0~5.0 |
| 공급사 매핑 | 숙소마다 공급사별로 `share` 확률로 판다. 어느 공급사도 안 파는 숙소는 번호를 공급사 수로 나눈 나머지의 공급사가 판다 |
| 객실 | 숙소당 1~8개(대부분 3~5). ID는 숙소 ID + `-r` + 2자리 |
| 옵션 | 객실당 1~4개. ID는 객실 ID + `-o` + 2자리. 옵션마다 정원(성인+아동 2~6) |
| 공급사 쪽 ID | 숙소는 `<공급사 ID 소문자>-h-<번호에 공급사별 상수를 더해 뒤섞은 값>`, 객실은 `rm<번호>`, 요금은 `rt<번호>`. 서비스 쪽 ID와 겉보기에 무관해야 한다 |

1단계의 공급사는 `S1` 하나이고 `share`는 1.0이다.

2단계에 `S2`(방언 B)를 더하고 `share`는 0.35다. S1이 모든 숙소를 팔므로 숙소의 35%를 두 공급사가 함께 판다(설계 AS-12의 중복 35%).

설계 3.4의 표는 S1 15만, S2 6만(숙소 20만 기준, `share` 0.75와 0.3)이다. 이 문서는 S1을 1.0으로 둔다. S1의 `share`를 바꾸면 S1의 매핑이 달라져 1단계 결과와 견줄 수 없게 되고, 지금 값으로도 중복 비율은 설계와 같기 때문이다. S3을 붙이는 3단계에서 다시 본다.

## 2. 가격과 재고 (`core.seed`와 `mocksupplier.engine`)

**기본값** (`core.seed`, 순수 함수):

```kotlin
interface BasePricing {
    /** 그 날짜 1박의 기본가. 통화 최소 단위. */
    fun nightlyBase(supplierId: SupplierId, optionId: OptionId, date: LocalDate): Long
    /** 조합의 총액. 정원 초과나 박수 조건 미달이면 null. */
    fun stayTotal(supplierId: SupplierId, optionId: OptionId, rateType: RateType, stay: StayQuery, nightly: (LocalDate) -> Long): Long?
}
```

- 1박 기본가는 옵션마다 3만~40만 원 사이의 기준값에 요일(금·토 +20%)과 날짜별 해시(±15%)를 곱한다. 공급사마다 해시가 달라 같은 옵션도 값이 다르다.
- 총액 = 1박 값의 합 + 인원 추가 요금(성인 3번째부터 1인당 1박 기준값의 15%, 아동 1인당 8%).
- 박수 규칙이 있는 옵션(`losRuleRatio`)은 둘 중 하나다: 3박 이상 10% 할인, 또는 최소 2박(1박 조회는 판매 불가).
- 요금 유형 `B`는 `A`의 총액에 옵션별 해시로 0.92~1.05를 곱한다.
- 인원이 옵션 정원을 넘으면 판매 불가다.

**변경** (`mocksupplier.engine`, 상태 있음):

- 변경 단위는 (공급사, 옵션, 날짜)의 1박 값과 (공급사, 객실, 날짜)의 재고다.
- 각 단위는 포아송 과정으로 변한다. 빈도는 `기본 변경률 × 숙소 인기 가중치^skew`이고, 인기 가중치는 추천 순위가 앞일수록 크다.
- 가격이 변하면 직전 값에 0.85~1.15를 곱한다. 재고가 변하면 있음과 없음이 뒤바뀐다. 처음 재고는 85%가 있음이다.
- 변경을 미리 다 만들지 않는다. 단위마다 "마지막으로 계산한 시각"을 두고, 조회되거나 정답을 물을 때 그 시각부터 지금까지의 변경을 시드에서 뽑아 이어 붙인다. 같은 시드면 조회 순서와 무관하게 같은 이력이 나와야 한다.
- 단위마다 변경 이력(시각, 값)을 실행이 끝날 때까지 메모리에 둔다. 이것이 정답이다.
- 버전은 단위의 변경 횟수가 아니라 변경 시각(epoch 밀리초)이다. 조합의 버전은 그 조합에 관여한 단위들의 가장 늦은 변경 시각이다.
- 연박의 재고는 구간의 모든 날짜에 그 객실의 재고가 있을 때만 있다.

## 3. 공급사 프로필 (`deploy/suppliers/*.yaml`)

```yaml
id: S1
dialect: a
share: 1.0
batchSize: 250
rateTypes: [A, B]
limit: { kind: rate, permits: 600, per: 60s, windowAligned: true }
priceCheckValidity: 60s
latency: { p50: 400ms, p99: 3s }      # 로그 정규 분포로 맞춘다
errorRate: 0.005                       # 503으로 답하는 비율
changeRatePerHour: 0.05                # 단위당 기본 변경률
auth: { key: "test-key-s1", secret: "test-secret-s1" }   # 시험용 값
baseUrl: "http://mock-supplier:8081"
```

`app`과 `mock-supplier`가 같은 파일을 읽는다. `app`의 어댑터는 `batchSize`, `rateTypes`, `limit`, `priceCheckValidity`, `auth`, `baseUrl`만 쓰고, `mock-supplier`는 전부 쓴다.

**2단계: 방언 B의 프로필** (`deploy/suppliers/S2.yaml`)

```yaml
id: S2
dialect: b
share: 0.35
batchSize: 1
rateTypes: [A]
limit: { kind: rate, permits: 10, per: 1s, windowAligned: true, blockFor: 60s }
latency: { p50: 100ms, p99: 500ms }
errorRate: 0.005
changeRatePerHour: 0.05
auth: { key: "test-key-s2" }                 # 시험용 값
baseUrl: "http://mock-supplier:8081"
```

방언마다 필요한 필드가 다르다. 1단계에는 모든 필드가 필수였고, 2단계에 아래처럼 바뀐다.

| 필드 | 방언 A | 방언 B |
| --- | --- | --- |
| `batchSize` | 1 이상 | 1이어야 한다. 아니면 기동 때 거부 |
| `rateTypes` | 비어 있지 않음 | `[A]` 하나여야 한다. 아니면 기동 때 거부 |
| `priceCheckValidity` | 필수 | 없음. 있어도 읽지 않는다 |
| `auth.key` | 필수 | 필수 |
| `auth.secret` | 필수 | 없음 |
| `limit.blockFor` | 없음 | 필수. 한도를 넘었을 때 차단하는 시간 |

`app`의 방언 B 어댑터는 `batchSize`, `rateTypes`, `limit`(`blockFor` 포함), `auth.key`, `baseUrl`을 쓴다. 프로필을 읽는 코드는 `mock-supplier`(작업 2-4)와 `app.adapter.registry`(작업 2-5)에 따로 있고, 각 작업이 자기 쪽을 고친다. `lab`은 `id`, `share`, `limit`에 더해 2단계 판정에서 `changeRatePerHour`, `priceCheckValidity`, `limit.blockFor`를 읽는다(08 문서 6.1, 6.4). 읽기만 하고 형식은 바꾸지 않는다.

`limit.blockFor`는 능력 선언(`LimitSpec.Rate`)에 들어가지 않는다. 차단 시간은 방언 B의 성질이고, 어댑터가 `Blocked.until`을 만드는 데만 쓴다(8절).

## 4. 방언 A의 HTTP

기본 경로는 `/a/{sid}`다. 요청과 응답은 JSON, 문자 인코딩은 UTF-8이다.

**인증.** 요청마다 헤더 둘을 보낸다.

- `X-Timestamp`: epoch 초
- `X-Signature`: `HMAC-SHA256(secret, "{timestamp}\n{HTTP 메서드}\n{경로}")`의 16진수 소문자

타임스탬프가 서버 시각과 300초 넘게 다르거나 서명이 틀리면 `401 {"error":"UNAUTHORIZED"}`.

**요금 조회**

```
POST /a/{sid}/rates
{ "hotelIds": ["s1-h-88213", ...],      // 1 ~ batchSize개
  "checkIn": "2027-01-10", "nights": 2,
  "adults": 2, "children": 0,
  "rateType": "A" }

200
{ "results": [
    { "hotelId": "s1-h-88213", "roomId": "rm02", "rateId": "rt03",
      "total": 184000, "currency": "KRW", "available": true, "version": 1795889123456 },
    { "hotelId": "s1-h-90117", "available": false, "version": 1795889000000 }
  ] }
```

- 팔 수 있는 옵션마다 항목 하나. 팔 수 있는 옵션이 하나도 없는 숙소는 `available: false`인 항목 하나(객실과 요금 ID, 금액 없음)로 명시한다.
- 항목의 `version`은 그 옵션이 아니라 **그 숙소(조합)의 버전**이다: 그 요금 유형에서 숙소의 모든 옵션(팔 수 없게 된 옵션 포함)에 관여한 단위들의 가장 늦은 변경 시각. 같은 숙소의 항목은 모두 같은 값이다. 옵션 버전을 실으면 객실 하나만 품절될 때 그 변경이 버전에 들어가지 않아, 새 관측이 저장값보다 낮거나 같은 버전으로 버려지고 품절이 저장소에 반영되지 않는다(2단계 바탕 실험의 U2).
- 요청에 있지만 이 공급사가 모르는 `hotelId`는 응답에서 빠진다. 품절을 뜻하지 않는다.
- `hotelIds`가 비었거나 `batchSize`를 넘으면 `400 {"error":"BAD_REQUEST"}`.
- 한도 초과면 `429 {"error":"RATE_LIMITED"}`. `Retry-After` 헤더는 없다.
- `errorRate`의 확률로 `503 {"error":"UNAVAILABLE"}`.
- 한도 초과나 인증 실패로 거부된 요청도 한도에서 차감한다(실제 공급사에서 흔한 동작이다).

**가격 확인**

```
POST /a/{sid}/price-check
{ "hotelId": "s1-h-88213", "roomId": "rm02", "rateId": "rt03",
  "checkIn": "2027-01-10", "nights": 2, "adults": 2, "children": 0, "rateType": "A" }

200
{ "available": true, "total": 184000, "currency": "KRW",
  "version": 1795889123456, "validUntil": 1795889183456 }
```

- 품절이면 `{ "available": false, "version": ..., "validUntil": ... }`.
- 응답한 값은 `validUntil`까지 고정된다. 그 안에 같은 대상을 다시 확인하면 그사이 변경이 있었어도 같은 값을 준다. 정답 조회(`/admin/truth`)에는 이 고정이 반영되지 않는다. 고정된 값으로 진행한 결제는 사후 대조에서 따로 처리한다(08 문서).
- 요금 조회와 같은 한도에서 차감한다.

**방언 A 어댑터가 알아야 할 것**

| 계약 항목 | 방언 A |
| --- | --- |
| 한도 초과 | 429 → `Throttled(retryAfter = null)` |
| 차단 | 없음. 검증 묶음의 C4는 건너뜀 |
| 품절 | 명시됨(`soldOutIsExplicit = true`). `available: false` 항목 → `SOLD_OUT` 관측. 응답에 없는 숙소 → 관측 없음 |
| 버전 | 제공함 |
| 가격 확인 | `Dedicated(priceCheckValidity)` |
| 인증 실패 | 401 → `Failed(AUTH)` |

## 5. 제한기

방언 A는 시계에 맞춘 고정 구간으로 센다. 구간은 서버 시각의 `floor(epoch초 / per초)`다. 구간 안의 요청 수가 `permits`를 넘으면 거부한다.

방언 B(2단계)도 같은 방식으로 센다. `per`가 1초라 구간은 `floor(epoch밀리초 / 1000)`이다. 다른 점은 넘었을 때다.

| | 방언 A | 방언 B |
| --- | --- | --- |
| 넘은 요청 | 429로 거부 | 거부하고, 그 순간부터 `blockFor` 동안 그 공급사를 차단 |
| 차단 중의 요청 | - | 제한기에 닿기 전에 거부. 구간의 요청 수에 세지 않는다. 차단을 늘리지 않는다 |
| 거부한 요청 | 구간의 요청 수에 센다 | 넘은 요청은 센다. 차단 중의 요청은 세지 않는다 |

`chaos.limitPermits`(6절)는 두 방언 모두 `permits`를 바꾼다. 방언 B에서 이 값을 낮추면 `app`이 모르는 사이 한도가 내려가 차단이 일어난다(설계 L5, 극한 등급의 "예고 없는 차단").

## 6. 관리용 API

방언과 무관하다. 인증이 없고 실험 실행기만 부른다.

```
PUT /admin/suppliers/{sid}/chaos
{ "latencyMultiplier": 1.0, "errorRate": 0.005, "limitPermits": 600,
  "changeRateMultiplier": 1.0, "outage": false }
  보낸 필드만 바뀐다. 다음 요청부터 적용. outage가 true면 모든 요청에 연결을 끊는다.
  방언과 무관하게 같다. 방언 B의 경로(/b/{sid}/...)에도 outage가 적용된다.

GET /admin/truth/option?sid=&hotelId=&roomId=&rateId=&rateType=&checkIn=&nights=&adults=&children=&at=<epoch ms>
  200 { "available": true, "total": 184000, "version": ... }
  서비스 쪽 ID로도 물을 수 있다: propertyId, roomTypeId, optionId 파라미터

GET /admin/truth/bookable?region=&checkIn=&nights=&adults=&children=&at=<epoch ms>
  200 { "propertyIds": ["p000123", ...] }
  그 시각에 어느 공급사에서든 팔 수 있는 옵션이 하나라도 있는 숙소. 서비스 쪽 ID

GET /admin/truth/changes?sid=&from=<epoch ms>&to=<epoch ms>
  200 { "units": <단위 수>, "changes": <그 구간의 변경 수> }
  이론 한계 계산에 쓰는 실제 변경 빈도

GET /admin/price-checks?sid=&from=<epoch ms>&to=<epoch ms>
  200 { "items": [ { "atMs": ..., "propertyId": "p000123", "optionId": "p000123-r02-o03", "rateType": "A",
                     "stayKey": "2027-01-10:2:2-0", "available": true, "total": 184000, "validUntil": ... } ] }
  그 구간에 내준 가격 확인 응답 전부. 서비스 쪽 ID. 결제 정확(I4) 판정에 쓴다
  가격 확인 전용 API가 있는 방언(A)만 기록한다. 방언 B는 가격 확인 API가 없어 언제나 빈 목록이다. 방언 B의 I4 대조는 8절

POST /admin/reset        상태를 비우고 시드부터 다시 시작. 방언 B의 차단도 푼다
```

`at`은 과거 시각만 받는다. 이력에 없는 미래 시각이면 400.

## 7. 지표

| 이름 | 종류 | 라벨 |
| --- | --- | --- |
| `mocksupplier_requests_total` | counter | `sid`, `endpoint` (`rates`, `price_check`, `availability`), `outcome` (`ok`, `rate_limited`, `blocked`, `unavailable`, `unauthorized`, `bad_request`) |
| `mocksupplier_window_requests_max` | gauge | `sid`. 지금까지 한 구간에 들어온 요청 수의 최댓값 |
| `mocksupplier_response_seconds` | histogram | `sid`, `endpoint` |

`mocksupplier_window_requests_max`가 `permits`를 넘지 않았는지가 한도 준수(I2) 판정의 근거다. `app`이 스스로 센 값이 아니라 공급사 쪽에서 센 값으로 판정한다.

**2단계에서 더한 것.** `endpoint="availability"`는 방언 B의 요금 조회다. `outcome`은 상태 코드가 아니라 뜻으로 붙인다. 방언 B는 오류도 200으로 답하기 때문이다.

| `outcome` | 방언 A | 방언 B |
| --- | --- | --- |
| `ok` | 200 | 200, `status: "ok"` |
| `rate_limited` | 429 | 한도를 넘어 차단을 시작시킨 요청 |
| `blocked` | - | 차단 중에 들어온 요청 |
| `unauthorized` | 401 | `INVALID_API_KEY` |
| `bad_request` | 400 | `INVALID_PARAMETER` |
| `unavailable` | 503 | 503 |

방언 B에서 `rate_limited`가 0이면 차단도 0이다. 차단 중 호출 0(설계 L5)은 `blocked`가 0인지로 본다.

## 8. 방언 B의 HTTP (2단계)

기본 경로는 `/b/{sid}`다. 응답은 JSON, 문자 인코딩은 UTF-8이다. 방언 A와 다른 점을 일부러 모았다: `GET`과 쿼리 문자열, 숙소 하나씩, 중첩 응답, 문자열 금액과 따로 오는 세금, API 키, 오류도 200으로 답함, 품절은 응답에서 빠짐, 버전 없음, 가격 확인 API 없음.

**인증.** 요청마다 헤더 `X-Api-Key: <auth.key>`를 보낸다. 없거나 틀리면 200 `INVALID_API_KEY`(아래 오류 형식).

**요금 조회**

```
GET /b/{sid}/availability?hotel=s2-h-55102&arrival=2027-01-10&departure=2027-01-12&adults=2&children=0

200
{ "status": "ok",
  "data": {
    "hotels": [
      { "code": "s2-h-55102",
        "rooms": [
          { "roomCode": "rm02",
            "rates": [
              { "rateCode": "rt03", "amount": "167273.00", "tax": "16727.00", "currency": "KRW" }
            ] }
        ] }
    ] } }
```

- 숙소는 한 번에 하나다. `hotel`이 없거나 둘 이상이면 `INVALID_PARAMETER`.
- 박수는 `departure − arrival`이다. 1 미만이면 `INVALID_PARAMETER`. 인원과 박수의 범위는 `StayQuery`(01 문서)와 같다.
- 요금 유형은 하나라 파라미터가 없다. 엔진에는 요금 유형 `A`로 묻는다.
- 팔 수 있는 요금만 싣는다. 팔 수 있는 요금이 없는 객실은 빼고, 팔 수 있는 객실이 없는 숙소도 뺀다. 품절인 숙소의 응답은 `"hotels": []`다.
- 이 공급사가 모르는 `hotel`도 `"hotels": []`로 답한다. 방언 B에서는 모르는 숙소와 품절을 응답으로 구분할 수 없다. 어댑터는 매핑에 있는 숙소만 물으므로(02 문서 A4) 문제가 되지 않는다.
- 금액은 주 단위의 10진수 문자열이고 소수 둘째 자리까지 쓴다. `amount + tax`가 엔진의 총액이다. `tax = 총액 − round(총액 / 1.1)`, `amount = 총액 − tax`. KRW는 소수 자리가 없으므로 소수부는 늘 `.00`이다.
- 버전이 없다. 값은 요청을 받은 시각의 엔진 값이다(지연을 흉내 내기 전). 방언 A는 지연 뒤의 값을 준다. 방언 B는 버전이 없어 `app`이 요청 시각을 버전으로 쓰므로, 그 시각과 값의 시각을 가깝게 둔다. 방언 A는 1단계 구현대로 지연 뒤의 값을 주고 바꾸지 않는다. 방언 A는 버전과 가격 확인 기록이 있어 값의 시각이 대조에 쓰이지 않기 때문이다.

**오류 형식.** 공급사를 찾지 못한 것과 서버 오류 말고는 모두 200으로 답한다.

```
200
{ "status": "error", "error": { "code": "RATE_LIMIT_EXCEEDED", "message": "Too many requests. Access is suspended." } }
```

| 상황 | HTTP | `code` |
| --- | --- | --- |
| 모르는 `sid` | 404 | `NOT_FOUND` (같은 오류 형식) |
| 한도를 넘음, 또는 차단 중 | 200 | `RATE_LIMIT_EXCEEDED`. 둘을 구분하지 않는다. 풀리는 시각을 알려 주지 않는다 |
| 키가 없거나 틀림 | 200 | `INVALID_API_KEY` |
| 파라미터가 빠졌거나 틀림, 체크인이 지남(9절) | 200 | `INVALID_PARAMETER` |
| `errorRate`의 확률 | 503 | 본문은 JSON이 아닌 텍스트 `Service Unavailable` |

요청 하나의 처리 순서: 공급사 확인(404) → 차단 중인지 → 제한기(5절) → 인증 → 파라미터 → 오류율(503) → 값 계산 → 지연 → 응답. 방언 A처럼 한도는 인증과 파라미터 검사보다 먼저 센다.

**가격 확인.** 전용 API가 없다. 어댑터가 요금 조회로 대신한다(02 문서). 그래서 `/admin/price-checks`에 방언 B의 기록은 없다. 모든 요금 조회 응답을 기록하면 결제 정확(I4)의 대조에 쓸 수는 있지만, 요금 조회는 가격 확인보다 훨씬 많아 1-42 실행 2에서 본 힙 부족을 다시 부른다. mock은 방언 B의 확인 기록을 따로 남기지 않는다.

**방언 B의 결제 정확(I4) 대조.** 방언 B는 가격 확인 결과를 유효 시간 동안 고정해 주지 않는다. 그래서 공급사가 내준 기록과 대조하는 방언 A의 방식 대신, 결제 확인을 요청한 시각(`PriceCheck.requestedAt`)의 정답과 직접 비교한다: `GET /admin/truth/option?sid=S2&...&at=<requestedAt의 epoch 밀리초>`의 `available`, `total`이 결제 확인 결과와 같아야 한다. 방언 B는 요청을 받은 시각의 값을 주므로(위 "버전") 요청 시각과 값의 시각 차이는 네트워크 지연만큼이다. 판정의 세부(그 차이 안의 변경을 어떻게 셀지)는 08 문서에 둔다.

**방언 B 어댑터가 알아야 할 것**

| 항목 | 방언 B |
| --- | --- |
| 한도 초과 | 200 `RATE_LIMIT_EXCEEDED` → `Blocked(until = 응답을 받은 시각 + limit.blockFor)`. 넘는 순간 차단되므로 방언 B에는 `Throttled`가 없다. mock은 요청을 처리할 때 차단을 시작하므로, 요청을 보낸 시각으로 계산하면 차단이 끝나기 전에 예산이 풀린다(02 문서의 `Blocked.until`) |
| 차단 | 위와 같다. 차단 중의 응답도 같은 코드라 풀리는 시각을 정확히 모른다. 늦게 잡는 쪽(응답 시각 기준이고, 차단 중에 받은 응답이면 실제보다 더 늦음)으로 틀린다 |
| 품절 | 응답에서 빠짐. 성공 응답(`status: "ok"`)에서 요청한 숙소가 `hotels`에 없으면 `SOLD_OUT` 관측을 낸다. 오류 응답이면 관측을 내지 않는다 |
| 버전 | 주지 않음. 요청을 보내기 직전의 시각(02 문서 A8) |
| 가격 확인 | `ViaRates`. 그 숙소의 요금 조회를 한 번 하고, 응답에 그 객실과 요금이 있으면 `AVAILABLE`, 없으면 `SOLD_OUT`. `validUntil`은 null |
| 금액 | `amount + tax`를 10진수로 더해 통화 최소 단위의 `Long`으로. 2단계는 `KRW`(소수 자리 0)만. 숫자가 아니거나, 최소 단위로 떨어지지 않거나, 다른 통화면 `Failed(MALFORMED)` |
| 인증 실패 | `INVALID_API_KEY` → `Failed(AUTH)` |
| 파라미터 오류 | `INVALID_PARAMETER` → `Failed(OTHER)` |
| 모르는 `code`, `status` 필드 없음 | `Failed(MALFORMED)` |
| 503 | `Failed(SERVER_ERROR)` |
| 요금 유형 | `A` 하나 |

**테스트로 확인할 것** (`mock-supplier`):

| # | 상황 | 기대 |
| --- | --- | --- |
| MB1 | 팔 수 있는 옵션이 있는 숙소 | 중첩 응답. 객실과 요금 ID가 공급사 쪽 ID. `amount + tax`가 정답 API의 `total`과 같음 |
| MB2 | 품절인 숙소, 모르는 숙소 | 둘 다 `"hotels": []` |
| MB3 | 금액 형식 | `amount`와 `tax`가 문자열이고 소수 둘째 자리까지 |
| MB4 | 키가 틀림, 키가 없음 | 200 `INVALID_API_KEY` |
| MB5 | `hotel` 둘, `departure ≤ arrival`, 날짜 형식 오류 | 200 `INVALID_PARAMETER` |
| MB6 | 한 1초 구간에 `permits + 1`번 요청 | 마지막 요청이 200 `RATE_LIMIT_EXCEEDED`. `outcome="rate_limited"` 1 |
| MB7 | MB6 직후 `blockFor` 안의 요청 | 모두 `RATE_LIMIT_EXCEEDED`, `outcome="blocked"`. 제한기 구간의 요청 수에 세지 않음 |
| MB8 | `blockFor`가 지난 뒤 | 다시 정상 응답. 차단 중 요청이 차단을 늘리지 않음 |
| MB9 | `limitPermits`를 chaos로 낮춤 | 다음 요청부터 낮춘 값으로 차단 |
| MB10 | `errorRate` 1.0 | 503, 본문이 JSON이 아님 |
| MB11 | `outage` true | 연결이 끊김. 방언 A와 같음 |
| MB12 | 지연 분포 | p50, p99가 프로필(100ms, 500ms)에 맞음. 방언 A의 지연 테스트와 같은 방법 |
| MB13 | 인증 실패와 파라미터 오류 | 제한기에서 차감됨 |
| MB14 | `/admin/price-checks?sid=S2` | 빈 목록 |
| MB15 | `/admin/reset` | 차단이 풀림 |
| MB16 | 프로필에 `blockFor`가 없거나 `batchSize`가 1이 아님 | 기동 때 거부 |

`blockFor` 60초를 그대로 기다리는 테스트는 두지 않는다. 테스트는 고정 시계를 주입하고 짧은 `blockFor`의 프로필을 쓴다(00 문서).

## 9. 시드 기간 밖의 날짜 (2단계)

1단계에는 정하지 않았다(1단계의 알려진 한계). 엔진이 날짜와 무관하게 해시로 값을 만들어 어떤 날짜든 팔았고, 리스트 API가 체크인을 오늘부터 180일 안으로 막아 문제가 드러나지 않았다. 2단계는 공급사가 둘이고 상세 재조회가 생겨 `app`이 리스트 API를 거치지 않고 공급사를 부르는 길이 늘어나므로, 실제 공급사처럼 판매 기간을 둔다.

- **오늘**은 서버 시각(UTC)의 날짜다. 정답 API는 `at` 시각의 날짜를 오늘로 본다.
- **판매 기간**은 체크인이 `[오늘, 오늘 + days)` 안인 숙박이다. 박수는 따지지 않는다. 기간 안의 체크인이면 체크아웃이 기간 밖이어도 판다.

| 경우 | 요금 조회 | 가격 확인 (방언 A) | 정답 API |
| --- | --- | --- | --- |
| 체크인이 오늘보다 이름 | 방언 A 400 `BAD_REQUEST`, 방언 B `INVALID_PARAMETER` | 400 `BAD_REQUEST` | `option`은 `available: false`, `version: 0`. `bookable`은 그 숙박에 대해 빈 목록 |
| 체크인이 `오늘 + days` 이상 | 판매 불가. 방언 A는 숙소마다 `available: false`, `version: 0`인 항목. 방언 B는 `"hotels": []` | `available: false`, `version: 0` | 위와 같음 |
| 판매 기간 안 | 1단계와 같음 | 1단계와 같음 | 1단계와 같음 |

- 판매 기간 밖의 숙박은 엔진의 변경 단위를 건드리지 않는다. 이력이 생기지 않으므로 기간 밖을 물어도 mock의 메모리가 늘지 않는다(1-42 실행 2의 힙 부족).
- 버전을 0으로 두는 이유: 날짜가 바뀌면 판매 기간 끝에 새 체크인 날짜가 들어온다. 그 전에 받은 "판매 불가" 관측의 버전이 판매 기간 안의 값의 버전(엔진 시작 이후의 시각)보다 작아야, 새로 받은 값이 저장소의 버전 비교(05 문서)를 통과한다.
- 지난 체크인을 오류로 두는 이유: 지난 날짜는 팔 수 없는 것이 아니라 물을 수 없는 것이다. 날짜가 바뀌는 순간 수집이 막 지난 체크인을 물으면 그 호출은 `Failed(OTHER)`가 되고 저장소 값은 바뀌지 않는다(설계 FR-22). 지난 체크인의 값을 지우는 것은 저장소 만료(작업 2-20)의 일이다.
- 리스트 API(06 문서)는 체크인을 "오늘 + 180일 이내"로 받는다. 체크인이 정확히 `오늘 + 180`이면 판매 기간 밖이라 판매 불가로 나온다. 리스트에 실리지 않을 뿐 틀린 값은 아니다.

**테스트로 확인할 것** (`mock-supplier`):

| # | 상황 | 기대 |
| --- | --- | --- |
| MD1 | 체크인이 어제 | 방언 A 400, 방언 B `INVALID_PARAMETER`, 가격 확인 400 |
| MD2 | 체크인이 `오늘 + days` | 방언 A `available: false`, `version: 0`. 방언 B `"hotels": []` |
| MD3 | 체크인이 `오늘 + days − 1`, 3박 | 판매 기간 안으로 다룸 |
| MD4 | MD2의 숙박을 정답 API로 | `available: false`, `version: 0` |
| MD5 | 판매 기간 밖을 1만 번 물음 | 엔진의 단위 수가 늘지 않음 |
| MD6 | 고정 시계를 하루 넘김 | 전날 `오늘 + days`였던 체크인이 판매 기간 안으로 들어오고 버전이 0보다 큼 |

## 알려진 한계

1단계에서 적어 둔 시드 기간 밖의 날짜는 9절에서 정했다.

- mock은 단위마다 변경 이력을 실행이 끝날 때까지 메모리에 둔다(2절). 1-42 실행 2에서 힙 768MB가 모자라 3GB로 올렸고, 실행 4에서 3.26GiB였다. S2는 호출 하나에 숙소 하나라 S1보다 새로 건드리는 단위가 훨씬 적지만, 수요 대 예산 비율이 높은 2단계 실험(2-25)에서는 다시 모자랄 수 있다. 이력을 작게 저장하는 일은 4단계 측정 규모에서 다룬다.
