# 05. 이벤트 로그와 가격 저장소

패키지 `core.event`(형식), `app.store`, `app.projector`. 범위는 1단계와 2단계.

- 1단계: 관측값 뷰 하나 (1 ~ 7절)
- 2단계: 변경 빈도 추정 소비자(8절), 저장소 만료(4절의 TTL 규칙)
- 재구축용 압축 토픽(3단계), 정렬 인덱스(4단계)는 그 단계에서 더한다.

원칙: 공급사에서 받은 값은 Kafka에만 쓴다. Redis의 가격 저장소에 쓰는 것은 반영기뿐이다.

## 1. 토픽

| 토픽 | 키 | 파티션 | 보관 | 값 |
| --- | --- | --- | --- | --- |
| `price-observed` | `<sid>:<pid>` | 6 | 7일 | `PriceObservedEvent` JSON |

같은 (공급사, 숙소)의 이벤트는 같은 파티션으로 간다. 순서 보장에 기대지는 않는다. 버전 비교가 순서를 책임진다.

소비자 그룹:

| 그룹 | 만드는 뷰 | 단계 | 절 |
| --- | --- | --- | --- |
| `store-projector` | 관측값(`obs:`) | 1 | 6 |
| `rate-estimator` | 대상별 변경 관측 통계(`rate:`, `rate-sum:`) | 2 | 8 |

그룹마다 오프셋을 따로 가지므로 한쪽이 밀리거나 멈춰도 다른 쪽은 계속 반영한다.

## 2. 이벤트 형식

```kotlin
data class PriceObservedEvent(
    val eventId: String,              // UUID. 추적용. 중복 판단에는 쓰지 않는다
    val supplierId: String,
    val propertyId: String,
    val stayKey: String,              // StayQuery.key
    val rateType: String,
    val state: String,                // "AVAILABLE" | "SOLD_OUT"
    val options: List<OptionPayload>, // SOLD_OUT이면 빈 목록
    val version: Long,
    val requestedAtMs: Long,
    val source: String,               // "SYNC" | "DETAIL" | "CHECKOUT"
)
data class OptionPayload(
    val roomTypeId: String, val optionId: String,
    val totalMinor: Long, val currency: String, val version: Long,
)
```

`Observation` 하나가 이벤트 하나다. 변환 함수는 `core.event`에 둔다: `Observation.toEvent()`, `PriceObservedEvent.toObservation()`.

모르는 필드는 무시하고 읽는다. 필드를 빼거나 뜻을 바꾸는 것은 계약 변경이다.

2단계에서 형식을 바꾸지 않는다. 변경 빈도 추정에 필요한 "이전 관측과 값이 같은가"는 이벤트에 싣지 않고 소비자가 자기 키에 둔 마지막 지문과 비교해 안다(8절). 싣지 않는 이유:

- 발행하는 쪽(수집 워커, 상세 재조회, 결제 확인)은 저장소를 읽지 않고 발행한다. 이전 값을 실으려면 발행마다 저장소를 읽어야 하고, 동시에 발행하는 둘이 같은 이전 값을 실을 수 있다.
- `version`은 비교에 쓸 수 없다. 버전을 주지 않는 공급사(방언 B)는 요청 시각이 버전이라 값이 그대로여도 늘 커진다(EC-3).

## 3. 발행

```kotlin
interface ObservationPublisher {
    /** 모두 브로커에 기록되면 true. 하나라도 실패하면 false. 예외를 던지지 않는다. */
    fun publish(observations: List<Observation>): Boolean
}
```

- 프로듀서 설정: `acks=all`, 멱등 프로듀서 켬.
- `publish`는 기록 확인을 `metasearchlayer.projector.publish-timeout-ms`(기본 3000)까지 기다린다.
- false를 받은 쪽(수집 워커, 결제 확인)은 그 결과를 버린다. 다시 발행하지 않는다. 수집 워커는 그 셀을 일정에 되돌린다(07 문서).

## 4. 저장소의 Redis 키

