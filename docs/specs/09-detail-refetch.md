# 09. 상세 재조회

패키지 `app.detail`. 범위는 2단계: 재조회 판단(작업 2-14), 실행(2-15), 합치기(2-16), 끼워 싣기(2-17), 클라이언트별 상한(2-18), 그리고 결제 확인이 쓰는 전체 재조회(2-19). 상세 API의 HTTP 모양과 저장값을 응답으로 바꾸는 규칙은 06 문서 4절, 결제 확인의 `refreshed`는 06 문서 2.1이다.

상세는 탐색 화면 중 유일하게 공급사 호출을 일으킬 수 있다. 그래도 응답 시간은 공급사에 묶이지 않는다. 상한 시간까지만 기다리고, 넘거나 몫이 없으면 저장값으로 답한다(I1의 "상세는 상한 시간 안에 응답", FR-8).

## 1. 흐름

```
상세 요청 스레드                                 app.detail 재조회 실행기
--------------                                 --------------------
저장값 읽기 (PriceStore.get)
공급사마다 판단 (2절) → 재조회 대상
  대상마다: 진행 중이면 합류 (4절)
           아니면 클라이언트 상한 확인 (5절)
                  flight 키를 잡음 (SET NX) ───→ 끼워 실을 숙소를 꺼냄 (6절)
                                                요금 유형마다 fetchRates(DETAIL)
                                                관측 발행 (source = DETAIL)
                                                저장소 반영 확인
  ← 모두 끝나거나 상한에 닿으면 ←──────────────── flight 키를 DONE이나 FAILED로
저장값 다시 읽기
응답 (06 문서 4절의 모양, 공급사별 refetch)
```

받은 값을 응답에 바로 싣지 않는다. 결과는 이벤트 로그를 거쳐 저장소에 반영되고, 요청은 반영된 값을 다시 읽어 답한다(설계 3.9의 5항). 그래서 상세에서 다시 물은 값은 곧바로 리스트와 서버 간 조회에도 보인다(G3).

## 2. 판단 (작업 2-14)

공급사마다 따로 판단한다. 대상 공급사는 그 숙소를 파는 공급사(`PropertyInfo.suppliers`) 전부다.

| 저장값 | 판단 |
| --- | --- |
| 없음 (`PriceStore.get`의 맵에 없음) | 재조회 대상 |
| 능력 선언의 요금 유형 중 저장되지 않은 것이 있음 | 재조회 대상 |
| 있음, `p > 기준` | 재조회 대상 |
| 있음, `p ≤ 기준` | 대상 아님. `refetch = NOT_NEEDED` |

```
p = 1 − exp(−Δ × age)
age = 지금 − SupplierStay.confirmedAt        (초)
Δ   = (공급사, 숙소, 조합)의 초당 변경 빈도 추정
기준 = metasearchlayer.detail.recheck-threshold  (기본 0.1, 초안 값)
```

- `Δ`는 07 문서의 변경 빈도 추정(작업 2-7)에서 읽는다. 관측이 적은 대상은 07 문서가 공급사 평균을 돌려준다. 이 문서는 아래 모양의 읽기만 가정한다. 이름과 모양은 07 문서가 정한 것을 따른다.

```kotlin
/** 07 문서(2-7)가 내놓는다. 추정이 없으면 공급사 평균, 그것도 없으면 설정의 기본값을 돌려준다. 공급사를 부르지 않는다. */
interface ChangeRates {
    fun perSecond(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): Double
}
```

- 품절인 저장값도 같은 식으로 판단한다. 재고가 다시 생길 수 있다(EC-8).
- `age`의 기준 시각은 `SupplierStay.confirmedAt`(요금 유형 중 가장 이른 확인 시각)이다. 요금 유형 하나라도 낡으면 그 공급사 전체를 다시 묻는다.
- 판단은 저장소와 `ChangeRates`만 읽는다. 대상이 하나도 없으면 공급사 호출 없이 저장값으로 곧바로 답한다(NFR-1의 "다시 묻지 않을 때 p95 300ms").
- 화면이 상세가 열려 있는 동안 30초마다 다시 부르는 것(FR-9)은 같은 API를 같은 규칙으로 부르는 것이다. 서버에 따로 둘 것이 없다.

