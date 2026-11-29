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
age = 지금 − 확인 시각                        (초, 아래 "확인 시각")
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
- 요금 유형 하나라도 낡으면 그 공급사 전체를 다시 묻는다.

**확인 시각.** 요금 유형마다 저장소의 `RateTypeStay.requestedAt`을 쓰고, 그중 가장 이른 것을 그 공급사의 확인 시각으로 쓴다. 공급사가 바뀌지 않은 값을 같은 버전으로 다시 주면 `store_put`이 값은 그대로 두고 확인 시각만 늦춘다(05 문서 5절, 2단계). 그래서 재조회가 성공하면 값이 바뀌지 않았어도 나이가 줄어 같은 대상을 곧바로 또 묻지 않는다.

처음 초안에는 성공한 확인 시각을 따로 담는 키를 이 패키지에 두었다. 같은 문제가 수집 경로(07 문서 3절의 다음 마감 `confirmedAt + 주기`)에도 있어, 05 문서의 `store_put`에서 함께 푸는 쪽으로 바꿨다.

- 판단은 저장소와 `ChangeRates`만 읽는다. 대상이 하나도 없으면 공급사 호출 없이 저장값으로 곧바로 답한다(NFR-1의 "다시 묻지 않을 때 p95 300ms").
- 화면이 상세가 열려 있는 동안 30초마다 다시 부르는 것(FR-9)은 같은 API를 같은 규칙으로 부르는 것이다. 서버에 따로 둘 것이 없다.

## 3. 실행 (작업 2-15)

재조회 대상 공급사 하나마다 재조회 하나다. 한 재조회는 그 공급사의 요금 유형마다 `SupplierGateway.fetchRates`를 한 번씩 부른다. 실을 숙소는 대상 숙소와 끼워 실을 숙소(6절)다.

- 등급은 `DETAIL`이다(결제 확인의 전체 재조회는 `CHECKOUT`, 7절). 몫과 받는 방법은 04 문서의 등급을 쓴다(작업 2-1). 이 문서는 몫을 정하지 않는다.
- 재조회는 `app.detail` 안의 실행기에서 돈다: 스레드 `metasearchlayer.detail.refetch-threads`(기본 32), 대기열 256. 대기열이 차면 그 재조회는 곧바로 `FAILED`다. 요청 스레드는 게이트웨이를 부르지 않는다. 상한에 닿은 요청이 호출을 버리지 않고 돌아오기 위해서다.
- 요금 유형별 호출은 동시에 내보낸다. 호출의 제한 시간 `RateRequest.timeout`은 `metasearchlayer.detail.fetch-timeout-ms`(기본 5000)다. 상한보다 길다. 상한이 지나도 호출은 끝까지 가고 결과는 발행돼 다음 요청과 리스트가 쓴다.
- `Ok`면 관측을 발행한다(`source = DETAIL`). 끼워 실은 숙소의 관측도 함께 발행한다.
- 발행한 관측 중 **대상 숙소**의 것에 대해, 저장소의 그 요금 유형이 "버전이 발행한 버전보다 크거나, 버전이 같고 `requestedAt`이 발행한 관측의 `requestedAt` 이상"이 될 때까지 `metasearchlayer.detail.reflect-poll-ms`(기본 50)마다 `PriceStore.get`으로 확인한다. 모든 요금 유형이 반영되면 그 재조회가 끝난다. 끼워 실은 숙소의 반영은 기다리지 않는다. 반영 확인은 발행 뒤 `wait-cap-ms`까지만 하고, 그래도 확인되지 않으면 발행은 된 것이므로 `REFRESHED`로 끝낸다(반영기가 늦을 뿐이다, EC-14). 그때까지 기다린 요청은 이미 상한에 닿아 `TIMED_OUT`이다.
- 요청은 요청을 받은 때부터 `metasearchlayer.detail.wait-cap-ms`(기본 1000, 초안 값)까지 기다린다. 공급사가 여럿이면 재조회들을 동시에 진행하고 같은 상한을 함께 쓴다. 상한에 닿으면 끝나지 않은 재조회를 두고 돌아온다.
- 돌아온 뒤 저장값을 다시 한 번 읽어 응답을 만든다. 저장값이 없는 공급사는 응답에서 뺀다(설계 3.9의 6항).