```
obs:{<pid>}:<sid>:<stayKey>     hash
```

(공급사, 숙소, 조합) 하나가 해시 하나다. 필드:

| 필드 | 값 |
| --- | --- |
| `s:<rateType>` | `<state>\|<version>\|<requestedAtMs>`. 그 요금 유형의 상태 |
| `o:<rateType>:<optionId>` | `<roomTypeId>\|<totalMinor>\|<currency>\|<version>` |

해시의 TTL은 쓸 때마다 `체크아웃 날짜 다음 날 0시까지`로 맞춘다. 지난 조합은 저절로 사라진다. 7일 미사용 만료는 2단계에서 더한다.

**2단계의 TTL (저장소 만료, 작업 2-20).** 쓸 때마다(`store_put`이 1을 돌려줄 때) 아래 둘 중 이른 쪽으로 맞춘다. 시각은 반영기의 시계(UTC)다.

| 조건 | 만료 시각 | 이유 |
| --- | --- | --- |
| 체크인이 지남 | 체크인 날짜 다음 날 0시(UTC) | 체크인이 지난 조합은 팔 수 없다(FR-25). 수집 대상에서 빠지는 때(07 문서 1절: 체크인이 오늘보다 이전)와 같게 맞춘다 |
| 7일 미사용 | 지금 + `metasearchlayer.store.idle-ttl-ms`(기본 7일) | 7일 동안 새로 반영된 관측이 없으면 지운다 |

- 이미 지난 조합도 1초는 둔다(1단계와 같음).
- "갱신도 조회도 없던 7일"(FR-25)을 둘로 나눠 지킨다. 조회는 `seen:stays`가 맡는다: 7일 동안 조회가 없으면 수집 대상에서 빠진다(07 문서 1절). 갱신은 이 TTL이 맡는다: 대상에서 빠지면 더 쓰이지 않아 7일 뒤 사라진다. 대상으로 남아 있어도 정책이 갱신하지 않는 대상(07 문서 9절의 ρ = 0)은 7일 뒤 사라지고, 다시 수집되면 처음 보는 값으로 다룬다(설계 3.7).
- 메모리 상한(Q3)은 이 만료로 지키고 지표로 잰다. Redis의 `maxmemory` 축출은 쓰지 않는다. 예산과 임대 키(04 문서)가 축출되면 한도를 지킬 수 없다.
- `store_put.lua`의 인자는 바뀌지 않는다. `ttlSeconds`(ARGV[5])를 구하는 식만 바뀐다.
- 07 문서의 `demand:`와 `rate:` 키도 같은 규칙(이른 쪽)을 쓴다. 7일 값은 각자의 설정(`metasearchlayer.sync.seen-ttl-ms`)을 따른다.

**바뀌는 기존 테스트.** `RedisPriceStoreTest`의 `TTL은 체크아웃 다음 날 0시까지다`는 1단계 규칙을 확인한다. 2-20 작업에서 S7의 기대로 바꾼다. 저장소 규칙대로 바꾸기 전에 확인을 받는다. `이미 지난 조합도 TTL 1초로 쓴다`는 그대로 통과해야 한다.

## 5. Lua 스크립트 `store_put.lua`

```
KEYS[1] = obs:{<pid>}:<sid>:<stayKey>
ARGV[1] = rateType
ARGV[2] = state
ARGV[3] = version
ARGV[4] = requestedAtMs
ARGV[5] = ttlSeconds
ARGV[6..] = 옵션마다 넷씩: optionId, roomTypeId, totalMinor, currency  (옵션의 version은 ARGV[3]과 같게 쓴다)

반환: 1(반영함) | 0(버전이 같거나 낮아 값을 바꾸지 않음)
```

동작:

1. `s:<rateType>`의 기존 버전을 읽는다. 기존 버전이 `version`보다 크면 0을 돌려주고 끝낸다.
   - 기존 버전이 `version`과 **같으면**(공급사가 바뀌지 않은 값을 같은 버전으로 다시 준 경우), 상태와 옵션은 그대로 두고 `s:<rateType>`의 `requestedAtMs`만 기존 값보다 늦을 때 `requestedAtMs`로 바꾸고 TTL을 맞춘 뒤 0을 돌려준다(2단계).