## 3. 실행 (작업 2-15)

재조회 대상 공급사 하나마다 재조회 하나다. 한 재조회는 그 공급사의 요금 유형마다 `SupplierGateway.fetchRates`를 한 번씩 부른다. 실을 숙소는 대상 숙소와 끼워 실을 숙소(6절)다.

- 등급은 `DETAIL`이다(결제 확인의 전체 재조회는 `CHECKOUT`, 7절). 몫과 받는 방법은 04 문서의 등급을 쓴다(작업 2-1). 이 문서는 몫을 정하지 않는다.
- 재조회는 `app.detail` 안의 실행기에서 돈다: 스레드 `metasearchlayer.detail.refetch-threads`(기본 32), 대기열 256. 대기열이 차면 그 재조회는 곧바로 `FAILED`다. 요청 스레드는 게이트웨이를 부르지 않는다. 상한에 닿은 요청이 호출을 버리지 않고 돌아오기 위해서다.
- 요금 유형별 호출은 동시에 내보낸다. 호출의 제한 시간 `RateRequest.timeout`은 `metasearchlayer.detail.fetch-timeout-ms`(기본 5000)다. 상한보다 길다. 상한이 지나도 호출은 끝까지 가고 결과는 발행돼 다음 요청과 리스트가 쓴다.
- `Ok`면 관측을 발행한다(`source = DETAIL`). 끼워 실은 숙소의 관측도 함께 발행한다.
- 발행한 관측 중 **대상 숙소**의 것에 대해, 저장소의 그 요금 유형 버전이 발행한 버전 이상이 될 때까지 `metasearchlayer.detail.reflect-poll-ms`(기본 50)마다 `PriceStore.get`으로 확인한다. 모든 요금 유형이 반영되면 그 재조회가 끝난다. 끼워 실은 숙소의 반영은 기다리지 않는다. 반영 확인은 발행 뒤 `wait-cap-ms`까지만 하고, 그래도 확인되지 않으면 발행은 된 것이므로 `REFRESHED`로 끝낸다(반영기가 늦을 뿐이다, EC-14). 그때까지 기다린 요청은 이미 상한에 닿아 `TIMED_OUT`이다.
- 요청은 요청을 받은 때부터 `metasearchlayer.detail.wait-cap-ms`(기본 1000, 초안 값)까지 기다린다. 공급사가 여럿이면 재조회들을 동시에 진행하고 같은 상한을 함께 쓴다. 상한에 닿으면 끝나지 않은 재조회를 두고 돌아온다.
- 돌아온 뒤 저장값을 다시 한 번 읽어 응답을 만든다. 저장값이 없는 공급사는 응답에서 뺀다(설계 3.9의 6항).

공급사별 `refetch` 값 (06 문서 4절의 응답 필드):

| 값 | 뜻 | 응답에 실리는 것 |
| --- | --- | --- |
| `NOT_NEEDED` | 판단에서 대상이 아님 | 저장값 |
| `REFRESHED` | 모든 요금 유형이 `Ok`이고 대상 숙소의 관측이 저장소에 반영됨 | 새로 반영된 값 |
| `TIMED_OUT` | 상한에 닿음 | 저장값(그때까지 반영된 요금 유형은 새 값) |
| `NO_BUDGET` | 요금 유형 중 하나라도 `NoBudget` | 저장값. 다른 유형의 `Ok`는 반영된 만큼 |
| `THROTTLED` | 요금 유형 중 하나라도 `Throttled` | 같음 |
| `FAILED` | `Failed`, 발행 실패, 실행기가 가득 참, `Ok`인데 대상 숙소의 관측이 없음 | 같음 |
| `CLIENT_CAP` | 클라이언트별 상한에 걸려 새 재조회를 시작하지 않음 (5절) | 저장값 |

여러 이유가 겹치면 표의 아래쪽이 아니라 `NO_BUDGET`, `THROTTLED`, `FAILED` 순으로 앞선 것을 적는다. `Ok`인데 대상 숙소의 관측이 없는 것은 방언 A처럼 응답에 없는 숙소를 품절로 볼 수 없는 공급사에서 일어난다. 저장값을 바꾸지 않는다(FR-22).

