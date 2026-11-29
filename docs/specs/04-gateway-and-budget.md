# 04. 게이트웨이와 예산

패키지 `app.budget`, `app.gateway`. 범위는 1단계와 2단계다.

- 1단계: `rate` 종류 한도, 등급 둘(`CHECKOUT`, `BACKGROUND`), 인스턴스 하나.
- 2단계: 등급 넷과 몫(작업 2-1), 한도 적응과 차단(2-2), 한도 초과 뒤 임대 폐기(2-3). 인스턴스는 여전히 하나로 실험하지만 구현은 여러 인스턴스를 전제로 한다.
- 3단계에서 `concurrency` 종류, Redis와 끊겼을 때의 `CHECKOUT` 로컬 한도, Redis 재시작 뒤 발급 지연, 다중 인스턴스 검증이 더해진다. 그때 이 문서를 고친다.

예산의 상태는 Redis에만 둔다. 각 절에서 2단계가 1단계와 달라지는 곳은 **2단계에서 바뀜**으로 표시한다. 1단계의 테스트(B1 ~ B7, L1 ~ L5, G1 ~ G3)는 그대로 통과해야 한다. 바뀌는 것은 테스트가 Lua를 부르는 인자의 모양뿐이고(3절), 기대는 그대로다. 이 호출부를 고치는 것은 이 문서가 허락한 변경이다.

## 1. 예산의 모양

공급사마다 토큰 버킷 하나다. 버킷 안의 토큰은 등급별 칸 넷과 공용 칸 하나에 나뉘어 있다(2단계). 설정값은 어댑터의 능력 선언(`LimitSpec.Rate`)과 실효 한도(3.3절)에서 계산한다.

아래 식의 `P`는 실효 한도(`effectivePermits`)다. 1단계에는 실효 한도가 없어 `P = permits`였다. 2단계에서도 한도를 낮출 일이 없으면 `P = permits`이고, 그때의 값은 1단계와 같다(S1 기준).

| 값 | 계산 |
| --- | --- |
| `perSec` | `per`를 초로 (실수) |
| `burst` | `windowAligned`면 `max(1, min(floor(P / perSec), ceil(P / 4)))`, 아니면 `max(1, min(floor(P / perSec), P))` |
| `ratePerSec` | `windowAligned`면 `(P − burst) / perSec`, 아니면 `P / perSec` |
| `checkoutFloor` | 결제 확인을 위해 남겨 두는 토큰 수. 설정 `metasearchlayer.budget.checkout-floor`(기본 2)와 공급사별 오버라이드 `metasearchlayer.budget.checkout-floor-by-supplier.<sid>`. 음수는 기동 때 거부한다 |
| `detailShare`, `listWaitShare` | 채워지는 토큰 중 `DETAIL`, `LIST_WAIT`의 몫(비율). 설정 `metasearchlayer.budget.share.detail`(기본 0.1), `metasearchlayer.budget.share.list-wait`(기본 0.15. 2단계 바탕 실험 뒤 0.05에서 올림: 처음 보는 조합의 채우기가 초당 0.25번밖에 되지 않았다). 둘 다 0 이상이고 합이 1 미만이어야 한다. 어기면 기동 때 거부한다 |
| `backgroundShare` | `1 − detailShare − listWaitShare` |

`windowAligned`일 때 `burst`만큼 빼는 이유: 버킷이 가득 찬 상태에서 구간이 시작되면 그 구간에 `ratePerSec × per + burst`까지 나갈 수 있다. 그 합이 `permits`를 넘지 않게 한다.

예:

| 공급사 | 한도 | `burst` | `ratePerSec` |
| --- | --- | --- | --- |
| S1 | 600 / 60초, `windowAligned` | 10 | 9.83 |
| S2 | 10 / 1초, `windowAligned` (03 문서 5절) | 3 | 7 |
| 가상 | 5 / 500ms, `windowAligned` | 2 | 6 |

**2단계에서 바뀜: `burst`의 상한.** 1단계 식(`max(1, P / perSec)`)은 `per`가 1초 이하인 `windowAligned` 한도에서 `burst ≥ P`가 되어 `ratePerSec`이 0이나 음수가 됐다(1단계 7절의 한계). 2단계는 `windowAligned`에서 `burst`를 `ceil(P / 4)` 이하로 묶는다. 구간 하나에 나갈 수 있는 양(`burst + ratePerSec × per = P`)은 그대로이고, 짧은 구간에서도 `ratePerSec`이 양수로 남는다. S1처럼 구간이 긴 한도에서는 `P / 4`가 1초 분량보다 훨씬 커서 값이 1단계와 같다. `windowAligned`가 아닌 한도는 `burst`가 `P`를 넘지 않게만 묶는다.

- `windowAligned` 한도의 `permits`가 2 미만이면 `ratePerSec`이 0이 되므로 기동 때 거부한다.
- S2의 `ratePerSec`(7)은 한도(초당 10)의 70%다. 1초 구간에서 넘으면 60초 동안 차단되는 공급사라(03 문서) 구간 경계의 여유를 크게 둔다. 이 손해가 실험 결과에 드러나면 결과 문서에 적는다.
- 수집 일정(07 문서, `app.sync`의 갱신 빈도 계산)이 1단계의 `burst`, `ratePerSec` 식을 따로 계산해 쓴다. 그대로 두면 S2에서 `ratePerSec`이 0으로 나와 S2를 수집하지 않는다. 식을 복사하지 않고 4절의 `BudgetReader.backgroundRatePerSec`를 읽어 쓰게 한다. 07 문서를 고치는 일은 07 쪽의 몫이고, 방언 B 어댑터(작업 2-5)보다 먼저 들어가야 2-5가 핵심 모듈을 고치지 않는다.

**등급별 칸 (2단계).** 버킷의 토큰은 칸 다섯에 나뉜다. 칸의 크기(`cap`)는 아래 순서로 정한다. `room = burst − 1`이고, 남는 1은 `BACKGROUND`가 늘 받을 수 있게 비워 두는 몫이다.