2. 그 요금 유형의 기존 옵션 필드(`o:<rateType>:*`)를 모두 지운다.
3. `s:<rateType>`와 새 옵션 필드를 쓴다.
4. TTL을 맞춘다.

요금 유형 단위로 통째로 갈아 끼운다. 이전 관측에 있던 옵션이 새 관측에 없으면 사라진다.

**같은 버전의 확인 시각 갱신 (2단계).** 1단계에서는 같은 버전이면 아무것도 쓰지 않아, 바뀌지 않은 값을 다시 확인해도 `confirmedAt`(요금 유형별 `requestedAt`)이 옛 값으로 남았다. 그 결과 수집의 다음 마감(`confirmedAt + 주기`, 07 문서 3절)이 과거가 되어 바뀌지 않는 숙소일수록 곧바로 다시 수집됐고, 상세 재조회의 나이 판단(09 문서 2절)도 줄지 않았다. 같은 버전이면 값은 그대로 두고 확인 시각만 늦춰서 두 문제를 함께 푼다. 반환값은 그대로 0이라 반영기의 지표(`applied`/`stale`)와 멱등성은 바뀌지 않는다. 버전이 더 낮은 관측은 여전히 아무것도 쓰지 않는다(늦게 도착한 옛 관측이 확인 시각을 앞당기지 않게).

## 6. 반영기

- 소비자 그룹 `store-projector`. 자동 커밋을 끄고, 가져온 묶음을 모두 `store_put`한 뒤에 커밋한다.
- 같은 이벤트를 다시 받아도 `store_put`이 0을 돌려줄 뿐 결과가 같다.
- 역직렬화에 실패한 메시지는 건너뛰고 지표(`metasearchlayer_projector_skipped_total`)를 올린다. 멈추지 않는다.
- Redis 쓰기가 실패하면 커밋하지 않고 같은 묶음을 다시 시도한다. 1초 간격으로 계속한다.

```kotlin
/** app.store(선언과 구현) 밖에서는 app.projector만 참조할 수 있다 (구조 규칙 R4). */
interface PriceStoreWriter {
    fun put(observation: Observation): Boolean      // store_put의 반환값
}
```

## 7. 읽기

```kotlin
interface PriceStore {
    /** 숙소 하나, 조합 하나의 공급사별 값. 값이 없는 공급사는 맵에 없다. */
    fun get(propertyId: PropertyId, stay: StayQuery, suppliers: List<SupplierId>): Map<SupplierId, SupplierStay>

    /** 숙소 여럿을 한 번에. 파이프라인으로 읽는다. */
    fun getMany(propertyIds: List<PropertyId>, stay: StayQuery, suppliersOf: (PropertyId) -> List<SupplierId>): Map<PropertyId, Map<SupplierId, SupplierStay>>
}

data class SupplierStay(
    val supplierId: SupplierId,
    val byRateType: Map<RateType, RateTypeStay>,
) {
    /** 요금 유형 중 하나라도 AVAILABLE이면 true. */
    val available: Boolean
    /** 팔 수 있는 옵션 중 가장 싼 것. 없으면 null. */
    val cheapest: OptionPrice?
    /** 요금 유형별 requestedAt 중 가장 이른 것. */
    val confirmedAt: Instant
}
data class RateTypeStay(val state: StockState, val version: Long, val requestedAt: Instant, val options: List<OptionPrice>)
```

규칙:

- 요금 유형이 여럿인 공급사에서 일부 유형만 저장돼 있으면 있는 것만으로 답한다.
- `getMany`는 Redis 왕복을 숙소 수와 무관하게 한 번으로 한다(파이프라인).
- 읽기는 공급사를 부르지 않고 Kafka에도 닿지 않는다.