규칙:

- 예산을 못 받으면 기다리지 않는다(EC-6). 게이트웨이는 예산이 없으면 어댑터를 부르지 않고 곧바로 `NoBudget`을 돌려주므로, 그 재조회는 Redis 왕복 몇 번 만에 끝난다.
- 공급사가 모두 멈추면(T2, EC-7) 어댑터가 연결 실패를 곧바로 돌려주거나 상한에 닿는다. 어느 쪽이든 응답은 상한 + 100ms 안에 저장값으로 나간다(NFR-1).
- 발행이 실패하면 받은 값을 버리고 `FAILED`로 저장값을 싣는다. 설계 EC-13은 "받은 값을 그 요청에만 쓴다"인데, Kafka 중단은 3단계의 E3에서 다루므로 그때 더한다. 2단계에서 그 경로를 넣으면 저장소를 거치지 않는 응답 경로가 하나 더 생긴다.

## 4. 합치기 (작업 2-16)

같은 (숙소, 공급사, 조합)의 재조회는 한 번이다. 이미 진행 중이면 새로 부르지 않고 그 결과를 기다린다(FR-10).

**Redis 키.**

```
flight:{<pid>}:<sid>:<stayKey>     string  "<startedAtMs>|<state>"   state = RUNNING | DONE | FAILED
```

| 상태 | 언제 | TTL |
| --- | --- | --- |
| `RUNNING` | 재조회를 시작할 때 `SET NX` | `fetch-timeout-ms + wait-cap-ms` |
| `DONE` | 결과가 `REFRESHED` | `wait-cap-ms` |
| `FAILED` | 결과가 `NO_BUDGET`, `THROTTLED`, `FAILED` | `wait-cap-ms` |

`startedAtMs`는 키를 잡은 인스턴스의 시계(`Clock`)로 잰 시작 시각이다.

순서:

1. 이 인스턴스의 진행 중 표(`ConcurrentHashMap<(pid, sid, stayKey), CompletableFuture<결과>>`)에 있으면 그 `CompletableFuture`를 기다린다.
2. 없으면 `flight:` 키를 `SET NX`로 잡는다. 잡으면 재조회를 시작하고 표에 넣는다. 끝나면 키의 상태를 바꾸고 표에서 뺀다.
3. 못 잡으면 다른 인스턴스(또는 끝난 지 얼마 안 된 재조회)의 것이다. 새로 부르지 않고 `reflect-poll-ms`마다 저장값과 키를 읽는다.
   - 저장값의 모든 요금 유형 `requestedAt`이 키의 `startedAtMs` 이상이면 `REFRESHED`로 끝낸다.
   - 키가 `FAILED`거나 사라졌으면 `FAILED`로 끝낸다.
   - 상한에 닿으면 `TIMED_OUT`.

규칙:

- 합류한 요청은 클라이언트별 상한을 쓰지 않는다(5절). 호출을 늘리지 않기 때문이다.
- 등급이 다른 요청끼리도 합친다. 결제 확인의 전체 재조회(`CHECKOUT`)가 진행 중인 상세 재조회(`DETAIL`)에 합류할 수 있고 그 반대도 된다.
- 설계는 `flight:` 키의 TTL을 상한 시간으로 적었다. 이 문서는 `RUNNING`의 TTL을 `fetch-timeout-ms + wait-cap-ms`로 정한다. 공급사 응답이 상한보다 늦을 때(S1의 p99는 3초) TTL이 먼저 끝나면 같은 대상을 또 묻게 되기 때문이다. 끝난 뒤 `wait-cap-ms` 동안 키를 남기는 것은, 반영되기 전에 도착한 요청이 저장값을 낡았다고 판단해 또 묻는 것을 막기 위해서다.
- `DONE` 키가 남아 있는 동안 도착한 요청은 2절에서 이미 새 값을 보고 대상에서 빠지거나, 아직 반영 전이면 3의 규칙으로 기다린다. 어느 쪽이든 새 호출이 없다.
- 끼워 실은 숙소에는 `flight:` 키를 두지 않는다. 그 숙소의 상세가 같은 때 열리면 따로 물을 수 있다. 드물고, 키를 늘리면 끼워 싣기가 합치기와 얽힌다.
- Redis에 닿지 않아 키를 잡지 못하면 재조회를 시작하지 않고 `FAILED`로 저장값을 싣는다. 이때는 저장소도 같은 Redis라 대개 503이 먼저 난다.

