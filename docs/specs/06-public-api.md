# 06. 공개 API

패키지 `app.catalog`, `app.checkout`. 범위는 1단계: 리스트(추천순)와 결제 확인. 상세, 서버 간 조회, 필터(2단계), 가격 정렬과 사전 확인(4단계)은 그 단계에서 더한다.

모든 응답은 JSON이다. 오류 응답의 모양은 `{ "error": "<코드>", "message": "<설명>" }`이다.

## 1. 리스트

```
GET /api/properties?region=<RegionId>&checkin=<yyyy-MM-dd>&nights=<1..7>&adults=<1..8>&children=<0..6>&cursor=<불투명 문자열>
```

| 파라미터 | 필수 | 규칙 |
| --- | --- | --- |
| `region` | 예 | 카탈로그에 있는 지역 |
| `checkin` | 예 | 오늘 이후, 오늘 + 180일 이내 |
| `nights` | 예 | 1 ~ 7 |
| `adults` | 예 | 1 ~ 8 |
| `children` | 아니오 | 0 ~ 6, 기본 0 |
| `cursor` | 아니오 | 앞 응답의 `nextCursor`. 없으면 처음부터 |

```
200
{ "items": [
    { "propertyId": "p000123", "name": "…", "starRating": 4, "reviewScore": 4.3,
      "price": { "supplierId": "S1", "totalMinor": 184000, "currency": "KRW", "confirmedAtMs": 1795889123456 } }
  ],
  "nextCursor": "MjM3" }        // 더 없으면 null
```

오류: 파라미터가 틀리면 `400 BAD_REQUEST`, 모르는 지역이면 `404 UNKNOWN_REGION`, 저장소에 닿지 않으면 `503 STORE_UNAVAILABLE`.

**동작**

1. 지역의 숙소를 추천 순위(`rank`) 오름차순으로 본다. `cursor`가 있으면 그 순위 다음부터다.
2. 숙소를 60개씩 끊어 `PriceStore.getMany`로 읽는다.
3. 숙소마다 그 숙소를 파는 공급사들의 값 중 팔 수 있는 가장 싼 옵션을 고른다. 금액이 같으면 `supplierId`가 사전순으로 앞선 것.
4. 팔 수 있는 옵션이 하나도 없는 숙소(값이 없거나 전부 품절)는 건너뛴다.
5. 20개가 찰 때까지 2 ~ 4를 되풀이한다. 지역의 끝에 닿으면 멈춘다.
6. `nextCursor`는 마지막으로 **살펴본** 숙소의 순위를 담는다. 실은 마지막 숙소가 아니다. 지역의 끝에 닿았으면 null.

규칙:

- 이 요청을 처리하는 동안 공급사를 부르지 않는다. 게이트웨이, 어댑터, 예산을 참조하지 않는다. 예외는 탐색 스레드 표시 `BrowseMarker`뿐이다(구조 규칙 R5).
- 끝이 아니면 항상 20개를 채운다. 한 요청이 살펴보는 숙소 수에 상한을 두지 않는다. 다만 살펴본 수를 지표(`metasearchlayer_list_scanned`)로 남긴다.
- `cursor`는 순위 정수를 Base64로 감싼 것이다. 클라이언트는 뜻을 몰라야 한다. 풀리지 않는 값이면 `400 BAD_CURSOR`.
- 같은 스크롤 안에서 같은 숙소가 두 번 실리지 않는다. 순위는 고정이고 커서는 살펴본 위치이기 때문이다.
- 스크롤 도중에 앞쪽 숙소의 값이 새로 채워져도 그 스크롤에는 나타나지 않는다. 받아들인 동작이다.
- 조회마다 수요를 기록한다: `SeenStays.touch(regionId, stay)` (07 문서).
- 요청 전체를 `BrowseMarker.during("list") { ... }` 안에서 처리한다(04 문서).
- 요청 헤더에 `X-Debug-Option: true`가 있으면 `price`에 `roomTypeId`, `optionId`, `rateType`을 더해 준다. 부하 스크립트가 결제 확인을 부르는 데 쓴다(08 문서). 헤더가 없으면 이 필드들은 응답에 없다.
- 표본 추출 대상이면 대조용 기록을 남긴다(08 문서).

## 2. 결제 확인

```
POST /api/checkout/quote
{ "supplierId": "S1", "propertyId": "p000123", "roomTypeId": "p000123-r02", "optionId": "p000123-r02-o03",
  "rateType": "A",
  "checkin": "2027-01-10", "nights": 2, "adults": 2, "children": 0,
  "displayedTotalMinor": 184000 }
```