| 칸 | 크기 |
| --- | --- |
| `CHECKOUT` | `capC = min(checkoutFloor, room)` |
| `DETAIL` | `detailShare`가 0이면 0. 아니면 `capD = min(max(T, detailShare × burst), room − capC)`. `T`는 그 공급사의 요금 유형 수(능력 선언의 `rateTypes` 크기) |
| `LIST_WAIT` | `listWaitShare`가 0이면 0. 아니면 `capL = min(max(T, listWaitShare × burst), room − capC − capD)` |
| `BACKGROUND` | `capB = burst − capC − capD − capL` (1 이상) |
| 공용(`pool`) | 등급 칸이 가득 차서 넘친 토큰. 크기는 `burst − (등급 칸 넷의 지금 값의 합)`. 칸 다섯의 값을 더하면 늘 `burst` 이하다(칸 넷의 **크기** 합은 늘 `burst`이므로 크기로 읽으면 공용 칸이 0이 된다) |

칸 다섯의 합은 언제나 `burst` 이하다. 그래서 등급을 나눠도 1단계의 상한(어느 구간에서든 `burst + ratePerSec × 경과초` 이하)이 그대로 성립한다.

칸의 최소 크기가 `T`인 이유: 상세 재조회와 리스트 채우기는 공급사 하나에 요금 유형마다 호출을 하나씩 내므로 한 번에 토큰 `T`개가 든다. 칸이 그보다 작으면 공용 칸이 빈 대부분의 순간에 요금 유형 하나만 받고, 상세는 늘 `NO_BUDGET`, 리스트 대기는 늘 `PARTIAL` 이하가 된다(2단계 바탕 실험: S1에서 `capD` = `capL` = 1, 상세 `REFRESHED` 0, 리스트 대기 `FILLED` 0).

예 (기본값 `checkoutFloor` 2, `detailShare` 0.1, `listWaitShare` 0.15, S1의 `T` 2, S2의 `T` 1):

| 공급사 | `capC` | `capD` | `capL` | `capB` |
| --- | --- | --- | --- | --- |
| S1 | 2 | 2 | 2 | 4 |
| S2 | 2 | 0 | 0 | 1 |
| S2, `checkout-floor-by-supplier.S2: 1` | 1 | 1 | 0 | 1 |

S2처럼 `burst`가 작은 공급사에서는 앞 등급이 `room`을 다 쓰면 뒤 등급의 칸이 0이 된다. 칸이 0인 등급은 자기 몫을 보장받지 못하고 공용 칸만 쓴다. 기동 때 공급사마다 이 값을 계산해, 몫이 0보다 큰데 칸이 0인 등급이 있으면 경고 로그를 한 번 남긴다. S2는 `application.yml`에 `metasearchlayer.budget.checkout-floor-by-supplier.S2: 1`을 두어 `DETAIL` 칸을 1로 만든다(위 표의 셋째 줄). 파일을 고치는 것은 구현 작업이 한다.

**1단계 7절의 한계 "`checkoutFloor ≥ burst`"의 결정.** 거부하지 않고 `capC = min(checkoutFloor, burst − 1)`로 줄인다. 이유: 실효 한도가 내려가면 `burst`가 실행 중에 작아진다(3.3절). 기동 때 맞던 설정이 실행 중에 어긋나는 것을 거부로 다룰 수 없다. 줄여도 `CHECKOUT`은 모든 칸에서 가져갈 수 있으므로(1.1절) 결제 확인이 막히지는 않고, 남겨 두는 양만 줄어든다.

### 1.1 등급과 몫 (2단계)

우선순위는 `CHECKOUT` > `DETAIL` > `LIST_WAIT` > `BACKGROUND`다.

| 등급 | 쓰는 곳 | 받는 방법 | 꺼내는 순서 |
| --- | --- | --- | --- |
| `CHECKOUT` | 결제 확인, 실패 뒤 전체 재조회 | 요청마다 1개 | 자기 칸 → 공용 → `BACKGROUND` → `LIST_WAIT` → `DETAIL` 칸 |
| `DETAIL` | 상세 재조회 | 요청마다 1개 | 자기 칸 → 공용 |
| `LIST_WAIT` | 처음 보는 조합의 리스트 대기 | 요청마다 1개 | 자기 칸 → 공용 |
| `BACKGROUND` | 수집 엔진 | 임대(4절) | 자기 칸 → 공용 |

**채우기.** 지난 호출부터 지금까지 채워질 양 `Δ = 경과초 × ratePerSec`을 이 순서로 나눈다.

1. `CHECKOUT` 칸을 `capC`까지 먼저 채운다. 1단계의 "결제 최소치를 남기고만 받는다"와 같은 뜻이다.
2. 남은 양을 `detailShare : listWaitShare : backgroundShare`로 나눠 각 칸에 더한다. 칸의 크기를 넘는 양은 공용 칸으로 간다.
3. 공용 칸의 크기를 넘는 양은 버린다.

**꺼내기.** 칸의 값은 실수다. 등급이 꺼낼 수 있는 양은 "꺼내는 순서"에 있는 칸들의 합을 내림한 값이다. 앞 칸부터 비운다. 예: `DETAIL` 칸 0.3, 공용 0.8이면 1개를 꺼내고 `DETAIL` 칸은 0, 공용은 0.1이 된다.

이 규칙이 만드는 성질:

| 설계 3.6의 규칙 | 이 문서의 처리 |
| --- | --- |
| 각 등급은 자기 몫을 먼저 쓴다 | 자기 칸을 먼저 비운다 |
| 다른 등급이 안 쓰고 남긴 몫은 누구든 쓸 수 있다 | 안 쓰는 등급의 칸이 가득 차면 넘친 토큰이 공용 칸으로 가고, 공용 칸은 모든 등급이 쓴다 |
| `CHECKOUT`의 최소치는 항상 비워 둔다 | `CHECKOUT` 칸은 `CHECKOUT`만 꺼낸다. 채우기도 이 칸이 먼저다 |
| 낮은 등급은 높은 등급의 몫을 빼앗지 못한다 | 모든 등급은 자기 칸과 공용 칸만 꺼낸다. 남의 칸을 꺼내는 것은 `CHECKOUT`뿐이다 |
| 몫이 모자라면 우선순위가 높은 등급이 낮은 등급의 몫을 먼저 가져간다 | **`CHECKOUT`만 그렇게 한다.** 아래 "설계와 다르게 정한 것" |