**요청 하나의 마감 (2단계 바탕 실험 뒤 더함).** NFR-1의 "상한 + 100ms 안에 응답"을 구조로 보장한다. 요청을 받은 때를 `t0`라 하면:

- 마감 `D = t0 + wait-cap-ms`, 꼬리 마감 `D' = D + metasearchlayer.detail.tail-ms`(기본 50).
- 요청 스레드가 Redis를 부르는 모든 단계(첫 저장값 읽기, 판단의 `ChangeRates` 읽기, 합치기의 `flight` 읽기와 `SET NX`, 클라이언트 상한의 `INCR`, 두 번째 읽기)는 남은 시간(`D' − 지금`)을 제한 시간으로 쓴다. 그 단계가 제한 시간 안에 끝나지 않으면 그 단계를 건너뛴 것으로 본다: 재조회 시작 전이면 재조회를 시작하지 않고 그 공급사는 `TIMED_OUT`, 두 번째 읽기면 첫 읽기 값으로 응답한다.
- 재조회를 기다리는 것은 `D`까지다. 두 번째 읽기는 `D'`까지만 기다리고, 넘으면 첫 읽기 값(과 그때까지 받은 반영)으로 응답한다.
- 요청 하나가 `wait-cap-ms + 100ms`를 넘으면 단계별 경과 시간을 경고 로그 `[detail] 상한 초과: requestId= elapsedMs= stages=`로 남긴다. 프로세스 전체가 멈춘 경우(GC 등)는 이 보장 밖이고, 이 로그로 원인을 가린다.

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

- 예산을 못 받으면 기다리지 않는다(EC-6). 게이트웨이는 예산이 없으면 어댑터를 부르지 않고 곧바로 `NoBudget`을 돌려준다. **요금 유형 중 하나라도 `NoBudget`이면 그 공급사의 재조회는 다른 요금 유형의 호출을 기다리지 않고 곧바로 `NO_BUDGET`으로 끝난다.** 이미 나간 호출은 실행기에서 끝까지 가서 발행된다(상한이 지난 호출과 같다). **기다리는 요청에 `NO_BUDGET`을 돌려주는 것과 재조회 실행이 끝나는 것은 다르다:** 합치기(4절)의 진행 중 기록은 나간 호출과 발행이 모두 끝날 때까지 `RUNNING`으로 두고 임대도 계속 늘린다. 끝나면 결과를 `NO_BUDGET`으로 적는다. 그 사이에 온 요청은 새 재조회를 시작하지 않고 합류한다(같은 대상에 호출이 겹치지 않게). 2단계 바탕 실험에서 한 유형은 `NoBudget`, 다른 유형은 실제 호출인 경우가 흔했고, 결과는 `NO_BUDGET`인데 호출이 끝날 때까지 기다려 765ms까지 걸렸다.
- 공급사가 모두 멈추면(T2, EC-7) 어댑터가 연결 실패를 곧바로 돌려주거나 상한에 닿는다. 어느 쪽이든 응답은 상한 + 100ms 안에 저장값으로 나간다(NFR-1).
- 발행이 실패하면 받은 값을 버리고 `FAILED`로 저장값을 싣는다. 설계 EC-13은 "받은 값을 그 요청에만 쓴다"인데, Kafka 중단은 3단계의 E3에서 다루므로 그때 더한다. 2단계에서 그 경로를 넣으면 저장소를 거치지 않는 응답 경로가 하나 더 생긴다.

## 4. 합치기 (작업 2-16)

같은 (숙소, 공급사, 조합)의 재조회는 한 번이다. 이미 진행 중이면 새로 부르지 않고 그 결과를 기다린다(FR-10).

**Redis 키.**

```
flight:{<pid>}:<sid>:<stayKey>     string  "<state>|<token>|<startedAtMs>|<endedAtMs>|<reason>"
                                           state = RUNNING | DONE | FAILED
                                           reason = NO_BUDGET | THROTTLED | FAILED (FAILED일 때, 또는 RUNNING의 이른 결과(아래). 아니면 "-")
                                           endedAtMs = RUNNING이면 "-"
```

| 상태 | 언제 | TTL |
| --- | --- | --- |
| `RUNNING` | 재조회를 시작할 때 `SET NX`. 끝날 때까지 소유자가 연장 | `metasearchlayer.detail.flight-lease-ms`(기본 2000) |
| `DONE` | 결과가 `REFRESHED` | `wait-cap-ms` |
| `FAILED` | 결과가 `NO_BUDGET`, `THROTTLED`, `FAILED` | `wait-cap-ms` |

