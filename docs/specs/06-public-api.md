# 06. 공개 API

패키지 `app.catalog`, `app.checkout`, `app.listwait`, `app.detail`, `app.partner`. 범위는 1단계와 2단계다.

- 1단계: 리스트(추천순)와 결제 확인.
- 2단계: 리스트 필터(1.1), 리스트 대기(1.2), 결제 실패 시 전체 재조회(2.1), 상세(4절), 서버 간 조회(5절). 상세의 재조회 자체는 [09 문서](09-detail-refetch.md)에 있다.
- 가격 정렬과 사전 확인(4단계)은 그 단계에서 더한다.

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

- 이 요청을 처리하는 동안 공급사를 부르지 않는다. 게이트웨이, 어댑터, 예산을 참조하지 않는다. 예외는 탐색 스레드 표시 `BrowseMarker`뿐이다(구조 규칙 R5). 2단계에서는 리스트 대기 인터페이스 `ListWait`(1.2)도 예외다. 그래도 요청 스레드는 게이트웨이를 부르지 않는다.
- 끝이 아니면 항상 20개를 채운다. 한 요청이 살펴보는 숙소 수에 상한을 두지 않는다. 다만 살펴본 수를 지표(`metasearchlayer_list_scanned`)로 남긴다.
- `cursor`는 순위 정수를 Base64로 감싼 것이다. 클라이언트는 뜻을 몰라야 한다. 풀리지 않는 값이면 `400 BAD_CURSOR`.
- 같은 스크롤 안에서 같은 숙소가 두 번 실리지 않는다. 순위는 고정이고 커서는 살펴본 위치이기 때문이다.
- 스크롤 도중에 앞쪽 숙소의 값이 새로 채워져도 그 스크롤에는 나타나지 않는다. 받아들인 동작이다.
- 조회마다 수요를 기록한다. 1단계는 `SeenStays.touch(regionId, stay)`, 2단계는 `DemandSignals.record`(07 문서 7절, 채널 `LIST`)를 부르고 `record`가 `touch`를 부른다.
- 요청 전체를 `BrowseMarker.during("list") { ... }` 안에서 처리한다(04 문서).
- 요청 헤더에 `X-Debug-Option: true`가 있으면 `price`에 `roomTypeId`, `optionId`, `rateType`을 더해 준다. 부하 스크립트가 결제 확인을 부르는 데 쓴다(08 문서). 헤더가 없으면 이 필드들은 응답에 없다.
- 표본 추출 대상이면 대조용 기록을 남긴다(08 문서). 2단계: 필터가 걸린 요청은 `ListSample`을 남기지 않는다(1.1).

### 1.1 필터 (2단계, 작업 2-11)

리스트에 파라미터 셋을 더한다. 모두 선택이고, 여럿을 주면 모두 만족하는 숙소만 남는다(AND).

| 파라미터 | 규칙 | 뜻 |
| --- | --- | --- |
| `stars` | 쉼표로 나눈 1 ~ 5의 정수. 중복은 무시 | `starRating`이 이 중 하나인 숙소 |
| `minReview` | 0.0 ~ 5.0의 수 | `reviewScore`가 이 값 이상인 숙소 |
| `subRegion` | 쉼표로 나눈 하위 지역 ID. 모두 `region`에 속해야 한다 | 이 중 하나에 속한 숙소 |

```
GET /api/properties?region=rg017&checkin=2027-01-10&nights=2&adults=2&stars=4,5&minReview=4.0&subRegion=rg017-s02,rg017-s05
```

오류: 값이 규칙을 벗어나거나 `region`에 속하지 않는 하위 지역이면 `400 BAD_REQUEST`.

동작:

- 필터는 카탈로그 값으로만 거른다(FR-4). 저장소를 읽기 **전에** 거른다. 거른 숙소 목록에 1절의 1 ~ 6을 그대로 한다.
- 커서는 걸러진 목록에서 마지막으로 살펴본 숙소의 순위다. 커서에 필터를 담지 않는다. 필터를 바꾼 클라이언트는 커서 없이 처음부터 부른다. 바뀐 필터에 옛 커서를 주면 서버는 그 순위 다음부터 새 필터로 이어 갈 뿐 오류로 보지 않는다.
- `metasearchlayer_list_scanned`는 저장소를 읽은 숙소 수다. 필터에서 걸러진 숙소는 세지 않는다. 필터가 없으면 1단계와 같은 값이다.
- 필터가 하나라도 걸린 요청은 대조용 기록 `ListSample`을 남기지 않는다. `ListSample`에는 필터가 없어(08 문서 1절, 형식은 바꾸지 않는다), 사후 대조가 지역 전체의 정답과 견주면 필터 때문에 빈 페이지를 리스트의 결함으로 잘못 센다. 따라서 Q1(`emptyListWithBookable`)과 `realtimeMatchRate`는 필터 없는 요청으로만 판정한다. `CoverageSnapshot`은 필터와 무관하게 (지역, 조합) 전체를 담으므로 그대로 남긴다.
- 가격대 필터(`minPrice`, `maxPrice`)는 저장소 값으로 거르는 것이라 정렬 인덱스와 함께 4단계에서 더한다.

하위 지역은 01 문서의 `PropertyInfo.subRegionId`와 `Catalog.subRegions(regionId)`를 쓴다. 숙소가 어느 하위 지역에 속하는지와 지역에 속한 하위 지역의 목록은 그 값에서 얻는다.

### 1.2 리스트 대기 (2단계, 작업 2-12)

1단계 실험 1-42(relaxed)에서 Q1이 실패했다. `listInclusionTop80`은 1.0이었지만 `emptyListWithBookable`이 17이었다(`docs/results/stage-1-runlog.md`). 처음 조회되는 (지역, 조합)은 저장소가 비어 있어, 팔 수 있는 숙소가 있는데도 첫 페이지가 빈 리스트로 나갔다. 수집 엔진은 조회된 뒤에야 그 조합을 대상으로 삼으므로(07 문서 1절) 첫 요청에는 늦다. 1-45(T1)에서도 같은 이유로 69건이 나왔다. 리스트 대기는 이 경우에만 공급사에 묻고 짧게 기다린다(FR-5).

**언제 기다리나.** 셋을 모두 만족할 때만이다.