**설계와 다르게 정한 것: `DETAIL`과 `LIST_WAIT`은 낮은 등급의 칸을 가져가지 않는다.** 설계 3.6은 모든 높은 등급이 낮은 등급의 몫을 가져간다고 적었다. 그대로 하면 상세 조회가 100배로 몰릴 때(D2) `DETAIL`이 `BACKGROUND`의 몫을 다 가져가 수집이 멈춘다. 그런데 설계의 D2는 "상세 몫 소진 뒤 저장값으로 응답"을, G2는 "화면별 몫이 지켜지고"를 통과 조건으로 둔다. 둘 다 `DETAIL`의 몫에 끝이 있어야 성립한다. 그래서 몫을 넘어 가져가는 것은 결제 확인(C4: "낮은 등급의 몫을 가져옴")에만 허락하고, `DETAIL`과 `LIST_WAIT`은 자기 몫과 남는 몫(공용 칸)까지만 쓴다. 우선순위는 채우기 순서(`CHECKOUT` 먼저)와 `CHECKOUT`의 꺼내는 순서(낮은 등급의 칸부터)에 남는다.

공용 칸을 여러 등급이 함께 원하면 먼저 온 쪽이 가져간다.

## 2. Redis 키

```
budget:{<sid>}     hash   (1단계) tokens(실수), updatedAtMs, ratePerSec, burst, checkoutFloor
```

**2단계에서 바뀜.** 필드를 아래로 바꾼다.

```
budget:{<sid>}     hash
  c:CHECKOUT, c:DETAIL, c:LIST_WAIT, c:BACKGROUND   등급별 칸의 토큰 (실수)
  pool                                              공용 칸의 토큰 (실수)
  updatedAtMs                                       마지막으로 채운 Redis 시각
  effectivePermits                                  실효 한도 (정수, 3.3절)
  decreasedAtMs                                     마지막으로 실효 한도를 낮춘 시각. 없으면 0
  cleanSinceMs                                      회복을 세기 시작한 시각 (3.3절)
  blockedUntilMs                                    차단이 풀리는 시각. 없으면 0
  permits, perMs, windowAligned                     마지막 호출이 넘긴 설정 (관찰용)
```

- 키가 없거나 `effectivePermits` 필드가 없으면(1단계 형식) 새로 만든다: `effectivePermits = permits`, `c:CHECKOUT = capC`, `pool = burst − capC`, 나머지 칸 0, `cleanSinceMs = now`, `decreasedAtMs = 0`, `blockedUntilMs = 0`. 1단계와 같이 처음 호출은 가득 찬 버킷으로 시작한다. 공용 칸에 넣는 이유는 B2(`BACKGROUND`가 `burst − checkoutFloor`를 받음)를 그대로 지키기 위해서다.
- 등급별 칸, 공용 칸, `effectivePermits`, `blockedUntilMs`를 한 해시에 둔다. 한 스크립트가 키 하나만 만지므로 해시 태그 `{<sid>}`는 1단계와 같은 뜻이다.

**TTL (1단계 7절 한계의 결정).** 스크립트는 저장할 때마다 TTL을 아래 셋 중 가장 큰 값(초)으로 둔다.

| 값 | 이유 |
| --- | --- |
| 3600 | 1단계와 같은 기본값 |
| `ceil(2 × burst / ratePerSec)` | 느린 한도(예: 하루 10건)에서 버킷이 다시 차기 전에 키가 사라져 가득 찬 버킷으로 다시 시작하는 것을 막는다 |
| `ceil((blockedUntilMs − now) / 1000) + 60` | 차단 중에 키가 사라져 차단을 잊는 것을 막는다 |

실효 한도는 TTL이 지나 키가 사라지면 상한으로 돌아간다. 회복이 상한까지 걸리는 시간은 최대 `(1 / 0.05) × 10초 = 200초`로 3600초보다 짧으므로, 키가 사라질 즈음에는 이미 상한으로 돌아와 있다.

## 3. Lua 스크립트

### 3.1 `budget_acquire.lua`

```
KEYS[1] = budget:{<sid>}
ARGV[1] = budgetClass   "CHECKOUT" | "BACKGROUND"
ARGV[2] = want          정수 1 이상
ARGV[3] = ratePerSec
ARGV[4] = burst
ARGV[5] = checkoutFloor

반환: { granted(정수), nowMs }
```

1단계 동작:

1. Redis `TIME`으로 지금 시각을 얻는다. 인자로 시각을 받지 않는다.
2. `tokens = min(burst, tokens + (now − updatedAtMs) / 1000 × ratePerSec)`, `updatedAtMs = now`.
3. 줄 수 있는 양:
   - `CHECKOUT`: `floor(tokens)`
   - `BACKGROUND`: `floor(tokens − checkoutFloor)`. 음수면 0
4. `granted = min(want, 줄 수 있는 양)`. `tokens −= granted`.
5. 해시를 저장하고 TTL을 1시간으로 둔다.

`ratePerSec`, `burst`, `checkoutFloor`는 호출마다 인자로 받아 해시에 덮어쓴다. 설정이 바뀌면 다음 호출부터 반영된다.

**2단계에서 바뀜.** 실효 한도가 Redis에 있으므로 `burst`와 `ratePerSec`은 스크립트가 1절의 식으로 계산한다. 인자는 설정 상한과 정책 값이다.

```
KEYS[1] = budget:{<sid>}
ARGV[1]  = budgetClass         "CHECKOUT" | "DETAIL" | "LIST_WAIT" | "BACKGROUND"
ARGV[2]  = want                정수 1 이상
ARGV[3]  = permits             능력 선언의 상한 (정수)
ARGV[4]  = perMs               정수
ARGV[5]  = windowAligned       "1" | "0"
ARGV[6]  = checkoutFloor       정수 0 이상
ARGV[7]  = detailShare         실수
ARGV[8]  = listWaitShare       실수
ARGV[9]  = minRatio            실효 한도의 바닥 비율 (3.3절)
ARGV[10] = recoverStepRatio    회복 한 번에 올리는 비율 (3.3절)
ARGV[11] = recoverIntervalMs   회복 간격 (3.3절)
ARGV[12] = rateTypes           그 공급사의 요금 유형 수 T (능력 선언의 rateTypes 크기, 1 이상). 1절의 capD, capL 최소 크기

반환: { granted(정수), nowMs, effectivePermits, blockedUntilMs }
```

동작:

1. Redis `TIME`으로 지금 시각을 얻는다.
2. 해시를 읽는다. 없으면 2절대로 만든다. `effectivePermits`가 `permits`보다 크면(상한 설정이 내려감) `permits`로 줄인다.
3. 회복(3.3절)을 적용한다.
4. `effectivePermits`로 1절의 `burst`, `ratePerSec`, 칸 크기를 계산한다. 칸마다 값이 크기를 넘으면 크기로 줄이고, 넘친 양은 공용 칸으로, 공용 칸을 넘친 양은 버린다.
5. 1.1절의 순서로 `(now − updatedAtMs) / 1000 × ratePerSec`을 채운다. `updatedAtMs = now`.
6. `now < blockedUntilMs`면 `granted = 0`. 등급과 무관하다(`CHECKOUT`도 0).
7. 아니면 `granted = min(want, 1.1절의 꺼낼 수 있는 양)`을 앞 칸부터 뺀다.
8. 해시를 저장하고 TTL을 2절대로 둔다.

### 3.2 `budget_report.lua` (2단계)

게이트웨이가 공급사에서 한도 초과(`Throttled`)나 차단(`Blocked`)을 받았을 때만 부른다. 정상 결과는 보고하지 않는다(3.4절).

```
KEYS[1] = budget:{<sid>}
ARGV[1]  = signal              "THROTTLED" | "BLOCKED"
ARGV[2]  = untilMs             BLOCKED일 때 차단이 풀리는 시각(epoch 밀리초). 모르면 "0"
ARGV[3]  = permits
ARGV[4]  = perMs
ARGV[5]  = windowAligned
ARGV[6]  = minRatio
ARGV[7]  = recoverStepRatio
ARGV[8]  = recoverIntervalMs
ARGV[9]  = cooldownMs          이 시간 안의 두 번째 보고는 한도를 다시 낮추지 않는다
ARGV[10] = defaultBlockMs      BLOCKED인데 untilMs가 0일 때 쓰는 차단 시간

반환: { effectivePermits, blockedUntilMs, nowMs, lowered(0 | 1) }
```

동작:

1. Redis `TIME`으로 지금 시각을 얻는다. 해시를 읽고, 없으면 2절대로 만든다. 회복(3.3절)을 먼저 적용한다.
2. `now − decreasedAtMs ≥ cooldownMs`면 `effectivePermits = max(minPermits, floor(effectivePermits / 2))`, `decreasedAtMs = now`, `lowered = 1`. 아니면 한도를 바꾸지 않는다.
3. 모든 칸과 공용 칸을 0으로 둔다. `updatedAtMs = now`. 공급사가 방금 거절했으므로 쌓인 토큰을 곧바로 쓰지 않는다.
4. `BLOCKED`면 `until = untilMs > 0 ? untilMs : now + defaultBlockMs`, `blockedUntilMs = max(blockedUntilMs, until)`.
5. `cleanSinceMs = max(now, blockedUntilMs)`. 회복은 차단이 풀린 뒤부터 센다.
6. 해시를 저장하고 TTL을 2절대로 둔다.

`untilMs`는 어댑터가 `app`의 시계로 만든 값이고 나머지는 Redis 시각이다. 같은 기계 안의 실험에서는 차이를 무시한다. 다중 인스턴스에서 시계가 어긋나는 영향은 3단계에서 본다.

### 3.3 실효 한도의 바닥과 회복

| 값 | 계산 | 설정 (`metasearchlayer.budget.adapt.*`) |
| --- | --- | --- |
| `minPermits` (바닥) | `max(windowAligned ? 2 : 1, ceil(permits × minRatio))` | `min-ratio` (기본 0.05) |
| `step` (회복 한 번) | `max(1, ceil(permits × recoverStepRatio))` | `recover-step-ratio` (기본 0.05) |
| 회복 간격 | `recoverIntervalMs` | `recover-interval-ms` (기본 10000) |
| 다시 낮추지 않는 시간 | `cooldownMs` | `cooldown-ms` (기본은 `lease-ttl-ms`와 같은 2000) |
| 모르는 차단 시간 | `defaultBlockMs` | `default-block-ms` (기본 60000) |

회복: `effectivePermits < permits`이고 `now ≥ cleanSinceMs`면 `n = floor((now − cleanSinceMs) / recoverIntervalMs)`. `n > 0`이면 `effectivePermits = min(permits, effectivePermits + n × step)`, `cleanSinceMs += n × recoverIntervalMs`. 보고가 없는 동안 시간이 지난 만큼 계단식으로 오른다. 보고가 오면 3.2절 5단계가 `cleanSinceMs`를 다시 맞춘다.

- 예: S1(600)에서 한도 초과 → 300. 10초 동안 보고가 없으면 330, 그다음 10초마다 30씩 올라 100초 뒤 600.
- 바닥: S1 30, S2 2. 바닥에 닿으면 더 내리지 않고(EC-15) 경고 로그와 지표(5.1절)를 남긴다.
- 다시 낮추지 않는 시간을 두는 이유: 한도 초과 하나가 났을 때, 이미 보낸 호출과 임대로 받아 둔 호출이 잇달아 초과를 받는다. 그때마다 반으로 줄이면 한 번의 하락에 한도가 바닥까지 내려간다. 설계의 NFR-3이 상한을 `기존 한도 × 임대 주기 + 반감 횟수`로 둔 것과 맞춰, 임대 주기(2초)마다 한 번만 줄인다.

### 3.4 정상 결과를 보고하지 않는 이유

설계 3.6의 `report`는 결과 `OK | THROTTLED | BLOCKED`를 받는다. 이 문서는 `THROTTLED`와 `BLOCKED`만 보고한다. 회복은 "마지막 초과 보고 뒤 흐른 시간"만으로 정해지므로(3.3절) `OK`를 받아도 할 일이 없다. 공급사 호출마다 Redis 왕복을 하나 더 하지 않으려는 것이다.

## 4. 임대 클라이언트

```kotlin
interface BudgetClient {
    /** 호출 한 번의 허가를 얻는다. 얻으면 true. */
    fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean
}
```

1단계 동작:

- `CHECKOUT`: 부를 때마다 Lua를 `want = 1`로 실행한다.
- `BACKGROUND`: 로컬에 임대를 둔다. 임대가 없거나 다 썼거나 만료됐으면 Lua를 `want = ceil(ratePerSec × 1초)`로 실행해 받은 만큼을 임대로 둔다. 임대는 받은 시각부터 `metasearchlayer.budget.lease-ttl-ms`(기본 2000) 동안만 유효하고, 만료되면 남은 것을 버린다. `windowAligned`인 한도에서는 임대의 만료를 Lua가 돌려준 `nowMs` 기준 다음 구간 경계(`per`로 나눈 epoch 구간의 끝)로 더 이르게 자른다. 구간 경계 직전에 받은 임대 토큰이 다음 구간에서 쓰여 그 구간의 호출이 `permits`를 넘는 것을 막는다.
- 받은 양이 0이면 false를 돌려준다. 기다리거나 다시 시도하지 않는다. 다시 시도는 부르는 쪽의 일이다.
- 임대의 만료는 로컬의 단조 시계(`System.nanoTime`)로 잰다.
- 1단계의 `DETAIL`, `LIST_WAIT`는 `IllegalArgumentException`.

**2단계에서 바뀜.** 인터페이스에 보고 메서드를 더한다(작업 2-3). 묶음 1이 선언한 인터페이스를 바꾸는 것이라, 이 문서를 고친 뒤 별도 커밋으로 한다.

```kotlin
interface BudgetClient {
    /** 호출 한 번의 허가를 얻는다. 얻으면 true. 기다리거나 다시 시도하지 않는다. */
    fun tryAcquire(supplierId: SupplierId, budgetClass: BudgetClass): Boolean

    /** 공급사가 한도 초과나 차단을 알렸다. 이 인스턴스의 임대를 버리고 예산에 기록한다. 예외를 밖으로 던지지 않는다. */
    fun report(supplierId: SupplierId, signal: LimitSignal)
}

/** app.budget에 둔다. */
sealed interface LimitSignal {
    data object Throttled : LimitSignal
    /** until은 어댑터의 Blocked.until 그대로. 모르면 null */
    data class Blocked(val until: Instant?) : LimitSignal
}
```

- `DETAIL`, `LIST_WAIT`: `CHECKOUT`처럼 부를 때마다 Lua를 `want = 1`로 실행한다. 1단계의 `IllegalArgumentException`은 없앤다. 상세 재조회와 리스트 대기는 사람이 기다리는 요청이라, 임대를 두면 쓰지 않은 토큰이 다른 등급에서 빠진 채 버려진다.
- `BACKGROUND`: 1단계와 같다. `want`의 `ratePerSec`은 설정 상한(`permits`)으로 계산한 값이다. 실효 한도가 내려가 있으면 Lua가 그보다 적게 준다.
- `report`:
  1. 이 인스턴스가 가진 그 공급사의 임대를 곧바로 0으로 만든다(작업 2-3). Redis를 부르기 전에 한다. Redis가 실패해도 임대는 버린다.
  2. `budget_report.lua`를 실행한다. `Blocked.until`이 null이면 `untilMs = 0`.
  3. 실패하면 경고 로그만 남기고 돌아온다.
  4. `lowered = 1`이면 상태 변경 로그 `[budget] 실효 한도 하향: sid= from= to=`를 남기고, 바닥에 닿았으면 `[budget] 실효 한도 바닥: sid= permits=`를 남긴다.
- 차단 중에는 모든 등급의 `tryAcquire`가 false다(3.1절 6단계). 부르는 쪽에는 `NoBudget`으로 보인다.

**`BACKGROUND` 몫을 다른 모듈이 읽는 방법 (2단계).** 수집 일정(07 문서)은 갱신 빈도를 나누려면 공급사마다 `BACKGROUND`가 초당 얼마를 받는지 알아야 한다. 1단계에서는 `app.sync`가 1절의 식을 복사해 계산했다. 2단계는 식을 `app.budget`에만 두고, 읽기 전용 인터페이스로 내준다. 공급사를 부르지도 예산을 쓰지도 않으므로 `BudgetClient`와 나눈다.

```kotlin
/** app.budget에 둔다. 예산을 쓰지 않고 읽기만 한다. */
interface BudgetReader {
    /** 지금 실효 한도에서 BACKGROUND 칸에 채워지는 속도(초당 토큰). = ratePerSec(effectivePermits) × backgroundShare */
    fun backgroundRatePerSec(supplierId: SupplierId): Double
}
```

- 실효 한도는 Redis 해시의 `effectivePermits`를 `HGET`으로 읽는다. 키나 필드가 없으면 능력 선언의 `permits`를 쓴다. Lua를 실행하지 않으므로 회복(3.3절)이 아직 반영되지 않은 값일 수 있다. 일정 계산의 주기(초 단위) 안의 차이라 받아들인다.
- `ratePerSec`은 1절의 식을 Lua와 같은 Kotlin 코드(`BudgetParams`)로 계산한다. 차단 중(`blockedUntilMs > now`, 시각은 `app`의 시계)이면 0을 돌려준다.
- 공용 칸으로 넘쳐 `BACKGROUND`가 더 받는 몫은 넣지 않는다. 보장된 양만 내준다.
- Redis에 닿지 않으면 능력 선언의 `permits`로 계산한 값을 돌려주고 경고 로그를 남긴다. 예외를 던지지 않는다.

**임대 폐기의 범위.** 2-3이 버리는 것은 보고한 인스턴스의 임대다. 다른 인스턴스는 임대가 끝날 때까지(최대 `lease-ttl-ms`, `windowAligned`면 구간 경계까지) 남은 임대로 호출할 수 있다. 3.2절 3단계가 Redis의 토큰을 0으로 만들어 새 임대는 나가지 않는다. 다른 인스턴스에 즉시 알리는 방법은 다중 인스턴스를 재는 3단계(L4)에서 필요가 드러나면 정한다. 2단계 실험은 인스턴스 하나라 영향이 없다.

## 5. 게이트웨이