```
200
{ "result": "MATCH" | "CHANGED" | "SOLD_OUT",
  "totalMinor": 184000,          // SOLD_OUT이면 null
  "currency": "KRW",
  "checkedAtMs": 1795889123456,
  "validUntilMs": 1795889183456 }    // 공급사가 유효 시간을 주지 않으면 null

503
{ "result": "UNVERIFIED", "reason": "NO_BUDGET" | "SUPPLIER_THROTTLED" | "SUPPLIER_FAILED" | "TIMEOUT",
  "retryAfterMs": 1000 }
```

오류: 본문이 틀리면 `400 BAD_REQUEST`, 모르는 공급사나 숙소면 `404`.

**동작**

1. 같은 (공급사, 옵션, 요금 유형, 조합)의 확인이 이 인스턴스에서 진행 중이면 그 결과를 함께 기다린다. 공급사 호출은 한 번이다.
2. 아니면 `SupplierGateway.priceCheck`를 부른다.
3. 결과:

| 게이트웨이 결과 | 응답 |
| --- | --- |
| `Ok`, `AVAILABLE`, 금액이 `displayedTotalMinor`와 같음 | `MATCH` |
| `Ok`, `AVAILABLE`, 금액이 다름 | `CHANGED`. `totalMinor`는 공급사의 값 |
| `Ok`, `SOLD_OUT` | `SOLD_OUT` |
| `NoBudget` | 503 `UNVERIFIED`, `NO_BUDGET` |
| `Throttled` | 503 `UNVERIFIED`, `SUPPLIER_THROTTLED` |
| `Failed(TIMEOUT)` | 503 `UNVERIFIED`, `TIMEOUT` |
| 그 밖의 `Failed` | 503 `UNVERIFIED`, `SUPPLIER_FAILED` |

4. `Ok`였다면 그 결과를 관측으로 바꿔 발행한다(`source = CHECKOUT`). 가격 확인은 옵션 하나만 알려 주므로, 발행하는 관측은 그 옵션 하나의 값만 고친다. 이것은 05 문서의 "요금 유형 단위로 통째로 갈아 끼운다"와 다르다. 1단계에서는 결제 확인 결과 중 **품절만** 발행한다(그 요금 유형의 `SOLD_OUT` 관측). 금액이 바뀐 경우는 발행하지 않고 다음 수집에 맡긴다. 옵션 단위 갱신은 2단계의 "실패 시 전체 재조회"와 함께 다시 정한다.
5. 발행이 실패해도 응답은 그대로 준다.
6. 모든 확인에 대해 대조용 기록을 남긴다(08 문서).

규칙:

- 확인하지 못한 가격으로 `MATCH`를 돌려주는 경로가 없어야 한다. 저장소의 값으로 대신 답하지 않는다.
- 1단계에서는 앞선 확인 결과를 재사용하지 않는다. 매 요청이 공급사에 묻는다(합쳐진 동시 요청은 예외). 유효 시간 안의 재사용은 4단계의 사전 확인에서 넣는다.
- 타임아웃은 `metasearchlayer.checkout.timeout-ms`(기본 5000).

## 3. 상태 확인

```
GET /actuator/health      Spring Boot 기본
GET /actuator/prometheus  지표
```

## 4. 테스트로 확인할 것

리스트:

| # | 상황 | 기대 |
| --- | --- | --- |
| A1 | 지역에 팔 수 있는 숙소가 50개 | 첫 응답 20개와 커서, 둘째 20개, 셋째 10개와 null 커서 |
| A2 | 순위 앞쪽 100개가 전부 값이 없음 | 첫 응답이 101번째부터 20개. 공급사 호출 0 |
| A3 | 한 숙소를 두 공급사가 팔고 값이 다름 | 싼 쪽의 공급사와 금액 |
| A4 | 숙소의 유일한 공급사가 품절 | 그 숙소는 실리지 않음 |
| A5 | 50페이지 연속 조회 | 중복 0. 끝이 아닌 응답은 모두 20개 |
| A6 | 저장소가 비어 있음 | 빈 `items`, null 커서. 200 |
| A7 | 요청 처리 중 | 게이트웨이와 어댑터의 가짜 구현이 한 번도 불리지 않음 |
| A8 | 깨진 커서 | 400 `BAD_CURSOR` |

결제 확인:

| # | 상황 | 기대 |
| --- | --- | --- |
| Q1 | 공급사 금액이 표시 금액과 같음 | `MATCH` |
| Q2 | 다름 | `CHANGED`와 공급사의 금액 |
| Q3 | 품절 | `SOLD_OUT`. `SOLD_OUT` 관측이 발행됨 |
| Q4 | 예산 없음 | 503 `UNVERIFIED` `NO_BUDGET`. 어댑터 호출 0 |
| Q5 | 공급사 시간 초과 | 503 `UNVERIFIED` `TIMEOUT` |
| Q6 | 같은 대상에 동시 요청 100개 | 게이트웨이 호출 1회. 100개 모두 같은 결과 |
| Q7 | 발행 실패 | 응답은 정상 |