1. 커서 없는 요청(첫 페이지)이다.
2. 1절의 동작(필터가 있으면 1.1을 적용한 것)으로 만든 첫 페이지가 비었다.
3. 그 (지역, 조합)에 최근에 **끝난** 채우기 기록(`listwait:` 키가 `DONE`이나 `FAILED`)이 없다. 키가 `RUNNING`이면 진행 중인 채우기에 합류해 기다린다.

설계는 "아무도 본 적 없는 조합"을 조건으로 적었다. 이 문서는 "첫 페이지가 비었음"으로 정한다. 이유: Q1이 막으려는 것이 빈 첫 페이지이고, 저장소에 이미 값이 있는 조합(시작 전에 미리 넣은 조합, 다른 인스턴스가 채운 조합)에 호출을 쓰지 않으며, 만료로 값이 사라진 조합(FR-25)도 같은 규칙으로 다시 채워진다.

**흐름.**

```
리스트 요청 스레드                         app.listwait 실행기 스레드
-----------------                         --------------------------
첫 페이지를 만듦 → 비었음
ListWait.await(region, stay, 필터, 상한) ─→ listwait: 키를 잡음 (SET NX)
                                           공급사마다, 요금 유형마다
                                             SupplierGateway.fetchRates(LIST_WAIT)
                                           관측 발행 (source = SYNC)
                                           저장소 반영 확인
  ← 끝났거나 상한에 닿으면 돌아옴 ←─────── 키를 DONE이나 FAILED로
첫 페이지를 다시 만듦 (저장소만 읽음)
응답
```

**인터페이스.**

```kotlin
/** app.listwait. 리스트가 부를 수 있는 유일한 공급사 쪽 기능이다. 부른 스레드에서 게이트웨이를 부르지 않는다. */
interface ListWait {
    /**
     * (지역, 조합)의 채우기를 시작하거나 진행 중인 것에 합류하고, 끝나거나 maxWait가 지나면 돌아온다.
     * 최근에 끝난 채우기 기록(DONE, FAILED)이 있으면 기다리지 않고 바로 RECENT를 돌려준다. 진행 중(RUNNING)이면 합류한다.
     * filter는 1.1의 필터. 채울 숙소를 고르는 데만 쓴다.
     */
    fun await(regionId: RegionId, stay: StayQuery, filter: ListFilter, maxWait: Duration): ListWaitOutcome
}

enum class ListWaitOutcome { FILLED, PARTIAL, TIMED_OUT, NO_BUDGET, FAILED, RECENT, DISABLED }
```

| 결과 | 뜻 |
| --- | --- |
| `FILLED` | 모든 호출이 끝났고 받은 값이 저장소에 반영됐다 |
| `PARTIAL` | 일부 호출만 `Ok`였다(나머지는 예산 없음이나 실패). `Ok`인 것은 반영됐다 |
| `TIMED_OUT` | 상한에 닿았다. 호출은 실행기에서 계속되고 결과는 나중에 반영된다 |
| `NO_BUDGET` | 모든 호출이 `NoBudget`이었다. 기다리지 않은 것과 같다 |
| `FAILED` | 모든 호출이 `Throttled`나 `Failed`였거나, 발행에 실패했거나, 실행기가 가득 찼거나, 임대를 잃었다 |
| `RECENT` | 최근에 끝난 채우기 기록(`DONE`, `FAILED`)이 있어 아무것도 하지 않았다 |
| `DISABLED` | `metasearchlayer.listwait.enabled=false` |

`ListFilter`는 1.1의 필터 값을 담는 `app.listwait`의 데이터 클래스다(`stars`, `minReview`, `subRegions`). 리스트는 `ListWait`과 이 두 타입만 참조한다(구조 규칙 R5).

**무엇을 채우나.** 필터를 적용한 지역의 숙소 목록을 순위순으로 놓고, 공급사마다 그 공급사가 파는 숙소를 앞에서부터 `batchSize`개까지 묶어 요금 유형마다 **한 번씩** 부른다. 한 번의 채우기가 쓰는 호출은 `Σ 공급사의 요금 유형 수`를 넘지 않는다. 예: S1(묶음 250, 요금 유형 2)만 있으면 호출 2번에 상위 250개. 묶음 크기가 1인 공급사는 가장 앞의 숙소 하나만 채운다. 첫 페이지가 비지 않게 하는 것이 목적이라 하나로도 충분하고, 나머지는 수집 엔진이 맡는다.

**언제 끝나나.** 실행기는 모든 호출을 동시에 내보낸다. `Ok`면 관측을 발행하고, 발행한 관측의 (공급사, 숙소, 조합, 요금 유형)마다 저장소의 그 요금 유형 버전이 발행한 버전 이상이 될 때까지 `metasearchlayer.listwait.reflect-poll-ms`마다 `PriceStore.getMany`로 확인한다. 모든 호출이 끝나고 반영이 확인되면 채우기가 끝난다. 반영 확인은 마지막 발행 뒤 `wait-cap-ms`까지만 한다. 그때까지 확인되지 않으면(반영기가 멈췄거나 밀림) 결과를 `TIMED_OUT`으로 끝내고 실행기 스레드와 `listwait:` 임대를 놓는다. 발행은 됐으므로 반영기가 살아나면 값은 저장소에 들어간다. 그래서 작업자 하나의 수명은 `fetch-timeout-ms + publish-timeout-ms(05 문서 3절) + wait-cap-ms`(기본 9초)를 넘지 않고, 반영기가 멈춰도 실행기가 막히지 않는다(상세 재조회도 같다, 09 문서 3절). 요청 스레드는 채우기가 끝나거나 `maxWait`가 지나면 돌아와 첫 페이지를 다시 만든다. 상한에 닿았을 때 요금 유형 하나라도 반영돼 있으면 그 값이 실린다. "상한 안에 채워진 것만 응답한다"는 이 뜻이다.

**규칙.**