```kotlin
interface SupplierGateway {
    fun fetchRates(supplierId: SupplierId, request: RateRequest, budgetClass: BudgetClass): GatewayResult<List<Observation>>
    fun priceCheck(supplierId: SupplierId, request: PriceCheckRequest): GatewayResult<PriceCheck>   // 항상 CHECKOUT
    fun capabilities(supplierId: SupplierId): Capabilities
}

sealed interface GatewayResult<out T> {
    data class Ok<T>(val value: T) : GatewayResult<T>
    /** 예산이 없거나 공급사 격벽이 차서(3단계, 5.2절) 공급사를 부르지 않았다. 둘은 지표의 `outcome`(`no_budget`, `rejected`)으로 가른다. */
    data object NoBudget : GatewayResult<Nothing>
    /** 공급사가 한도 초과나 차단을 알렸다. */
    data class Throttled(val blockedUntil: Instant?) : GatewayResult<Nothing>
    data class Failed(val kind: FailureKind, val detail: String) : GatewayResult<Nothing>
}
```

2단계와 3단계에서 이 선언은 바뀌지 않는다. 3단계에서 바뀌는 것은 `NoBudget`의 설명뿐이다.

순서(3단계에서 격벽이 더해져 아래 5.2절의 순서로 바뀐다. 번호 2 ~ 4는 공급사의 실행기 스레드에서 한다):

1. 부른 스레드에서 `BrowseMarker.current()`를 확인해 지표를 올린다.
2. 그 공급사의 실행기에 작업을 넣는다. 거절되면 `NoBudget`(`outcome="rejected"`). 예산을 받지 않고 어댑터를 부르지 않는다.
3. `BudgetClient.tryAcquire`. false면 `NoBudget`(`outcome="no_budget"`). 어댑터를 부르지 않는다.
4. 어댑터를 부른다. `request.timeout`이 비어 있지 않으므로 게이트웨이가 따로 시간을 재지 않는다.
5. 결과를 바꿔 돌려준다: `Ok → Ok`, `Throttled/Blocked → Throttled`, `Failed → Failed`.
6. 지표를 올린다(08 문서).

부른 스레드는 `request.timeout + grace-ms`까지만 기다리고(5.2절), 넘으면 `Failed(TIMEOUT)`을 돌려준다.

**2단계에서 바뀜.** 3단계와 4단계 사이에 보고를 넣는다.

| 어댑터 결과 | 보고 | 돌려주는 것 |
| --- | --- | --- |
| `Throttled(retryAfter)` | `report(sid, LimitSignal.Throttled)` | `Throttled(null)` |
| `Blocked(until)` | `report(sid, LimitSignal.Blocked(until))` | `Throttled(until)` |
| `Ok`, `Failed` | 없음 | 1단계와 같음 |

- `fetchRates`(어느 등급이든)와 `priceCheck` 모두 같다.
- `retryAfter`는 쓰지 않는다. 한도 적응(3.3절)이 언제 다시 부를지를 정한다. 방언 A는 `retryAfter`를 주지 않는다.
- 1단계의 "`Throttled`를 받으면 지표와 경고 로그만 남긴다"는 이 표로 바뀐다. 경고 로그는 그대로 남긴다.
- 가격 확인을 요금 조회로 대신하는 공급사(`PriceCheckSupport.ViaRates`, 방언 B)도 게이트웨이는 `adapter.priceCheck`를 한 번 부르고 예산을 한 번(`CHECKOUT` 1개) 받는다. 어댑터가 안에서 요금 조회를 한 번만 하기 때문이다(02 문서 A11).

**탐색 표시.** 탐색 요청을 처리하는 스레드에서 게이트웨이가 불리면 안 된다(불변식 I1). 이를 실행 중에도 확인하기 위한 객체를 둔다.

```kotlin
/** app.gateway에 둔다. 묶음 1이 선언하고 구현까지 넣는다(ThreadLocal 하나를 감싼 것). */
object BrowseMarker {
    fun <T> during(endpoint: String, block: () -> T): T   // block이 도는 동안 이 스레드에 표시를 단다
    fun current(): String?                                  // 표시가 있으면 endpoint 이름
}
```

게이트웨이는 호출될 때 `BrowseMarker.current()`가 null이 아니면 `metasearchlayer_gateway_calls_on_browse_total{endpoint}`를 올린다. 호출을 막지는 않는다. 막는 것은 구조 규칙 R5의 일이고, 이 지표는 새는 곳이 있는지 보는 용도다.

1단계의 게이트웨이는 한도 적응과 격벽을 하지 않는다. `Throttled`를 받으면 지표와 경고 로그만 남긴다. 이것이 0건인지가 판정 대상이다. 2단계는 한도 적응을 하고(위 표), 3단계는 격벽을 한다(5.2절).

기본 타임아웃은 `metasearchlayer.gateway.timeout-ms`(기본 5000)이고, 부르는 쪽이 `RateRequest.timeout`에 넣는다.

### 5.1 지표와 로그 (2단계)