- `token`은 키를 잡은 실행마다 새로 만든 값(인스턴스 ID와 UUID)이다. 키의 소유자를 가린다.
- `startedAtMs`, `endedAtMs`는 키를 잡은 인스턴스의 시계(`Clock`)로 잰 시각이다.
- `DONE`은 소유자가 결과를 발행했고, 3절의 반영 확인(버전과 확인 시각 비교)을 마쳤거나 그 확인의 상한에 닿았다는 뜻이다.

**임대.** `RUNNING`의 TTL은 짧게 두고 소유자가 연장한다. 재조회 한 번의 수명(실행기 대기열, 호출 최대 `fetch-timeout-ms`, 발행 최대 `publish-timeout-ms`(05 문서 3절), 반영 확인 최대 `wait-cap-ms`)은 기본값으로 10초를 넘을 수 있고 대기열에서 얼마나 머물지는 정해져 있지 않아, 고정 TTL로는 위를 막을 수 없기 때문이다.

- 소유자는 키를 잡은 때부터 끝낼 때까지 `flight-lease-ms ÷ 3`마다 `detail_flight_renew.lua`로 연장한다.
- 끝낼 때는 `detail_flight_finish.lua`로 상태를 바꾼다.
- 두 스크립트 모두 키의 `token`이 자기 것일 때만 쓴다. 키가 사라졌거나 남이 다시 잡았으면 0을 돌려주고 아무것도 바꾸지 않는다.
- 연장에 실패한 실행은 아직 게이트웨이를 부르기 전이면 부르지 않고 `FAILED`로 끝낸다(합류한 이 인스턴스의 요청에도 `FAILED`). 이미 불렀다면 받은 결과는 발행하되 키는 건드리지 않는다. 원래 실행이 늦게 끝나도 새로 잡은 실행의 상태를 덮어쓰지 않는다.
- 소유 인스턴스가 죽으면 연장이 멈추고 `flight-lease-ms` 뒤 키가 사라져 다른 요청이 다시 잡을 수 있다.

```
detail_flight_renew.lua
  KEYS[1] = flight:{<pid>}:<sid>:<stayKey>
  ARGV[1] = token
  ARGV[2] = leaseMs
  ARGV[3] = earlyReason   "-" | "NO_BUDGET". RUNNING인 채로 reason 필드만 바꾼다(아래 "이른 결과")
  반환: 1(연장함) | 0(키가 없거나 token이 다름)

detail_flight_finish.lua
  KEYS[1] = flight:{<pid>}:<sid>:<stayKey>
  ARGV[1] = token
  ARGV[2] = 새 값 ("DONE|..." 또는 "FAILED|...")
  ARGV[3] = ttlMs
  반환: 1(바꿈) | 0(키가 없거나 token이 다름)
```

순서:

1. 이 인스턴스의 진행 중 표(`ConcurrentHashMap<(pid, sid, stayKey), CompletableFuture<결과>>`)에 있으면 그 `CompletableFuture`를 기다린다.
2. 없으면 `flight:` 키를 `SET NX`로 잡는다. 잡으면 재조회를 시작하고 표에 넣는다. 끝나면 키의 상태를 바꾸고 표에서 뺀다.
3. 못 잡으면 다른 인스턴스(또는 끝난 지 얼마 안 된 재조회)의 것이다. 새로 부르지 않고 `reflect-poll-ms`마다 키를 읽는다.
   - 키가 `DONE`이면 `REFRESHED`로 끝낸다.
   - 키가 `FAILED`면 키의 `reason`(`NO_BUDGET`, `THROTTLED`, `FAILED`)으로 끝낸다. 키가 사라졌으면 `FAILED`.
   - 키가 `RUNNING`이고 `reason`이 `NO_BUDGET`이면 `NO_BUDGET`으로 끝낸다(이른 결과).
   - 상한에 닿으면 `TIMED_OUT`.

   **이른 결과.** 3절 규칙대로 요금 유형 하나가 `NoBudget`이면 기다리는 요청에는 곧바로 `NO_BUDGET`을 돌려주지만, 나간 다른 호출이 끝날 때까지 실행은 끝나지 않는다. 소유자는 그때 `detail_flight_renew.lua`를 `earlyReason = NO_BUDGET`으로 불러 키를 `RUNNING`으로 둔 채 `reason`만 바꾸고, 임대는 호출과 발행이 끝날 때까지 계속 늘린다. 끝나면 1항대로 `FAILED|...|NO_BUDGET`으로 바꾼다. 이 인스턴스의 진행 중 표는 완료와 따로 "이른 결과"를 알리는 `CompletableFuture`를 두어 합류한 요청이 곧바로 돌아오게 한다. 다른 인스턴스는 위 3항대로 키의 `reason`을 보고 돌아온다. 그 사이 새로 온 요청도 키가 `RUNNING`이므로 새 호출을 내지 않는다.

   완료를 저장값의 변화로 알아보지 않는다. 반영 확인에는 발행한 관측의 버전과 `requestedAt`이 필요한데 그것을 아는 것은 소유자뿐이고, 합류한 쪽은 소유자가 키에 쓴 결과를 따른다.