- 대기의 상한 `maxWait`는 `metasearchlayer.listwait.wait-cap-ms`(기본 1000, 초안 값)다. 요청 도착부터가 아니라 첫 스캔이 끝난 때부터 잰다.
- 등급은 `LIST_WAIT`다. 몫과 남는 몫을 나눠 쓰는 규칙은 04 문서의 등급을 쓴다(작업 2-1). 이 문서는 몫을 정하지 않는다.
- 몫이 없으면 기다리지 않는다(FR-5, EC-6). 게이트웨이가 예산을 못 받으면 어댑터를 부르지 않고 곧바로 `NoBudget`을 돌려주므로, 모든 호출이 `NoBudget`이면 Redis 왕복 몇 번 만에 돌아온다.
- 관측의 `source`는 `SYNC`다. 리스트 대기는 수집을 앞당기는 것이라 새 출처를 두지 않는다(`ObservationSource`는 계약이다).
- 같은 (지역, 조합)의 채우기는 한 번이다. 이 인스턴스에서 진행 중이면 그 결과를 함께 기다린다. 다른 인스턴스가 잡은 `listwait:` 키가 `RUNNING`이면 새로 부르지 않고 키가 `DONE`이나 `FAILED`로 바뀌거나 상한에 닿을 때까지 `reflect-poll-ms`마다 키를 읽고 기다린다. 완료는 저장소 값이 아니라 키의 상태로 안다. 공급사가 같은 버전으로 답하면 `store_put`이 관측을 건너뛰어(05 문서 5절) 저장소 값이 바뀌지 않기 때문이다. 합류한 요청은 키에 적힌 `outcome`을 그대로 돌려받는다. 어느 인스턴스가 받은 요청이든 같은 원인이 지표에 남는다. 키가 사라졌으면 `FAILED`, 합류한 요청 자신의 상한에 먼저 닿으면 `TIMED_OUT`이다.
- 실행기는 `app.listwait` 안에 따로 둔다: 스레드 `metasearchlayer.listwait.threads`(기본 8), 대기열 64. 대기열이 차면 `FAILED`로 곧바로 돌아온다.
- 실행기 스레드에는 탐색 표시가 없다(`BrowseMarker`는 `ThreadLocal`이라 넘어가지 않는다). 요청 스레드에서는 게이트웨이가 불리지 않으므로 `metasearchlayer_gateway_calls_on_browse_total`은 0으로 남는다.
- 호출의 제한 시간은 `metasearchlayer.listwait.fetch-timeout-ms`(기본 5000)다. 상한보다 길다. 상한이 지나도 호출은 끝까지 가고 결과는 발행돼 다음 요청이 쓴다.
- 채운 조합은 `SeenStays.touch`로 이미 수집 대상이 돼 있다(1절). 일정 계산이 채우기의 반영보다 먼저 돌면 같은 숙소를 수집이 곧 한 번 더 물을 수 있다. 셀 하나 분량의 낭비이고 받아들인다.

**Redis 키.**

```
listwait:<regionId>:<stayKey>     string  "<state>|<token>|<startedAtMs>|<endedAtMs>|<outcome>"
                                           state = RUNNING | DONE | FAILED
                                           outcome = 소유자 실행의 ListWaitOutcome (FILLED | PARTIAL | TIMED_OUT | NO_BUDGET | FAILED). RUNNING이면 "-"
```

| 상태 | 언제 | TTL |
| --- | --- | --- |
| `RUNNING` | 채우기를 시작할 때 `SET NX`. 끝날 때까지 소유자가 연장 | `metasearchlayer.listwait.lease-ms`(기본 2000) |
| `DONE` | 결과가 `FILLED`, `PARTIAL`, 또는 발행은 됐으나 반영 확인이 상한에 닿은 `TIMED_OUT` | `metasearchlayer.listwait.refill-after-ms`(기본 600000) |
| `FAILED` | 결과가 `NO_BUDGET`이나 `FAILED` | `metasearchlayer.listwait.retry-after-ms`(기본 5000) |

키가 `DONE`이나 `FAILED`면 "최근에 끝난 채우기 기록이 있다"다. `RUNNING`은 기록이 아니라 진행 중인 채우기이고, 들어온 요청은 합류한다. 기록은 필터와 상관없이 (지역, 조합)마다 하나다. 필터 없이 채운 직후 좁은 필터의 첫 페이지가 비면 `RECENT`로 기다리지 않는다. 처음 들어오는 요청은 대개 필터가 없고(설계 3.5의 사용자 흐름), 필터마다 기록을 두면 필터 조합 수만큼 호출이 늘 수 있어서다. `DONE`의 TTL은 채웠는데도 팔 것이 정말 없는 조합(모두 품절)에 매번 호출을 쓰지 않게 한다. `FAILED`의 TTL은 공급사 중단 중에 요청마다 채우기를 다시 시도하지 않게 한다. 키의 임대와 끝내기는 09 문서 4절의 `flight:` 키와 같은 방식이다: `token`은 키를 잡은 실행마다 새로 만든 값(인스턴스 ID와 UUID)이고, 소유자는 대기열, 호출, 발행, 반영 확인 내내 `lease-ms ÷ 3`마다 `listwait_renew.lua`로 연장하며, 끝나면 `listwait_finish.lua`로 상태를 바꾼다. 두 스크립트 모두 `token`이 같을 때만 쓴다. 연장에 실패한 실행은 아직 공급사를 부르지 않았다면 부르지 않고 끝내고, 이미 불렀다면 결과는 발행하되 키를 건드리지 않는다. 남이 잡은 키의 상태를 덮어쓰지 않기 위해서다.

```
listwait_renew.lua    KEYS[1] = listwait:...   ARGV[1] = token  ARGV[2] = leaseMs                 반환: 1 | 0
listwait_finish.lua   KEYS[1] = listwait:...   ARGV[1] = token  ARGV[2] = 새 값  ARGV[3] = ttlMs   반환: 1 | 0
```

**불변식 I1과의 관계.** I1은 "리스트와 서버 간 조회는 공급사를 부르지 않는다"이고, 판정은 "처리 중 공급사 호출 0"이다(설계 1.3). 리스트 대기는 리스트 요청이 공급사 호출을 **일으키게** 하므로 이것을 이렇게 지킨다.