D3(같은 상세를 1,000명이 동시에 봄)에서 공급사 호출은 재조회 주기당 요금 유형 수만큼이다.

## 5. 클라이언트별 상한 (작업 2-18)

한 클라이언트가 분당 일으킬 수 있는 새 재조회의 수에 상한을 둔다(EC-17). 넓게 긁는 트래픽이 `DETAIL` 몫을 혼자 쓰지 못하게 한다.

```
refetch-cap:<clientId>:<epochMinute>     string  정수. INCR, TTL 120초
```

- `clientId`는 `X-Client-Id` 헤더다(08 문서 1절). 없으면 `anonymous`이고, 헤더 없는 클라이언트는 모두 한 상한을 나눠 쓴다. 64자를 넘으면 앞 64자만 쓴다.
- `epochMinute`은 `Clock`의 epoch 밀리초를 60000으로 나눈 몫이다. 예산이 아니므로 Redis 시각을 쓰지 않는다.
- 상한은 `metasearchlayer.detail.client-refetch-per-minute`(기본 20, 초안 값)다. 상세 하나를 열어 두면 30초마다 다시 부르므로(FR-9) 분당 2번, 상세 여러 개를 오가는 사람도 이 안에 든다.
- **세는 단위는 요청이다.** 판단(2절)과 합치기(4절)를 거쳐 새로 시작할 재조회가 하나 이상 남은 요청이면 `INCR`을 한 번 한다. 공급사 수만큼 세지 않는다. 결과가 상한을 넘으면 그 요청은 새 재조회를 하나도 시작하지 않고 해당 공급사에 `CLIENT_CAP`을 적는다. 합류한 재조회는 그대로 기다린다.
- 새 재조회가 없는 요청(모두 `NOT_NEEDED`이거나 합류)은 세지 않는다.
- Redis에 닿지 않으면 상한을 넘은 것으로 본다. 공급사 호출을 늘리는 쪽으로 틀리지 않게 한다.
- 결제 확인의 전체 재조회(7절)는 이 상한을 쓰지 않는다. 결제 실패에서만 일어나고 그 수는 결제 확인 수에 묶여 있다.
- 서버 간 조회는 이 경로를 타지 않는다(06 문서 5절).

## 6. 끼워 싣기 (작업 2-17)

공급사의 묶음 크기가 1보다 크면, 재조회 호출의 빈자리에 같은 조합에서 수집 마감이 가까운 숙소를 끼워 싣는다(FR-10). 호출 수를 늘리지 않고 저장소를 더 채운다.

- 끼워 싣는 수는 `min(batchSize − 1, metasearchlayer.detail.piggyback-max)`다. `piggyback-max`의 기본은 49(초안 값)다. 설계는 "응답 시간을 해치지 않는 범위, 측정으로 정한다"고 적었고, 2단계 실험에서 이 값을 바꿔 가며 상세의 재조회 응답 시간을 본다.
- `batchSize`가 1인 공급사에서는 끼워 싣지 않는다. 수집 대기열도 건드리지 않는다.
- 숙소는 07 문서의 수집 대기열(`items:{<sid>}:<stayKey>`)에서 마감이 이른 순으로 **꺼낸다**. 꺼내야 수집 워커가 같은 숙소를 곧 또 묻지 않는다. 꺼내는 일과 되돌리는 일은 `app.sync`가 아래 인터페이스로 내놓는다. 이름과 모양은 07 문서가 정한 것을 따른다.

