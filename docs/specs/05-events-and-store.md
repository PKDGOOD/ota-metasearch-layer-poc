# 05. 이벤트 로그와 가격 저장소

패키지 `core.event`(형식), `app.store`, `app.projector`. 범위는 1단계: 관측값 뷰 하나. 변경 빈도 추정(2단계), 재구축용 압축 토픽(3단계), 정렬 인덱스(4단계)는 그 단계에서 더한다.

원칙: 공급사에서 받은 값은 Kafka에만 쓴다. Redis의 가격 저장소에 쓰는 것은 반영기뿐이다.

## 1. 토픽

| 토픽 | 키 | 파티션 | 보관 | 값 |
| --- | --- | --- | --- | --- |
| `price-observed` | `<sid>:<pid>` | 6 | 7일 | `PriceObservedEvent` JSON |

같은 (공급사, 숙소)의 이벤트는 같은 파티션으로 간다. 순서 보장에 기대지는 않는다. 버전 비교가 순서를 책임진다.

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

## 5. Lua 스크립트 `store_put.lua`

```
KEYS[1] = obs:{<pid>}:<sid>:<stayKey>
ARGV[1] = rateType
ARGV[2] = state
ARGV[3] = version
ARGV[4] = requestedAtMs
ARGV[5] = ttlSeconds
ARGV[6..] = 옵션마다 넷씩: optionId, roomTypeId, totalMinor, currency  (옵션의 version은 ARGV[3]과 같게 쓴다)

반환: 1(반영함) | 0(버전이 같거나 낮아 건너뜀)
```

동작:

1. `s:<rateType>`의 기존 버전을 읽는다. 기존 버전이 `version` 이상이면 0을 돌려주고 끝낸다.
2. 그 요금 유형의 기존 옵션 필드(`o:<rateType>:*`)를 모두 지운다.
3. `s:<rateType>`와 새 옵션 필드를 쓴다.
4. TTL을 맞춘다.

요금 유형 단위로 통째로 갈아 끼운다. 이전 관측에 있던 옵션이 새 관측에 없으면 사라진다.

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

## 8. 테스트로 확인할 것

| # | 상황 | 기대 |
| --- | --- | --- |
| S1 | 버전 10을 쓴 뒤 버전 9를 씀 | 0 반환. 값은 버전 10 그대로 |
| S2 | 같은 버전을 두 번 씀 | 두 번째는 0 반환 |
| S3 | 옵션 3개를 쓴 뒤 더 높은 버전으로 옵션 1개를 씀 | 옵션 1개만 남음 |
| S4 | 요금 유형 A를 쓴 뒤 B를 씀 | 둘 다 남음 |
| S5 | `AVAILABLE`을 쓴 뒤 더 높은 버전으로 `SOLD_OUT`을 씀 | 상태가 품절, 옵션 없음 |
| S6 | 숙소 200개를 `getMany` | Redis 왕복 1회 |
| P1 | 이벤트 100개를 발행하고 반영기를 50개 처리 중에 죽였다가 다시 띄움 | 100개 모두 반영됨. 저장소가 한 번에 처리한 경우와 같음 |
| P2 | 같은 이벤트를 세 번, 순서를 섞어 발행 | 최종 값이 가장 높은 버전의 것 |
| P3 | 깨진 JSON이 섞여 있음 | 건너뛰고 나머지는 반영. 지표 증가 |
| P4 | Kafka에 닿지 않을 때 `publish` | false. 예외 없음 |