- 리스트 요청 스레드는 게이트웨이를 부르지 않는다. 컴파일 시점에는 구조 규칙 R5(`app.catalog`은 게이트웨이를 참조하지 않는다)와 R8(게이트웨이를 부르는 패키지 목록)이, 실행 시점에는 `metasearchlayer_gateway_calls_on_browse_total = 0`이 본다.
- 호출은 별도 패키지 `app.listwait`의 별도 실행기가 별도 등급 `LIST_WAIT`으로 한다. 이 등급의 몫이 리스트가 일으킬 수 있는 호출의 상한이다. 리스트 트래픽을 100배로 올려도 호출은 이 몫을 넘지 않는다(G1).
- 리스트가 응답하는 값은 여전히 저장소에서만 읽는다(FR-1, G3). 받은 값을 응답에 바로 싣지 않는다.
- 기다림에는 상한이 있다. 공급사가 모두 멈추면(T2) 어댑터가 연결 실패를 곧바로 돌려주고(03 문서의 `outage`는 연결을 끊는다), 이어 `listwait:` 키가 `FAILED`가 돼 같은 조합의 다음 요청은 기다리지 않는다.

**Q1과의 관계.** Q1은 "예약 가능한 숙소가 있는데 리스트가 비는 경우 0"을 요구하고, 08 문서는 이것을 `emptyListWithBookable`(첫 페이지인데 비었고 그 시각 `bookable`이 비지 않은 `ListSample` 수)로 잰다. 리스트 대기가 있으면 첫 페이지가 빌 조건에서 상위 숙소를 물어 채운 뒤 다시 읽으므로, 다음 넷 중 하나가 아니면 첫 페이지가 비지 않는다.

| 남는 경우 | 이유 | 줄이는 방법 |
| --- | --- | --- |
| `NO_BUDGET` | `LIST_WAIT` 몫이 바닥남. FR-5대로 기다리지 않음 | 몫 조정(04 문서, A5) |
| `TIMED_OUT` | 공급사 응답 + 반영이 상한보다 김 | 상한 조정 |
| 채운 숙소가 모두 팔 수 없음 | 묶음 크기가 작은 공급사만 파는 지역 | 수집 엔진에 맡김 |
| `RECENT` 중에 저장소 값이 사라짐 | 만료와 채우기 기록의 TTL이 어긋남 | `refill-after-ms`가 만료 기간보다 짧아 다음 채우기가 덮음 |

Q1은 엄격하게 센다. 위 표의 어느 이유로 남은 빈 첫 페이지도 Q1 위반이다. 판정은 필터 없는 요청의 `ListSample`로만 한다(필터가 걸린 요청은 `ListSample`을 남기지 않는다, 1.1). 원인은 판정에 쓰지 않고 지표 `metasearchlayer_list_wait_total{outcome}`(`TIMED_OUT`, `NO_BUDGET` 수)로 따로 남긴다. `ListSample`은 바꾸지 않는다.

S1의 지연(중앙값 400ms, p99 3s, 03 문서 프로필)과 상한 1초로 어림하면, 요금 유형 둘을 동시에 물어 둘 다 900ms를 넘길 확률은 3% 안팎이다. 상한 1초로는 `TIMED_OUT`이 0이 되지 않을 수 있고, 그만큼은 Q1 실패로 드러난다. 상한은 실험 결과를 보고 조정한다.

**지표** (08 문서에 더할 것):

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_list_wait_total` | counter | `outcome` | `ListWait.await`의 결과 |
| `metasearchlayer_list_wait_seconds` | histogram | - | 리스트 요청이 기다린 시간(`RECENT`, `DISABLED` 제외) |

`metasearchlayer_list_seconds`는 기다린 시간을 포함하고, NFR-1의 리스트 p95(300ms)는 이 지표로 판정한다. 대기한 요청도 사용자가 겪은 응답 시간이기 때문이다. 기다리지 않은 요청만의 응답 시간은 참고 지표 `metasearchlayer_list_nowait_seconds`(histogram, 라벨 없음)로 따로 둔다. 두 지표 모두 버킷 경계 0.3초를 둔다(08 문서 2.2).

**설정.**

```yaml
metasearchlayer:
  listwait:
    enabled: true
    wait-cap-ms: 1000
    fetch-timeout-ms: 5000
    reflect-poll-ms: 50
    threads: 8
    refill-after-ms: 600000
    retry-after-ms: 5000
    lease-ms: 2000
```

`enabled: false`면 `ListWait`은 늘 `DISABLED`를 돌려주고 1단계와 똑같이 동작한다. 1단계의 A6(빈 저장소면 빈 `items`)과 A7(처리 중 게이트웨이 호출 0)은 이 설정이거나 `ListWait`의 가짜가 아무것도 채우지 않는 조건의 테스트로 그대로 둔다. 기대는 바꾸지 않는다.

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

4. `Ok`였다면 그 결과를 관측으로 바꿔 발행한다(`source = CHECKOUT`). 가격 확인은 옵션 하나만 알려 주므로, 발행하는 관측은 그 옵션 하나의 값만 고친다. 이것은 05 문서의 "요금 유형 단위로 통째로 갈아 끼운다"와 다르다. 1단계에서는 결제 확인 결과 중 **품절만** 발행한다(그 요금 유형의 `SOLD_OUT` 관측). 금액이 바뀐 경우는 발행하지 않고 다음 수집에 맡긴다. 옵션 단위 갱신은 2단계의 "실패 시 전체 재조회"와 함께 다시 정한다. (2단계에서 정한 것은 2.1)
5. 발행이 실패해도 응답은 그대로 준다.
6. 모든 확인에 대해 대조용 기록을 남긴다(08 문서).

- 2단계: 요청 헤더 `X-Debug-Screen`(실험 전용, 08 문서 1.1)이 있으면 그 값을 `QuoteRecord.screenId`에 담는다. 헤더가 없으면 null이고 동작은 1단계와 같다. 응답에는 영향이 없다.

규칙:

- 확인하지 못한 가격으로 `MATCH`를 돌려주는 경로가 없어야 한다. 저장소의 값으로 대신 답하지 않는다.
- 1단계에서는 앞선 확인 결과를 재사용하지 않는다. 매 요청이 공급사에 묻는다(합쳐진 동시 요청은 예외). 유효 시간 안의 재사용은 4단계의 사전 확인에서 넣는다.
- 타임아웃은 `metasearchlayer.checkout.timeout-ms`(기본 5000).

### 2.1 실패 시 전체 재조회 (2단계, 작업 2-19)

결과가 `CHANGED`나 `SOLD_OUT`이면 그 숙소와 조합을 모든 공급사에서 다시 조회해 응답의 `refreshed`에 싣는다(FR-11, U2). 화면은 이것으로 객실 목록을 한 번에 새로 고친다. 같은 화면에서 낡은 값으로 다시 골라 두 번째로 실패하는 것을 막는다.

```
200
{ "result": "CHANGED",
  "totalMinor": 191000, "currency": "KRW",
  "checkedAtMs": 1795889123456, "validUntilMs": 1795889183456,
  "refreshed": { …4절 상세 응답과 같은 모양… } }      // MATCH면 null