## 8. 변경 빈도 추정 소비자 (2단계)

`price-observed`를 읽어 대상별 변경 관측 통계를 쌓는다. 쌓는 키와 Lua 스크립트, 통계에서 변경 빈도를 구하는 식은 07 문서 8절에 있다. 이 절은 소비하는 방법만 정한다.

- 클래스는 `app.sync`에 둔다. 쓰는 키(`rate:`, `rate-sum:`)를 읽는 것이 수집 엔진뿐이라 키를 다루는 코드를 한 패키지에 모은다. 저장소(`obs:`)에는 쓰지 않으므로 구조 규칙 R4와 무관하다.
- 소비자 그룹 `rate-estimator`. 자동 커밋을 끄고, 가져온 묶음을 모두 처리한 뒤에 커밋한다. 처음 붙을 때는 가장 이른 오프셋부터 읽는다.
- 역직렬화에 실패한 메시지는 건너뛴다. 멈추지 않는다.
- Redis 쓰기가 실패하면 커밋하지 않고 같은 묶음을 1초 간격으로 다시 시도한다. 반영기(6절)와 같다.
- 같은 이벤트를 다시 받아도 `rate_observe`가 `{0}`을 돌려줄 뿐 통계가 같다(같거나 이른 `requestedAtMs`는 세지 않는다). 공급사 통계(`rate-sum`)는 `{2, ...}`일 때만 더하므로 다시 받아도 두 번 더하지 않는다.

**쓰는 이벤트.** `source`가 `SYNC`나 `DETAIL`인 것만 쓴다. `CHECKOUT`은 건너뛴다.

- 두 출처는 요금 조회(`fetchRates`)의 결과라 그 요금 유형의 옵션 전체를 담는다.
- 결제 확인은 옵션 하나를 확인한 결과다. 1단계는 품절만 그 요금 유형의 관측으로 발행하고(06 문서), 2단계에서 옵션 단위 갱신을 다시 정할 수 있다. 옵션 일부만 담은 관측을 전체 관측과 비교하면 값이 그대로여도 바뀐 것으로 센다.

**지문.** 이벤트의 값을 아래 문자열로 만들고 CRC32C를 16진수 8자로 쓴다.

```
<state>;<optionId>,<roomTypeId>,<totalMinor>,<currency>;...      옵션은 optionId 순으로 정렬
```

- 옵션의 `version`과 이벤트의 `version`, `requestedAtMs`, `eventId`, `source`는 넣지 않는다. 값이 그대로인데 버전만 바뀌는 공급사(방언 B)가 있다.
- 지문이 다르면 "바뀌어 있었다"로 센다. 32비트라 다른 값이 같은 지문이 될 확률은 비교 한 번에 약 2⁻³²이고, 추정에 주는 영향은 무시한다.

**처리 순서.** 이벤트마다:

1. 지문을 만든다.
2. `rate_observe.lua`(07 문서 8절)를 부른다. `ttlSeconds`는 4절의 2단계 규칙, `maxIntervals`는 `metasearchlayer.sync.rate.max-intervals`.
3. 반환이 `{2, changed, interval}`이면 `rate_sum_add.lua`(07 문서 8절)로 `rate-sum:{<sid>}`의 `n`, `c`, `t`를 한 번에 올린다. 세 필드를 따로 올리지 않는다. 중간에 실패하면 일부만 오른 상태가 남고, 다시 받은 이벤트는 2에서 `{0}`이라 나머지를 채울 수 없기 때문이다.

2와 3 사이에서 실패하면 그 간격은 공급사 통계에서 통째로 빠진다(세 필드 모두). 대상 통계에는 한 번만 들어 있다. 잃는 범위와 받아들이는 이유는 07 문서 8절과 같다.

## 9. 테스트로 확인할 것