규칙:

- 합류한 요청은 클라이언트별 상한을 쓰지 않는다(5절). 호출을 늘리지 않기 때문이다.
- 등급이 다른 요청끼리도 합친다. 결제 확인의 전체 재조회(`CHECKOUT`)가 진행 중인 상세 재조회(`DETAIL`)에 합류할 수 있고 그 반대도 된다.
- 설계는 `flight:` 키의 TTL을 상한 시간으로 적었다. 이 문서는 `RUNNING`을 소유자가 연장하는 임대로 둔다(위 "임대"). 공급사 응답이 상한보다 늦을 때(S1의 p99는 3초) 키가 먼저 사라지면 같은 대상을 또 묻게 되기 때문이다. 끝난 뒤 `wait-cap-ms` 동안 키를 남기는 것은, 반영되기 전에 도착한 요청이 저장값을 낡았다고 판단해 또 묻는 것을 막기 위해서다.
- `DONE` 키가 남아 있는 동안 도착한 요청은 2절에서 이미 새 값을 보고 대상에서 빠지거나, 아직 반영 전이면 3의 규칙대로 키의 `DONE`을 보고 곧바로 `REFRESHED`로 끝낸다. 어느 쪽이든 새 호출이 없다.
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
| `metasearchlayer_detail_requests_total` | counter | `called`(`true`, `false`) | 상세 요청(`DetailService.detail`) 수. 그 요청이 시작한 재조회 중 하나라도 어댑터까지 갔으면 `called = true`. 게이트웨이에서 `NoBudget`이 아닌 결과를 받은 경우와, 공급사 호출을 시작했지만 요청의 기다림 상한에 닿아 `TIMED_OUT`이 된 경우다(느린 공급사가 분자에서 빠지지 않게). 합류만 한 요청, `CLIENT_CAP`, `NO_BUDGET`은 `false`. 요금 유형 하나가 이른 `NO_BUDGET`으로 끝났어도 그 요청이 시작한 다른 호출이 이미 어댑터에 닿았으면 `true`다(그 요청이 시작한 호출 중 하나라도 어댑터에 닿으면 `true`). 지금 구현(PR #86)은 이 경우를 `false`로 센다. 구현은 후속에서 맞춘다. 결제 확인의 `refreshAll`은 세지 않는다 |
| `metasearchlayer_detail_refetch_total` | counter | `sid`, `class`(`DETAIL`, `CHECKOUT`), `outcome`(`RefetchOutcome`), `joined`(`true`, `false`) | 공급사별 판단과 재조회의 결과. 원인 분석용이고 재조회율 계산에는 쓰지 않는다 |
| `metasearchlayer_detail_refetch_wait_seconds` | histogram | - | 재조회가 있었던 상세 요청이 기다린 시간 |
| `metasearchlayer_detail_piggyback_items` | histogram | `sid` | 재조회 호출 하나에 끼워 실은 숙소 수 |
| `metasearchlayer_detail_client_capped_total` | counter | - | 클라이언트별 상한에 걸린 요청 |

상세 재조회율(설계 3.3, "상세 조회 중 공급사를 다시 부른 비율") = `metasearchlayer_detail_requests_total{called="true"}` ÷ `metasearchlayer_detail_requests_total` 전체. 요청 단위로 세므로 공급사 수에 따라 가중되지 않고, `CHECKOUT` 등급의 재조회는 분자와 분모 어디에도 들어가지 않는다.

상세 응답 시간 `metasearchlayer_detail_seconds`(라벨 `refetched`)는 06 문서 4절. `refetched`는 3절의 `refetch`가 모든 공급사에서 `NOT_NEEDED`이면 `false`다. 히스토그램의 버킷 경계는 08 문서 2.2.

## 9. 설정

```yaml
metasearchlayer:
  detail:
    recheck-threshold: 0.1
    wait-cap-ms: 1000
    fetch-timeout-ms: 5000
    reflect-poll-ms: 50
    tail-ms: 50                 # 3절 요청 하나의 마감. 재조회 기다림 뒤 두 번째 읽기와 응답에 남겨 두는 시간
    refetch-threads: 32
    piggyback-max: 49
    client-refetch-per-minute: 20
    flight-lease-ms: 2000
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
| K38 | 재조회가 성공했는데 공급사가 같은 버전으로 답함. `flight:` 키가 사라진 뒤 같은 상세 | 게이트웨이 호출 0. `NOT_NEEDED`. 응답의 `confirmedAtMs`는 재조회의 확인 시각(05 문서 S11) |
| K40 | 같은 버전 응답을 발행했는데 반영기가 아직 확인 시각을 늦추지 않음 | 반영 확인이 끝나지 않고 기다림. 반영기가 처리하면 `REFRESHED`, 상한까지 안 되면 `TIMED_OUT` |
| K39 | 재조회가 `Failed`이거나 발행 실패. `flight:` 키가 사라진 뒤 같은 상세 | 확인 시각이 그대로라 다시 재조회 대상 |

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
| K18 | 다른 인스턴스가 잡은 `RUNNING` 키가 `DONE`으로 바뀜. 공급사가 같은 버전으로 답해 저장값은 그대로 | 게이트웨이 호출 0. `REFRESHED` |
| K19 | 다른 인스턴스의 키가 `FAILED`(`reason` `NO_BUDGET`)로 바뀜 | 다음 확인에서 곧바로 돌아옴. `NO_BUDGET`, 저장값 |
| K20 | `DONE` 키가 남았고 저장값은 아직 반영 전 | 게이트웨이 호출 0. `REFRESHED` |
| K21 | 상세 재조회 중에 같은 대상의 `refreshAll` | 게이트웨이 호출이 늘지 않음 |
| K34 | 소유자의 실행이 `flight-lease-ms`의 몇 배 걸림(대기열과 느린 호출) | 연장으로 키가 남아 있음. 다른 인스턴스가 새로 부르지 않음 |
| K35 | 연장이 끊긴 뒤 다른 실행이 키를 다시 잡았고, 원래 실행이 늦게 끝남 | `detail_flight_finish.lua`가 0. 새 실행의 키가 그대로 |
| K36 | 대기열에서 꺼냈을 때 연장에 실패 | 게이트웨이 호출 0. `FAILED` |
| K37 | 상세 요청 셋: 하나는 재조회해 공급사를 부름, 하나는 합류, 하나는 `NO_BUDGET` | `detail_requests_total{called=true}` 1, 전체 3. `refreshAll`은 세지 않음 |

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
| `flight:` 키의 TTL은 상한 시간 (3.6) | `RUNNING`은 소유자 확인과 함께 연장하는 임대, 끝난 뒤 `wait-cap-ms` 동안 결과를 남김. 합류한 쪽은 저장값이 아니라 키의 결과로 완료를 앎 | 4절. 공급사가 상한보다 늦을 때 같은 대상을 다시 묻지 않고, 같은 버전 응답에서도 합류한 쪽이 완료를 알게 |
| 바뀌었을 확률의 나이는 마지막 확인 뒤 경과 시간 (3.9) | 설계대로 저장소의 확인 시각에서 잰다. 같은 버전 응답도 확인 시각을 늦추도록 05 문서의 `store_put`을 바꿨다 | 2절 |
| Kafka 중단 시 받은 값을 그 요청에만 씀 (EC-13) | 2단계에서는 저장값으로 답함 | 3절. 3단계 E3에서 더한다 |
| 클라이언트별 분당 "재조회 유발 수" (3.9) | 새 재조회를 시작하는 요청 하나를 1로 셈. 합류와 결제 확인의 전체 재조회는 세지 않음 | 5절. 호출을 늘리는 것만 막는다 |
| 끼워 싣는 수는 측정으로 정함 (3.9) | 초안 기본값 49로 시작하고 설정으로 바꿈 | 2단계 실험에서 잰다 |