```

| 결과 | `refreshed` |
| --- | --- |
| `MATCH` | null. 재조회하지 않는다 |
| `CHANGED`, `SOLD_OUT` | `DetailService.refreshAll(propertyId, stay)`의 결과(09 문서 6절)를 4절의 모양으로 |
| 503 `UNVERIFIED` | 필드 없음. 재조회하지 않는다. 공급사에 닿지 못했거나 예산이 없는 상태에서 또 묻지 않는다 |

규칙:

- 재조회는 `CHECKOUT` 등급이다(설계 3.6의 등급 표). 상세 재조회의 판단(바뀌었을 확률)과 클라이언트별 상한을 건너뛰고, 숙소를 파는 모든 공급사를 묻는다. 같은 대상의 재조회가 진행 중이면 합류한다(09 문서 4절).
- 기다림의 상한은 상세와 같은 `metasearchlayer.detail.wait-cap-ms`다. 상한을 넘거나 예산을 못 받은 공급사는 저장값으로 싣고, 그 공급사의 `refetch`에 이유를 적는다. 재조회가 실패해도 `refreshed`는 null이 아니다. 저장값이 하나도 없으면 `suppliers`가 빈 배열이다.
- 재조회가 응답 시간을 늘리는 것은 실패 응답(`CHANGED`, `SOLD_OUT`)뿐이다. `MATCH`의 응답 시간은 1단계와 같다.
- 결과 판정(`MATCH`/`CHANGED`/`SOLD_OUT`)은 여전히 가격 확인 결과로만 한다. `refreshed`는 판정에 쓰지 않는다. 저장소의 값으로 `MATCH`를 답하는 경로는 여전히 없다.
- 1단계 4항의 "옵션 단위 갱신"은 하지 않기로 정한다. `CHANGED`의 가격 확인 결과는 여전히 발행하지 않는다. 이어지는 전체 재조회가 요금 유형 단위의 관측을 발행해 저장소를 갈아 끼우므로 옵션 단위 관측이 필요 없다. 1단계의 품절 발행(Q3)은 그대로 둔다.
- 전체 재조회는 대조용 기록(`QuoteRecord`)의 형식을 바꾸지 않는다. 2단계에 더해지는 `screenId`, `checkedAtMs`는 08 문서 1.1의 것이고 전체 재조회와 무관하다. `refreshed`는 `DetailSample`을 남기지 않는다.

`checkout`은 `app.detail`의 `DetailService`를 참조한다. `app.checkout`이 `PriceStore`를 알지 못한다는 1단계의 성질(저장값으로 답하는 경로가 없음)은 유지된다. `refreshed`의 값은 `app.detail`이 저장소에서 읽어 만든다.

## 3. 상태 확인

```
GET /actuator/health      Spring Boot 기본
GET /actuator/prometheus  지표
```

### 3.1 지역 목록 (5단계, 작업 5-3)

```
GET /api/regions
```

데모 화면의 홈과 필터가 쓴다(`docs/demo-design.md` Q1). 카탈로그만 읽는다. 저장소, 게이트웨이, 수요 신호를 부르지 않는다.

```json
{
  "regions": [
    { "regionId": "rg001", "propertyCount": 812, "subRegions": ["rg001-s01", "rg001-s02"] }
  ]
}
```

- `regions`는 `Catalog.regions()` 순서, `subRegions`는 `Catalog.subRegions(regionId)` 순서(01 문서).
- 지역 이름은 없다. 카탈로그가 이름을 갖지 않는다. 화면은 `regionId`를 그대로 보인다.
- 오류: 없음(카탈로그는 메모리에 있다).
- 탐색 표시를 단다(`/api/regions`도 탐색 화면이다). 구조 규칙 R5는 `app.catalog`에 그대로 적용된다.

| # | 상황 | 기대 |
| --- | --- | --- |
| RG1 | 시드 카탈로그(지역 10) | 지역 10개, 각 `propertyCount`의 합이 숙소 수, `subRegions`가 카탈로그와 같음 |
| RG2 | 요청 처리 중 | 저장소, 게이트웨이, 수요 신호의 가짜가 한 번도 불리지 않음 |

## 4. 상세 (2단계, 작업 2-13)

숙소 하나, 조합 하나의 공급사별 객실과 옵션이다. 2-13은 저장값으로만 응답한다. 공급사를 다시 묻는 판단과 실행(2-14 ~ 2-18)은 [09 문서](09-detail-refetch.md)다. 이 절은 HTTP의 모양과 저장값을 응답으로 바꾸는 규칙만 정한다.

```
GET /api/properties/{propertyId}?checkin=<yyyy-MM-dd>&nights=<1..7>&adults=<1..8>&children=<0..6>
```

파라미터의 규칙은 리스트와 같다. `region`과 `cursor`는 없다.

```
200
{ "propertyId": "p000123", "name": "…", "starRating": 4, "reviewScore": 4.3,
  "suppliers": [
    { "supplierId": "S1",
      "available": true,
      "confirmedAtMs": 1795889123456,
      "refetch": "NOT_NEEDED",
      "rooms": [
        { "roomTypeId": "p000123-r02",
          "options": [
            { "optionId": "p000123-r02-o03", "rateType": "A", "totalMinor": 184000, "currency": "KRW",
              "confirmedAtMs": 1795889123456 } ] } ] } ] }