| # | 상황 | 기대 |
| --- | --- | --- |
| S1 | 버전 10을 쓴 뒤 버전 9를 씀 | 0 반환. 값은 버전 10 그대로 |
| S2 | 같은 버전을 두 번 씀 | 두 번째는 0 반환 |
| S11 | 같은 버전을 더 늦은 `requestedAtMs`로 다시 씀 (2단계) | 0 반환. 상태와 옵션은 그대로, 그 요금 유형의 `requestedAt`만 늦은 값 |
| S12 | 같은 버전을 더 이른 `requestedAtMs`로 씀 (2단계) | 0 반환. 아무것도 바뀌지 않음 |
| S3 | 옵션 3개를 쓴 뒤 더 높은 버전으로 옵션 1개를 씀 | 옵션 1개만 남음 |
| S4 | 요금 유형 A를 쓴 뒤 B를 씀 | 둘 다 남음 |
| S5 | `AVAILABLE`을 쓴 뒤 더 높은 버전으로 `SOLD_OUT`을 씀 | 상태가 품절, 옵션 없음 |
| S6 | 숙소 200개를 `getMany` | Redis 왕복 1회 |
| P1 | 이벤트 100개를 발행하고 반영기를 50개 처리 중에 죽였다가 다시 띄움 | 100개 모두 반영됨. 저장소가 한 번에 처리한 경우와 같음 |
| P2 | 같은 이벤트를 세 번, 순서를 섞어 발행 | 최종 값이 가장 높은 버전의 것 |
| P3 | 깨진 JSON이 섞여 있음 | 건너뛰고 나머지는 반영. 지표 증가 |
| P4 | Kafka에 닿지 않을 때 `publish` | false. 예외 없음 |

2단계:

| # | 상황 | 기대 |
| --- | --- | --- |
| S7 | 지금 2027-01-05 12:00Z, 체크인 2027-01-10, 2박 | TTL이 체크인 다음 날 0시(2027-01-11 00:00Z)까지, 5.5일 |
| S8 | 지금 2027-01-05 12:00Z, 체크인 2027-03-01 | TTL이 `idle-ttl-ms`(7일) |
| S9 | `idle-ttl-ms` 1분. 쓴 뒤 같은 대상을 다시 쓰지 않음 | TTL이 60초 이하. 다시 쓰면(더 높은 버전) TTL이 60초로 늘어남 |
| S10 | 더 낮은 버전을 써서 0이 반환됨 | TTL이 늘어나지 않음 |
| P5 | 같은 대상, 같은 요금 유형에 지문이 같은 이벤트 둘(버전만 다름) | `n` = 1, `c` = 0 |
| P6 | 옵션 금액이 하나 다른 이벤트 둘 | `n` = 1, `c` = 1. `rate-sum`의 `c`도 1 |
| P7 | `AVAILABLE`에서 `SOLD_OUT`으로 | `c` = 1 |
| P8 | 옵션 순서만 다른 이벤트 둘 | `c` = 0 |
| P9 | `source`가 `CHECKOUT`인 이벤트 | 통계와 `f:`가 그대로 |
| P10 | 요금 유형 A, B가 번갈아 옴 (A, B, A, B) | `n` = 2. A끼리, B끼리만 비교함 |
| P11 | 이벤트 50개를 처리하던 소비자를 25개째에 죽였다가 다시 띄움 | 통계(`rate:`와 `rate-sum:`)가 한 번에 처리한 경우와 같음 |
| P14 | `rate_observe`는 성공하고 `rate_sum_add` 직전에 Redis 쓰기가 실패한 뒤 같은 묶음을 다시 처리 | `rate-sum`의 `n`, `c`, `t`가 모두 그 간격 없이 일관됨(일부만 오르지 않음). 대상 통계는 한 번만 셈 |
| P12 | 대상 100개, 변경 빈도 시간당 2인 포아송 변경(시드 고정)을 15분 간격 관측 200번으로 이벤트를 만들어 소비 | 07 문서 8절의 식으로 구한 대상별 Δ_rt의 평균이 시간당 2의 ±10% 안 |
| P13 | `store-projector`를 멈춘 채 이벤트를 발행 | `rate-estimator`는 계속 통계를 쌓음 |
