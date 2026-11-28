# 03. 시드 데이터와 mock 공급사

범위: 시드 카탈로그와 가격·재고 생성(`core.seed`), mock 공급사 앱(`mock-supplier`), 방언 A. 방언 B와 C는 2단계, 3단계를 시작할 때 이 문서에 더한다.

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
| 추천 순위 | 지역 안에서 0부터. 순위가 앞일수록 조회가 몰린다(부하 스크립트가 같은 순위를 쓴다) |
| 등급, 평점 | 숙소마다 해시로. 등급 1~5, 평점 2.0~5.0 |
| 공급사 매핑 | 숙소마다 공급사별로 `share` 확률로 판다. 어느 공급사도 안 파는 숙소는 번호를 공급사 수로 나눈 나머지의 공급사가 판다 |
| 객실 | 숙소당 1~8개(대부분 3~5). ID는 숙소 ID + `-r` + 2자리 |
| 옵션 | 객실당 1~4개. ID는 객실 ID + `-o` + 2자리. 옵션마다 정원(성인+아동 2~6) |
| 공급사 쪽 ID | 숙소는 `<공급사 ID 소문자>-h-<번호에 공급사별 상수를 더해 뒤섞은 값>`, 객실은 `rm<번호>`, 요금은 `rt<번호>`. 서비스 쪽 ID와 겉보기에 무관해야 한다 |

1단계의 공급사는 `S1` 하나이고 `share`는 1.0이다.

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

## 6. 관리용 API

방언과 무관하다. 인증이 없고 실험 실행기만 부른다.

```
PUT /admin/suppliers/{sid}/chaos
{ "latencyMultiplier": 1.0, "errorRate": 0.005, "limitPermits": 600,
  "changeRateMultiplier": 1.0, "outage": false }
  보낸 필드만 바뀐다. 다음 요청부터 적용. outage가 true면 모든 요청에 연결을 끊는다.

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

POST /admin/reset        상태를 비우고 시드부터 다시 시작
```

`at`은 과거 시각만 받는다. 이력에 없는 미래 시각이면 400.

## 7. 지표

| 이름 | 종류 | 라벨 |
| --- | --- | --- |
| `mocksupplier_requests_total` | counter | `sid`, `endpoint` (`rates`, `price_check`), `outcome` (`ok`, `rate_limited`, `unavailable`, `unauthorized`, `bad_request`) |
| `mocksupplier_window_requests_max` | gauge | `sid`. 지금까지 한 구간에 들어온 요청 수의 최댓값 |
| `mocksupplier_response_seconds` | histogram | `sid`, `endpoint` |

`mocksupplier_window_requests_max`가 `permits`를 넘지 않았는지가 한도 준수(I2) 판정의 근거다. `app`이 스스로 센 값이 아니라 공급사 쪽에서 센 값으로 판정한다.

## 알려진 한계 (2단계에서 다룸)

- `SeedConfig.days`(시드 기간) 밖의 날짜를 요금 조회와 정답 API가 어떻게 다룰지 정하지 않았다. 1단계는 리스트 API가 체크인을 오늘부터 180일 안으로 막아 영향이 없다.