```

| 필드 | 뜻 |
| --- | --- |
| `suppliers` | 그 숙소를 파는 공급사 중 저장값이 있는 것. `supplierId` 사전순 |
| `available` | `SupplierStay.available`(05 문서 7절) |
| `confirmedAtMs` | `SupplierStay.confirmedAt`. 요금 유형별 확인 시각 중 가장 이른 것 |
| `refetch` | 이 요청에서 그 공급사를 다시 물었는지와 결과. 값은 09 문서 3절. 2-13에서는 늘 `NOT_NEEDED` |
| `rooms` | 팔 수 있는 옵션을 객실별로 묶은 것. `roomTypeId` 사전순. 품절이면 빈 배열 |
| `options` | `totalMinor` 오름차순, 같으면 `optionId` 사전순 |
| `options[].confirmedAtMs` | 그 옵션이 속한 요금 유형의 `requestedAt` |

오류: 파라미터가 틀리면 `400 BAD_REQUEST`, 모르는 숙소면 `404 UNKNOWN_PROPERTY`, 저장소에 닿지 않으면 `503 STORE_UNAVAILABLE`.

규칙:

- 저장값은 `PriceStore.get(propertyId, stay, 그 숙소의 공급사들)`로 한 번에 읽는다.
- 요금 유형이 여럿인 공급사에서 일부 유형만 저장돼 있으면 있는 것만 싣는다(05 문서 7절).
- 같은 객실이 요금 유형 A와 B에 다 나오면 한 `roomTypeId` 아래에 함께 싣고 `rateType`으로 가른다.
- 저장값이 없는 공급사는 싣지 않는다. 저장값이 하나도 없으면 200과 빈 `suppliers`다.
- 설계의 옵션별 `available`은 두지 않는다. 저장소는 팔 수 있는 옵션만 담고(05 문서 4절) 품절은 요금 유형 단위라서, 옵션별 값은 늘 true다. 공급사 단위의 `available`로 대신한다.
- 리스트가 싣는 가격은 이 응답에서 같은 공급사의 가장 싼 옵션과 같은 값이다. 둘 다 같은 저장값을 같은 규칙(`SupplierStay.cheapest`)으로 읽는다(G3, U3).
- 상세 요청에는 탐색 표시를 달지 않는다. 상세는 공급사 호출을 일으킬 수 있는 화면이다(I1의 "상세는 상한 시간 안에 응답"). 리스트의 `BrowseMarkerFilter`는 경로가 정확히 `/api/properties`일 때만 표시를 달므로 `/api/properties/{id}`에는 달리지 않는다.
- 조회마다 수요 신호를 남긴다(FR-7). 기록하는 인터페이스와 채널 가중치는 07 문서(작업 2-6)를 따른다. 채널은 `detail`이다. (07 문서의 인터페이스 이름이 정해지면 그것을 쓴다)
- 실험 전용 헤더 `X-Debug-Screen`이 있는 요청은 응답을 만든 뒤 대조용 기록 `DetailSample`을 남긴다. `X-Debug-Listed`가 있으면 리스트에서 본 가격을 함께 담는다. 형식과 규칙은 08 문서 1.1. 헤더가 없으면 기록을 남기지 않는다. 기록은 응답을 늦추거나 실패시키지 않고, 헤더 값이 형식에 맞지 않아도 요청은 실패하지 않는다.

**지표**: `metasearchlayer_detail_seconds`(histogram, 라벨 `refetched`(`true`, `false`): 그 요청이 재조회를 하나라도 시작하거나 합류했는지). 버킷 경계는 08 문서 2.2(0.3초와 `(wait-cap-ms + 100) ÷ 1000`초). 재조회 지표는 09 문서 8절.

## 5. 서버 간 조회 (2단계, 작업 2-10)

다른 서비스가 숙소 여럿의 가격을 한 번에 묻는다. 응답 시한 안에 저장소에 있는 값만 싣고, 없는 것은 가격 없이 답한다. 공급사 호출을 일으키지 않는다(FR-6, I1, G1).

```
POST /api/partner/availability
{ "propertyIds": ["p000123", "p000456"],
  "checkin": "2027-01-10", "nights": 2, "adults": 2, "children": 0 }
```

| 필드 | 필수 | 규칙 |
| --- | --- | --- |
| `propertyIds` | 예 | 1 ~ 20개. 중복이 없어야 한다 |
| `checkin`, `nights`, `adults`, `children` | `children`만 아니오 | 리스트와 같다 |

```
200
{ "items": [
    { "propertyId": "p000123",
      "price": { "supplierId": "S1", "totalMinor": 184000, "currency": "KRW", "confirmedAtMs": 1795889123456 } },
    { "propertyId": "p000456", "price": null } ] }
```

오류: 본문이 틀리면 `400 BAD_REQUEST`, 저장소에 닿지 않으면 `503 STORE_UNAVAILABLE`.

동작:

1. `propertyIds`를 카탈로그에서 찾는다. 모르는 숙소는 `price: null`로 싣는다. 오류로 보지 않는다(상대 쪽 목록에 지난 ID가 섞일 수 있다).
2. 아는 숙소를 `PriceStore.getMany`로 한 번에 읽는다.
3. 숙소마다 리스트의 1절 3항과 같은 규칙으로 가장 싼 옵션을 고른다. 팔 수 있는 옵션이 없으면(값이 없거나 전부 품절) `price: null`.
4. `items`는 요청의 순서대로, 요청한 숙소 수만큼 싣는다.

규칙:

- 응답 시한은 `metasearchlayer.partner.deadline-ms`(기본 500)다. 저장소 읽기를 시한 안에 기다리고, 시한을 넘기면 읽기를 기다리지 않고 200과 모두 `price: null`로 답한다. 시한을 지키는 것이 FR-6의 요구이고, 가격 없음은 상대가 이미 다루는 응답이다. 넘긴 횟수는 지표로 센다.
- 저장소가 예외로 실패하면 리스트와 같게 `503 STORE_UNAVAILABLE`이다. 시한 초과와 다르게 다루는 이유: 시한 초과는 일시적인 느림이고, 예외는 저장소가 멈춘 것이라 리스트도 같은 상태다(EC-12).
- 공급사를 부르지 않는다. 게이트웨이, 어댑터, 예산, `app.listwait`, `app.detail`을 참조하지 않는다. 예외는 `BrowseMarker`다(구조 규칙 R7). 리스트 대기와 상세 재조회를 타지 않는다(설계 3.9, EC-5).
- 요청 전체를 `BrowseMarker.during("partner") { ... }` 안에서 처리한다. 표시는 `app.partner`의 요청 필터가 경로 `/api/partner/availability`에만 단다.
- 가격의 모양은 리스트의 `price`와 같다. 설계의 `total`, `confirmedAt`을 1단계 응답의 이름(`totalMinor`, `currency`, `confirmedAtMs`)에 맞췄다. 디버그 헤더는 받지 않는다.
- 수요 신호를 남긴다. 채널은 `partner`다. 인터페이스와 가중치는 07 문서(작업 2-6)를 따른다. `SeenStays.touch`는 부르지 않고, 수요 신호도 수집 대상을 만들지 않는다(07 문서 7절. 설계 T3의 "서버 간 조회가 일으킨 공급사 호출 0").

**지표** (08 문서에 더할 것):

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_partner_seconds` | histogram | - | 응답 시간. 버킷 경계 `deadline-ms ÷ 1000`초(08 문서 2.2) |
| `metasearchlayer_partner_items_total` | counter | `priced`(`true`, `false`) | 응답한 숙소 수. 가격 응답률(설계 3.3)의 원천 |
| `metasearchlayer_partner_deadline_missed_total` | counter | - | 시한을 넘겨 모두 null로 답한 요청 |