새 지표다. 이름과 라벨은 08 문서에 모아 두는 것이 규칙이므로(00 문서), 08 문서에도 같은 줄을 더해야 한다(PR 본문의 확인 목록).

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_budget_limit_signals_total` | counter | `sid`, `signal`(`throttled`, `blocked`) | `report`를 부른 횟수 |
| `metasearchlayer_budget_effective_permits` | gauge | `sid` | Lua가 돌려준 마지막 `effectivePermits` |
| `metasearchlayer_budget_blocked_until_ms` | gauge | `sid` | Lua가 돌려준 마지막 `blockedUntilMs`. 차단 중인지 보는 용도 |

`metasearchlayer_budget_granted_total{sid, class}`의 `class`에 `DETAIL`, `LIST_WAIT`이 더해진다.

로그는 00 문서의 규칙대로 상태가 바뀔 때만 남긴다: 실효 한도 하향(4절), 바닥 도달, 차단 감지(`[budget] 차단: sid= until=`), 기동 때 칸이 0인 등급(1절).

### 5.2 공급사별 격벽 (3단계)

설계 3.6의 "그 공급사의 격벽 안에서 어댑터 호출"이다. 한 공급사가 느려도 다른 공급사의 호출이 밀리지 않게 한다. 근거와 실험은 10 문서 3.5절이다.

- 게이트웨이가 공급사마다 실행기 하나를 갖는다(`AdapterRegistry.supplierIds()`의 공급사마다). `ThreadPoolExecutor(threads, threads, 60초, SynchronousQueue, AbortPolicy)`, `allowCoreThreadTimeOut(true)`, 데몬 스레드 이름 `gateway-<sid>-<n>`. 대기열이 없어 스레드가 다 차면 곧바로 거절된다.
- 어댑터 호출은 그 실행기의 스레드에서만 한다. 예산 확인(`tryAcquire`)과 한도 보고(`report`)도 같은 스레드에서 한다.
- 거절은 `NoBudget`으로 돌려준다. 부르는 쪽 넷(07, 09, 06, 결제)이 이미 "공급사를 부르지 않았다"로 다루고, `GatewayResult`에 새 경우를 더하면 넷의 `when`을 모두 고쳐야 하기 때문이다. 거절은 예산을 받지 않으므로 토큰을 쓰지 않는다. 결제 확인이 거절되면 `UNVERIFIED`, `reason = NO_BUDGET`이다(06 문서).
- 부른 스레드는 `request.timeout + grace-ms`까지 기다린다. 넘으면 `Failed(TIMEOUT, "bulkhead deadline")`을 돌려준다. 작업은 끝까지 가서 그동안 실행기 자리를 차지하고, 그 결과(예산 보고 포함)는 작업 안에서 처리한다.
- 등록되지 않은 공급사는 지금처럼 `NoSuchElementException`이다. 실행기에 넣기 전에 던진다.
- 공급사마다 `HttpClient`는 하나이고 다른 공급사와 나눠 쓰지 않는다. 어댑터가 이미 그렇다(BH7로 지킨다).

| 설정 (`metasearchlayer.gateway.bulkhead.*`) | 기본 | 뜻 |
| --- | --- | --- |
| `threads` | 64 | 공급사 하나에 이 인스턴스가 동시에 낼 수 있는 호출 수. 실행기의 스레드 수 |
| `threads-by-supplier.<sid>` | 없음 | 공급사별 덮어쓰기 |
| `grace-ms` | 500 | 부르는 쪽이 `request.timeout`에 더해 기다리는 여유 |

`threads`(와 덮어쓴 값)가 1 미만이거나 `grace-ms`가 음수면 기동 때 거부한다. 지표(`gateway_call_seconds`, `gateway_bulkhead_active`, `outcome="rejected"`)는 08 문서 2.3절이다.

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

2단계에서 B1 ~ B7은 새 인자로 부른다(`detailShare`, `listWaitShare`는 기본값). B1의 `tokens`는 칸 다섯의 합으로 확인한다.

2단계 등급과 몫 (Redis 통합 테스트. 별도 표기가 없으면 S1 설정, 기본 몫):

| # | 상황 | 기대 |
| --- | --- | --- |
| B8 | 스레드 여럿이 10초간 `BACKGROUND`를 쉬지 않고 요청하는 동안 `DETAIL`도 쉬지 않고 요청 | `DETAIL`이 받은 합이 `detailShare × ratePerSec × 10` 이상, 그 값의 1.5배 + `burst` 이하. `BACKGROUND`가 받은 합이 `backgroundShare × ratePerSec × 10 − burst` 이상 (몫 보존, 상세 몫 소진) |
| B9 | 다른 등급은 쉬고 `DETAIL`만 10초간 쉬지 않고 요청 | `DETAIL`이 받은 합이 `0.9 × ratePerSec × 10` 이상 (남는 몫을 씀) |
| B10 | `BACKGROUND`와 `DETAIL`이 쉬지 않고 요청하는 중에 `CHECKOUT`이 1초에 `ratePerSec`번 요청 | `CHECKOUT`의 거절이 처음 1초를 빼고 10% 이하 (높은 등급이 낮은 등급 몫을 가져감) |
| B11 | `DETAIL`이 쉬어 칸이 가득 찬 뒤 `BACKGROUND`가 버킷을 비울 만큼 요청하고 곧바로 `DETAIL` 1 | `DETAIL`이 1을 받음 (낮은 등급이 높은 등급 몫을 못 가져감) |
| B12 | 빈 키에 S2 설정(`permits 10, per 1s, windowAligned`), 기본 `checkoutFloor` | 칸 크기가 1절 예의 표와 같음(해시 값으로 확인). `BACKGROUND`가 1 이상 받음 |
| B13 | S2 설정으로 30초간 네 등급이 섞여 쉬지 않고 요청 | 시계에 맞춘 어느 1초 구간에서도 받은 합이 10 이하 |
| B14 | 1단계 형식의 해시(`tokens` 필드만 있음)가 있는 키 | 2단계 형식으로 새로 만들고 B1과 같은 결과 |
| B15 | `permits 10, per 1d`의 느린 한도로 한 번 호출 | 키의 TTL이 `2 × burst / ratePerSec`초 이상 |

`budget_report.lua` (Redis 통합 테스트):

| # | 상황 | 기대 |
| --- | --- | --- |
| R1 | 빈 키에 `THROTTLED` | `effectivePermits = floor(permits / 2)`, `lowered = 1`, 모든 칸 0 |
| R2 | R1 직후 `cooldownMs` 안에 `THROTTLED` 다시 | `effectivePermits` 그대로, `lowered = 0` |
| R3 | `cooldownMs`가 지날 때마다 `THROTTLED`를 계속 | `minPermits` 아래로 내려가지 않음 |
| R4 | R1 뒤 보고 없이 `recoverIntervalMs × 3`만큼 흐른 뒤 `acquire` | `effectivePermits = floor(permits / 2) + 3 × step`. 상한을 넘지 않음 |
| R5 | R1 뒤 `acquire`를 계속 | 받은 합의 증가가 낮춘 한도의 `ratePerSec`을 따름 (B6과 같은 식에 낮춘 값) |
| R6 | `BLOCKED`, `untilMs = now + 1초` | 1초 동안 네 등급 모두 0. 그 뒤 다시 받음 |
| R7 | `BLOCKED`, `untilMs = 0` | `blockedUntilMs = now + defaultBlockMs` |
| R8 | `BLOCKED` 두 번, 두 번째 `untilMs`가 더 이름 | `blockedUntilMs`는 늦은 쪽 |
| R9 | `BLOCKED` 뒤 차단이 풀리고 `recoverIntervalMs`가 흐르기 전 | 회복 없음 (`cleanSinceMs = blockedUntilMs`) |
| R10 | 차단 시간이 1시간보다 긴 `BLOCKED` | 키의 TTL이 남은 차단 시간 + 60초 이상 |

파라미터 계산 (`app.budget`의 단위 테스트):

| # | 상황 | 기대 |
| --- | --- | --- |
| P1 | S1 한도 | `burst 10`, `ratePerSec 9.83`, 칸 `2 / 1 / 1 / 6` |
| P2 | S2 한도 | `burst 3`, `ratePerSec 7`. `checkoutFloor`가 2면 칸 `2 / 0 / 0 / 1`, 1이면 `1 / 1 / 0 / 1` |
| P3 | `permits 5, per 500ms, windowAligned` | `burst 2`, `ratePerSec 6` |
| P4 | `windowAligned`에 `permits 1` | 기동 때 거부 |
| P5 | `detailShare + listWaitShare ≥ 1`이나 음수 | 기동 때 거부 |
| P6 | 몫이 0보다 큰데 칸이 0인 등급이 생기는 설정 | 기동 때 경고 로그 한 줄 |

`BudgetClient`:

| # | 상황 | 기대 |
| --- | --- | --- |
| L1 | 임대를 받은 뒤 `lease-ttl-ms`가 지남 | 남은 임대가 버려지고 다음 호출이 Lua를 다시 실행 |
| L5 | `windowAligned`에서 구간 경계 직전에 임대를 받음 | 경계가 지나면 남은 임대가 버려지고 다음 호출이 Lua를 다시 실행 |
| L2 | 임대를 다 씀 | 다음 호출이 Lua를 다시 실행 |
| L3 | Lua가 0을 돌려줌 | false. 대기 없음 |
| L4 | Redis에 닿지 않음 | false. 예외를 밖으로 던지지 않음. 경고 로그 |
| L6 | `BACKGROUND` 임대가 남은 상태에서 `report(Throttled)` | 다음 `BACKGROUND` 호출이 남은 임대를 쓰지 않고 Lua를 다시 실행 (한도 초과 뒤 남은 임대로 호출이 안 나감) |
| L7 | L6에서 Redis에 닿지 않음 | 임대는 버려짐. 예외 없음. 경고 로그 |
| L8 | `DETAIL`, `LIST_WAIT`를 두 번 부름 | 부를 때마다 Lua를 `want = 1`로 실행. 예외 없음 |
| L9 | `report(Blocked(until))` | Lua에 `untilMs = until`의 epoch 밀리초가 넘어감. `until`이 null이면 0 |
| L10 | `BudgetReader.backgroundRatePerSec`: 빈 키, 실효 한도를 반으로 낮춘 키, 차단 중인 키, Redis에 닿지 않음 | S1에서 각각 `9.83 × backgroundShare`(기본 0.75), 낮춘 한도로 계산한 값 × `backgroundShare`, 0, `9.83 × backgroundShare`. 예외 없음 |

게이트웨이 (어댑터와 `BudgetClient`를 가짜로 바꿔서):

| # | 상황 | 기대 |
| --- | --- | --- |
| G1 | 예산 없음 | `NoBudget`. 어댑터 호출 0회 |
| G2 | 어댑터가 `Throttled` | `Throttled`. 지표 증가 |
| G3 | 어댑터가 `Ok` | `Ok`. 관측이 그대로 전달됨 |
| G4 | 어댑터가 `Throttled` | `report(sid, Throttled)` 1회 |
| G5 | 어댑터가 `Blocked(until)` | `Throttled(until)`. `report(sid, Blocked(until))` 1회 |
| G6 | 어댑터가 `Ok`이나 `Failed` | `report` 0회 |
| G7 | `priceCheck`에서 어댑터가 `Blocked` | G5와 같음. 예산은 `CHECKOUT`으로 1회만 받음 |

3단계: 격벽을 더한 게이트웨이는 10 문서 7절의 BH1 ~ BH9를 통과해야 한다. BH9는 위 G1 ~ G7이 호출이 실행기 스레드에서 일어나는 것만 다르고 기대는 그대로임을 확인한다. 여러 인스턴스가 같은 Redis에서 예산을 나눠 쓰는 시험은 RP3, RP4(10 문서 7절)다.

B6, B7, B8, B9, B10, B13은 몇 초에서 몇 분이 걸리므로 `@Tag("slow")`를 붙인다(00 문서).

## 7. 알려진 한계

1단계에서 적어 둔 셋은 2단계에서 이렇게 정했다.

| 1단계의 한계 | 결정 | 절 |
| --- | --- | --- |
| 예산 키의 TTL(1시간)이 느린 한도에서 버킷이 다시 차는 시간보다 짧음 | TTL을 1시간, 버킷이 두 번 차는 시간, 남은 차단 시간 + 60초 중 큰 값으로 둔다 | 2 |
| `checkoutFloor ≥ burst`면 `BACKGROUND`가 토큰을 받지 못함 | 거부하지 않고 `capC = min(checkoutFloor, burst − 1)`로 줄인다. 실효 한도가 실행 중에 바뀌기 때문이다 | 1 |
| `per`가 1초보다 짧은 `windowAligned` 한도에서 `ratePerSec`이 음수 | `windowAligned`의 `burst`를 `ceil(P / 4)` 이하로 묶고, `permits < 2`는 기동 때 거부한다 | 1 |

2단계에 남는 것:

- 다른 인스턴스의 임대는 한도 초과 보고 뒤에도 끝날 때까지 쓰일 수 있다(4절). 3단계.
- 3단계에서 격벽을 넣었다(5.2절). 상세 재조회와 리스트 대기의 실행기는 공급사 사이에 함께 쓰는 채로 두었고, 느린 공급사가 그 스레드를 잡는 시간은 `timeout + grace-ms`로 묶인다(10 문서 3.5절).
- Redis가 재시작하면 실효 한도와 차단 기록이 사라진다. 설계 3.6의 "재시작을 감지하면 임대 기간만큼 새 발급을 미룸"은 3단계(E1)에서 한다.
- S2처럼 구간이 1초인 공급사는 구간 경계의 여유 때문에 한도의 70%만 쓴다(1절).
- 수집 처리량이 워커 수에 막히면(1단계 1-47에서 워커 4개로 분당 약 390건), `BACKGROUND` 임대로 받은 토큰 중 일부가 쓰이지 못하고 만료로 버려진다. 다른 등급의 몫을 빼앗지는 않으므로 안전 문제는 아니고 예산 이용률이 낮아질 뿐이다. 워커 수는 07 문서의 일이다.