```kotlin
/** app.sync가 내놓는다. 07 문서 4절의 sync_pop.lua와 되돌리기를 감싼 것이다. */
interface PiggybackQueue {
    /**
     * 조합의 수집 대기열에서 마감이 이른 숙소를 count개까지 꺼낸다. 꺼낸 것에 exclude가 섞여 있으면
     * 그것은 돌려주지 않고 버린다(어차피 이번 호출에 실린다). 대기열이 없으면 빈 목록.
     */
    fun take(supplierId: SupplierId, stay: StayQuery, count: Int, exclude: PropertyId): List<PropertyId>

    /** take로 꺼낸 숙소를 07 문서 4절의 "되돌리기"와 같이 다시 넣는다. */
    fun giveBack(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>)
}
```

- 재조회의 요금 유형 중 하나라도 `Ok`가 아니면 꺼낸 숙소를 모두 `giveBack`한다. 수집 워커의 되돌리기(07 문서 4절)와 같은 규칙이다. 모두 `Ok`면 되돌리지 않는다. 다음 일정 계산이 새 `confirmedAt`으로 마감을 정한다.
- 그 조합이 수집 대상이 아니면(대기열이 없음) 끼워 싣지 않는다. 대상 숙소만 싣는다.
- 대상 숙소 자신의 마감을 뒤로 미는 것은 이 문서의 일이 아니다. 상세와 결제로 관측된 대상의 마감을 미루는 것은 07 문서의 일정 계산(작업 2-9)이 관측의 `source`를 보고 한다.
- 끼워 실은 숙소의 관측은 대상 숙소와 같은 호출의 결과라 `source = DETAIL`이다.

## 7. 결제 확인의 전체 재조회 (작업 2-19)

```kotlin
/** app.detail. 상세 API와 결제 확인(06 문서 2.1)이 쓴다. */
interface DetailService {
    /** 상세(06 문서 4절). 2절의 판단, 5절의 상한을 거쳐 필요한 공급사만 다시 묻는다. 등급 DETAIL. */
    fun detail(propertyId: PropertyId, stay: StayQuery, clientId: String): DetailView

    /** 결제 실패 뒤 전체 재조회. 판단과 클라이언트 상한을 건너뛰고 숙소를 파는 모든 공급사를 다시 묻는다. 등급 CHECKOUT. */
    fun refreshAll(propertyId: PropertyId, stay: StayQuery): DetailView
}

data class DetailView(
    val property: PropertyInfo,
    val suppliers: List<SupplierDetail>,     // supplierId 사전순. 저장값이 없는 공급사는 없다
)

data class SupplierDetail(
    val stay: SupplierStay,                  // 05 문서 7절. 응답을 만들 때 다시 읽은 저장값
    val refetch: RefetchOutcome,
)

enum class RefetchOutcome { NOT_NEEDED, REFRESHED, TIMED_OUT, NO_BUDGET, THROTTLED, FAILED, CLIENT_CAP }
```

- 모르는 숙소면 `detail`과 `refreshAll` 모두 `UnknownProperty` 예외를 던진다. 저장소에 닿지 않으면 `StoreUnavailable` 예외다. HTTP로 바꾸는 것은 컨트롤러의 일이다(06 문서 4절).
- `refreshAll`도 합치기(4절)와 끼워 싣기(6절)를 그대로 한다. 기다림의 상한도 `wait-cap-ms`다.
- `DetailView`를 06 문서 4절의 JSON으로 바꾸는 함수는 `app.detail`에 하나만 둔다. 상세 API와 결제 확인의 `refreshed`가 같은 모양이어야 하기 때문이다.

## 8. 지표

08 문서에 더할 것:

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_detail_refetch_total` | counter | `sid`, `class`(`DETAIL`, `CHECKOUT`), `outcome`(`RefetchOutcome`), `joined`(`true`, `false`) | 공급사별 판단과 재조회의 결과. 상세 재조회율(설계 3.3) = `outcome != NOT_NEEDED`이고 `joined = false`인 것 ÷ `class = DETAIL` 전체 |
| `metasearchlayer_detail_refetch_wait_seconds` | histogram | - | 재조회가 있었던 상세 요청이 기다린 시간 |
| `metasearchlayer_detail_piggyback_items` | histogram | `sid` | 재조회 호출 하나에 끼워 실은 숙소 수 |
| `metasearchlayer_detail_client_capped_total` | counter | - | 클라이언트별 상한에 걸린 요청 |

상세 응답 시간 `metasearchlayer_detail_seconds`는 06 문서 4절.

## 9. 설정

```yaml
metasearchlayer:
  detail:
    recheck-threshold: 0.1
    wait-cap-ms: 1000
    fetch-timeout-ms: 5000
    reflect-poll-ms: 50
    refetch-threads: 32
    piggyback-max: 49
    client-refetch-per-minute: 20