**설정.**

```yaml
metasearchlayer:
  partner:
    deadline-ms: 500
```

## 6. 테스트로 확인할 것

리스트:

| # | 상황 | 기대 |
| --- | --- | --- |
| A1 | 지역에 팔 수 있는 숙소가 50개 | 첫 응답 20개와 커서, 둘째 20개, 셋째 10개와 null 커서 |
| A2 | 순위 앞쪽 100개가 전부 값이 없음 | 첫 응답이 101번째부터 20개. 공급사 호출 0 |
| A3 | 한 숙소를 두 공급사가 팔고 값이 다름 | 싼 쪽의 공급사와 금액 |
| A4 | 숙소의 유일한 공급사가 품절 | 그 숙소는 실리지 않음 |
| A5 | 50페이지 연속 조회 | 중복 0. 끝이 아닌 응답은 모두 20개 |
| A6 | 저장소가 비어 있음 | 빈 `items`, null 커서. 200 |
| A7 | 요청 처리 중 | 게이트웨이와 어댑터의 가짜가 한 번도 불리지 않음 |
| A8 | 깨진 커서 | 400 `BAD_CURSOR` |

A6과 A7은 리스트 대기가 꺼졌거나(`metasearchlayer.listwait.enabled=false`) `ListWait`의 가짜가 아무것도 채우지 않는 조건에서 본다(1.2 끝).

리스트 필터 (2-11):

| # | 상황 | 기대 |
| --- | --- | --- |
| A9 | `stars=4,5` | 4성과 5성만 실림. 끝이 아니면 20개 |
| A10 | `minReview=4.0` | 평점 4.0 이상만 실림. 4.0인 숙소도 실림 |
| A11 | `subRegion`에 하위 지역 둘 | 두 하위 지역의 숙소만 실림 |
| A12 | 필터 셋을 함께 줌 | 셋을 모두 만족하는 숙소만 실림 |
| A13 | 필터에 맞고 팔 수 있는 숙소가 15개뿐 | 15개와 null 커서 |
| A14 | 필터를 준 채 50페이지 연속 조회 | 중복 0. 끝이 아닌 응답은 모두 20개 |
| A15 | 필터에 걸러진 숙소 | 저장소에서 읽지 않음(가짜 저장소가 받은 숙소 ID에 없음). `metasearchlayer_list_scanned`에 세지 않음 |
| A16 | `stars=6`, `minReview=5.5`, 다른 지역의 하위 지역 | 400 `BAD_REQUEST` |
| A17 | 필터가 걸린 첫 페이지 요청이 표본 대상 | `ListSample`을 남기지 않음. `CoverageSnapshot`은 남김. 필터 없는 요청은 1단계대로 남김 |

리스트 대기 (2-12). `ListWait`의 실제 구현과 가짜 게이트웨이, Redis 테스트 베이스로 본다:

| # | 상황 | 기대 |
| --- | --- | --- |
| W1 | 빈 저장소, 첫 페이지. 가짜 게이트웨이가 200ms 뒤 `Ok` | 응답의 `items`가 비지 않음. 실린 숙소가 모두 채운 숙소 중에 있음. 결과 `FILLED` |
| W2 | 가짜 게이트웨이가 상한보다 늦게 응답 | 응답 시간이 첫 스캔 + 상한 + 100ms 이하. 결과 `TIMED_OUT`. 늦게 온 결과는 그 뒤 저장소에 반영됨 |
| W3 | 가짜 게이트웨이가 `NoBudget` | 결과 `NO_BUDGET`. 어댑터 호출 0. 빈 `items`. 응답 시간이 대기 없는 경우 + 50ms 이하 |
| W4 | 저장소에 값이 있어 첫 페이지가 비지 않음 | `ListWait`이 불리지 않음. 게이트웨이 호출 0 |
| W5 | 커서를 준 요청의 페이지가 빔 | `ListWait`이 불리지 않음 |
| W6 | 같은 (지역, 조합)의 첫 페이지 요청 100개가 동시에 | 게이트웨이 호출이 (공급사 × 요금 유형) 수만큼만. 100개 모두 같은 숙소를 실음 |
| W7 | `DONE` 기록이 남은 조합의 첫 페이지가 또 빔 | 결과 `RECENT`. 게이트웨이 호출 0 |
| W8 | 가짜 게이트웨이가 `Failed` | 결과 `FAILED`가 실패 즉시 돌아옴. `retry-after-ms` 안의 같은 조합은 `RECENT`, 지난 뒤에는 다시 채움 |
| W9 | 기다리는 리스트 요청 | 가짜 게이트웨이가 기록한 호출 스레드가 요청 스레드가 아님. `metasearchlayer_gateway_calls_on_browse_total` 0 |
| W10 | 공급사 둘: 묶음 250·요금 유형 2, 묶음 1·요금 유형 1 | 호출 3번. 첫 공급사는 그 공급사가 파는 상위 250개, 둘째는 상위 1개 |
| W11 | 요금 유형 A는 100ms, B는 상한보다 늦게 응답 | A의 값으로 채운 숙소가 실림. 결과 `TIMED_OUT` |
| W12 | `stars=5` 필터로 빈 첫 페이지 | 5성 숙소 중 상위를 채움 |
| W13 | 채우기의 호출 | 등급 `LIST_WAIT`, 관측의 `source`가 `SYNC` |
| W14 | 다른 인스턴스가 잡은 `RUNNING` 키가 있음 | `RECENT`가 아니라 합류함. 게이트웨이 호출 0. 저장소 값이 그대로여도 키가 끝난 상태가 되면 키의 `outcome`으로 돌아와 다시 읽음 |
| W15 | 실행기 대기열이 가득 참 | 결과 `FAILED`가 곧바로 돌아옴 |
| W16 | 소유자가 연장하는 동안 TTL을 여러 번 넘기는 느린 채우기 | 키가 사라지지 않음. 다른 인스턴스가 새로 부르지 않음 |
| W17 | 연장에 실패한(키를 남이 다시 잡은) 실행이 끝남 | 남의 키의 상태를 바꾸지 않음. 아직 부르기 전이었다면 게이트웨이 호출 0 |
| W18 | 발행은 됐는데 반영기가 멈춤 | 소유자 실행이 마지막 발행 + `wait-cap-ms` 뒤 `TIMED_OUT`으로 끝나고 키가 `DONE`(`outcome` `TIMED_OUT`). 실행기 스레드가 풀림 |
| W19 | 다른 인스턴스의 채우기가 `NO_BUDGET`으로 끝남 / `PARTIAL`로 끝남 | 합류한 요청이 `NO_BUDGET` / `PARTIAL`을 돌려받음 |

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

결제 실패 시 전체 재조회 (2-19). `DetailService`를 가짜로 바꿔서:

| # | 상황 | 기대 |
| --- | --- | --- |
| Q8 | `CHANGED` | `refreshed`에 `refreshAll`이 돌려준 값. `refreshAll`이 (숙소, 조합)으로 한 번 불림 |
| Q9 | `SOLD_OUT` | `refreshed`가 채워짐 |
| Q10 | `MATCH` | `refreshed`가 null. `refreshAll` 호출 0 |
| Q11 | 503 `UNVERIFIED` | 본문에 `refreshed`가 없음. `refreshAll` 호출 0 |
| Q12 | `refreshAll`이 상한에 닿아 저장값을 돌려줌 | `refreshed`가 null이 아니고 그 공급사의 `refetch`가 `TIMED_OUT`. `result`는 가격 확인 결과 그대로 |
| Q13 | 같은 대상에 `CHANGED`가 나오는 동시 요청 100개 (실제 `DetailService`, 가짜 게이트웨이) | 재조회의 게이트웨이 호출이 (공급사 × 요금 유형)당 1회 |

상세 (2-13):

| # | 상황 | 기대 |
| --- | --- | --- |
| H1 | 두 공급사가 값을 가짐 | 두 공급사가 `supplierId` 순으로, 객실별로 묶인 옵션과 함께 |
| H2 | 한 공급사는 품절 | 그 공급사는 `available` false, 빈 `rooms` |
| H3 | 값이 없는 공급사 | 응답에 없음 |
| H4 | 요금 유형 A와 B에 같은 객실 | 한 `roomTypeId` 아래 두 `rateType`의 옵션 |
| H5 | 정렬 | 객실은 `roomTypeId` 순, 옵션은 금액 순, 같으면 `optionId` 순 |
| H6 | 같은 저장값으로 리스트와 상세를 부름 | 리스트의 `price`가 상세의 같은 공급사 가장 싼 옵션과 같음 |
| H7 | 모르는 숙소 / 틀린 파라미터 / 저장소에 닿지 않음 | 404 `UNKNOWN_PROPERTY` / 400 `BAD_REQUEST` / 503 `STORE_UNAVAILABLE` |
| H8 | 상세 요청 처리 중 | 탐색 표시가 달리지 않음 |

서버 간 조회 (2-10):

| # | 상황 | 기대 |
| --- | --- | --- |
| N1 | 20개 중 12개만 저장값이 있음 | 20개 모두 요청 순서대로. 8개는 `price: null` |
| N2 | 품절만 있는 숙소 | `price: null` |
| N3 | 모르는 숙소 ID | 그 숙소는 `price: null`. 200 |
| N4 | 0개, 21개, 중복 ID | 400 `BAD_REQUEST` |
| N5 | 가짜 저장소가 시한보다 늦게 답함 | 시한 + 50ms 안에 200. 모두 `price: null`. `metasearchlayer_partner_deadline_missed_total` 증가 |
| N6 | 저장소가 예외 | 503 `STORE_UNAVAILABLE` |
| N7 | 요청 처리 중 | 게이트웨이, 어댑터, `ListWait`, `DetailService`의 가짜가 한 번도 불리지 않음. 탐색 표시 `partner`가 달림 |
| N8 | 같은 저장값으로 리스트와 서버 간 조회를 부름 | 같은 숙소의 공급사와 금액이 같음 |
| N9 | 숙소 20개 | 저장소 왕복 1회 |

## 7. 설계와 다르게 정한 것

| 설계 | 이 문서 | 이유 |
| --- | --- | --- |
| 리스트 대기는 "아무도 본 적 없는 조합"에서 (FR-5) | 첫 페이지가 비었고 최근에 끝난 채우기 기록이 없을 때 (1.2) | Q1이 막으려는 것이 빈 첫 페이지다. 값이 이미 있는 조합에 호출을 쓰지 않고, 만료된 조합도 같은 규칙으로 다룬다 |
| 리스트의 `occupancy`, `filter=` 파라미터 (3.5) | `adults`, `children`, 그리고 필터별 파라미터 `stars`, `minReview`, `subRegion` | 1단계가 이미 `adults`, `children`으로 정했다. 필터마다 검증 규칙이 달라 따로 받는 것이 오류를 정확히 알린다 |
| 서버 간 조회의 `price: { total, confirmedAt }` | 리스트의 `price`와 같은 모양 | 같은 값을 같은 이름으로 내야 리스트와 대조하기 쉽다(G3) |
| 상세의 옵션별 `available` | 공급사별 `available`과 `refetch`, 옵션별 `rateType` | 저장소의 품절은 요금 유형 단위다. `refetch`는 재조회 여부를 원인별 분석(U3)에 쓴다 |
| 결제 확인의 옵션 단위 갱신 (1단계 2절 4항에서 미룸) | 하지 않음. 전체 재조회가 요금 유형 단위로 갈아 끼움 | 2.1 |