```

초안 값들(`recheck-threshold`, `wait-cap-ms`, `piggyback-max`, `client-refetch-per-minute`)은 실험 A5(3단계)와 2단계 실험에서 바꿔 가며 잰다. 설계 3.13의 실험 설정 `detail: { recheck_threshold, wait_cap, repoll }` 중 앞의 둘이 이 설정으로 간다. `repoll`(30초)은 부하 스크립트의 값이다.

## 10. 구조

- `app.detail`은 `SupplierGateway`를 부를 수 있는 패키지다(구조 규칙 R8). 어댑터와 예산을 직접 참조하지 않는다.
- `app.detail`은 `app.catalog`, `app.partner`, `app.listwait`를 참조하지 않는다.
- `app.detail`이 참조하는 07 문서 쪽 인터페이스는 `PiggybackQueue`와 `ChangeRates`뿐이다. 둘을 둘 패키지는 07 문서가 정한다.
- `app.checkout`은 `DetailService`, `DetailView`와 JSON 변환 함수만 참조한다.

## 11. 테스트로 확인할 것

게이트웨이, `ChangeRates`, `PiggybackQueue`, `ObservationPublisher`를 가짜로 바꾸고, 저장소와 `flight:`·`refetch-cap:` 키는 Redis 테스트 베이스로 본다. 반영은 가짜 발행기가 받은 관측을 테스트 안에서 `PriceStoreWriter`로 바로 쓰는 것으로 대신한다. 시간은 고정 시계를 쓰되, 상한을 재는 테스트는 짧은 상한(예: 200ms)으로 실제 대기를 허용한다.

판단 (2-14):

| # | 상황 | 기대 |
| --- | --- | --- |
| K1 | `Δ`가 시간당 0.05, 확인한 지 10초 (`p` ≈ 0.00014) | 게이트웨이 호출 0. `NOT_NEEDED` |
| K2 | `Δ`가 시간당 0.05, 확인한 지 3시간 (`p` ≈ 0.14) | 재조회 대상. 게이트웨이 호출 |
| K3 | 저장값 없음 | 재조회 대상 |
| K4 | 요금 유형 A, B 중 B만 저장값 없음 | 재조회 대상. A와 B를 모두 부름 |
| K5 | `p`가 기준과 정확히 같음 | 대상 아님 |
| K6 | 저장값이 품절이고 `p > 기준` | 재조회 대상 |
| K7 | 공급사 둘 중 하나만 낡음 | 낡은 공급사만 부름. 다른 쪽은 `NOT_NEEDED` |

실행 (2-15):

| # | 상황 | 기대 |
| --- | --- | --- |
| K8 | 가짜 게이트웨이가 100ms 뒤 `Ok` | `REFRESHED`. 응답의 값이 새 관측의 값. 관측의 `source`가 `DETAIL`, 등급이 `DETAIL` |
| K9 | 가짜 게이트웨이가 상한보다 늦게 `Ok` | 응답 시간이 상한 + 100ms 이하. `TIMED_OUT`, 저장값. 늦게 온 관측은 그 뒤 발행됨 |
| K10 | 가짜 게이트웨이가 `NoBudget` | `NO_BUDGET`, 저장값. 어댑터 호출 0. 응답 시간이 대기 없는 경우 + 50ms 이하 |
| K11 | `Throttled` / `Failed` | `THROTTLED` / `FAILED`, 저장값 |
| K12 | 저장값이 없고 재조회가 실패 | 그 공급사가 응답에 없음 |
| K13 | 발행이 실패 | `FAILED`, 저장값. 받은 값을 응답에 싣지 않음 |
| K14 | 실행기 대기열이 가득 참 | `FAILED`가 곧바로. 응답 시간이 대기 없는 경우 + 50ms 이하 |
| K15 | `Ok`인데 대상 숙소의 관측이 없음 | `FAILED`, 저장값이 바뀌지 않음 |
| K16 | 재조회 중인 상세 요청 | 가짜 게이트웨이가 기록한 호출 스레드가 요청 스레드가 아님 |

합치기 (2-16):

| # | 상황 | 기대 |
| --- | --- | --- |
| K17 | 같은 대상에 동시 요청 1,000개 | 게이트웨이 호출이 요금 유형 수만큼. 1,000개 모두 같은 `refetch`와 같은 값 |
| K18 | 다른 인스턴스가 잡은 `RUNNING` 키만 있고 그 뒤 저장값이 새로 반영됨 | 게이트웨이 호출 0. `REFRESHED` |
| K19 | 다른 인스턴스의 키가 `FAILED`로 바뀜 | 다음 확인에서 곧바로 돌아옴. `FAILED`, 저장값 |
| K20 | `DONE` 키가 남았고 저장값은 아직 반영 전 | 게이트웨이 호출 0. 반영되면 `REFRESHED` |
| K21 | 상세 재조회 중에 같은 대상의 `refreshAll` | 게이트웨이 호출이 늘지 않음 |

끼워 싣기 (2-17):

| # | 상황 | 기대 |
| --- | --- | --- |
| K22 | 묶음 250, 대기열에 같은 조합 숙소 100개 | 호출 하나에 대상 + 49개. 끼워 실은 숙소의 관측이 저장소에 반영됨 |
| K23 | 묶음 1 | `PiggybackQueue.take` 호출 0. 호출에 대상만 |
| K24 | 대기열에 대상 숙소가 섞여 있음 | 대상이 호출에 한 번만 실림 |
| K25 | 요금 유형 B가 `Failed` | 꺼낸 숙소가 모두 `giveBack`됨 |
| K26 | 대기열이 없음 | 대상만 싣고 정상 진행 |

클라이언트별 상한 (2-18):

| # | 상황 | 기대 |
| --- | --- | --- |
| K27 | 상한 3, 한 클라이언트가 같은 분에 새 재조회를 일으키는 요청 4번 | 넷째는 `CLIENT_CAP`, 저장값. 게이트웨이 호출이 세 요청 분량 |
| K28 | 그 클라이언트가 막힌 뒤 다른 클라이언트 | 영향 없음 |
| K29 | 다음 분 | 다시 재조회 |
| K30 | 상한에 닿은 클라이언트가 진행 중인 재조회의 대상을 요청 | 합류함. `CLIENT_CAP`이 아님 |
| K31 | 공급사 셋이 낡은 상세를 한 번 요청 | 카운터가 1 오름 |
| K32 | `NOT_NEEDED`만 나오는 요청 | 카운터가 오르지 않음 |
| K33 | `refreshAll` | 판단을 건너뛰고 모든 공급사를 `CHECKOUT` 등급으로 부름. 카운터가 오르지 않음 |

## 12. 설계와 다르게 정한 것

| 설계 | 이 문서 | 이유 |
| --- | --- | --- |
| `flight:` 키의 TTL은 상한 시간 (3.6) | `RUNNING`은 `fetch-timeout-ms + wait-cap-ms`, 끝난 뒤 `wait-cap-ms` 동안 상태를 남김 | 4절. 공급사가 상한보다 늦을 때 같은 대상을 다시 묻지 않게 |
| Kafka 중단 시 받은 값을 그 요청에만 씀 (EC-13) | 2단계에서는 저장값으로 답함 | 3절. 3단계 E3에서 더한다 |
| 클라이언트별 분당 "재조회 유발 수" (3.9) | 새 재조회를 시작하는 요청 하나를 1로 셈. 합류와 결제 확인의 전체 재조회는 세지 않음 | 5절. 호출을 늘리는 것만 막는다 |
| 끼워 싣는 수는 측정으로 정함 (3.9) | 초안 기본값 49로 시작하고 설정으로 바꿈 | 2단계 실험에서 잰다 |
