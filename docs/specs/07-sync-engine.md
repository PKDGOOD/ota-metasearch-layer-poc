# 07. 수집 엔진

패키지 `app.sync`. 범위는 1단계: `uniform` 정책, 묶음 채우기, 인스턴스 하나. 변경 빈도 추정과 나머지 정책(2단계), 다중 인스턴스 검증(3단계)은 그 단계에서 더한다.

1단계는 인스턴스가 하나지만 일정의 상태는 Redis에만 둔다.

## 1. 무엇을 수집하나

수집 대상은 (공급사, 숙소, 조합)이다. 조합이 숙소당 수천 개라 전부를 대상으로 삼지 않는다. 1단계의 대상은 **한 번이라도 조회된 (지역, 조합)** 에 속한 것이다.

```kotlin
interface SeenStays {
    /** 리스트 API가 조회마다 부른다. 실패해도 예외를 던지지 않는다. */
    fun touch(regionId: RegionId, stay: StayQuery)
    fun all(): List<Pair<RegionId, StayQuery>>
}
```

Redis 키:

```
seen:stays      zset   "<regionId>|<stayKey>" -> 마지막으로 조회된 시각(ms)
```

- `touch`는 인스턴스 안에서 같은 값을 1초에 한 번만 Redis에 쓴다.
- 체크인이 지난 조합은 일정 계산 때 지운다.
- 실험 설정의 `warm_stays`에 적힌 것은 실행기가 시작할 때 미리 넣는다(08 문서).

수요의 크기(얼마나 자주 조회됐나)는 1단계에서 쓰지 않는다. 2단계에서 `demand:` 키와 함께 넣는다.

## 2. 일정의 Redis 키

```
scorer:{<sid>}                  string  일정 계산을 맡은 인스턴스 ID, TTL 10초
items:{<sid>}:<stayKey>         zset    propertyId -> 다음 마감 시각(ms)
cells:{<sid>}                   zset    stayKey -> 그 조합의 items에서 가장 이른 마감 시각(ms)
```

## 3. 일정 계산 (`uniform`)

공급사마다 `scorer:{<sid>}`를 잡은 인스턴스 하나가 `metasearchlayer.sync.schedule-interval-ms`(기본 5000)마다 한다. 키는 `SET NX PX`로 잡고, 잡고 있는 동안 주기마다 TTL을 늘린다. 못 잡은 인스턴스는 그 공급사의 일정을 계산하지 않는다.

한 번의 계산:

1. `SeenStays.all()`에서 조합을 모은다. 조합마다 그 지역에서 이 공급사가 파는 숙소가 대상이다.
2. 대상 수 `N`과 초당 관측할 수 있는 수 `R`을 구한다.
   - `R = ratePerSec(04 문서) × 실효 묶음 크기 ÷ rateTypes 수 × metasearchlayer.sync.budget-share`(기본 0.9)
   - 실효 묶음 크기는 묶음 채우기를 켜면 `batchSize`, 끄면 1이다(워커가 호출 한 번에 싣는 숙소 수와 같게)
3. `uniform`의 갱신 주기는 모든 대상이 같다: `period = N ÷ R` 초. 하한은 `metasearchlayer.sync.min-period-ms`(기본 10000)다.
4. 대상마다 다음 마감을 정해 `items`에 넣는다.
   - 저장소에 값이 없으면 지금
   - 있으면 `confirmedAt + period`
   - 이미 `items`에 있으면 그대로 둔다 (`ZADD NX`). 되돌리기로 넣은 재시도 마감(4절)을 일정 계산이 앞당겨 덮지 않게 하려는 것이다. 이미 있는 항목의 마감은 워커가 꺼낸 뒤 다음 계산에서 새로 정해진다
5. 조합마다 `items`의 가장 이른 마감을 `cells`에 쓴다.
6. 더는 대상이 아닌 조합의 `items`와 `cells` 항목을 지운다.

저장소의 `confirmedAt`은 `PriceStore.getMany`로 읽는다. 대상이 많으면 조합 단위로 나눠 읽는다.

## 4. 워커

`metasearchlayer.sync.workers`(기본 4)개의 워커가 공급사마다 돈다. 워커 한 바퀴:

1. `cells:{<sid>}`에서 마감이 지금 이전인 조합 중 가장 이른 것을 고른다. 없으면 200ms 쉰다.
2. 그 조합의 `items`에서 숙소를 꺼낸다(`ZPOPMIN`).
   - 묶음 채우기 켬: 마감과 무관하게 이른 순으로 `batchSize`개까지
   - 묶음 채우기 끔: 1개
3. `cells`의 그 조합 값을 `items`에 남은 것의 가장 이른 마감으로 고친다. 남은 것이 없으면 지운다.
4. 요금 유형마다 `SupplierGateway.fetchRates(BACKGROUND)`를 부른다.
5. 결과:

| 결과 | 처리 |
| --- | --- |
| `Ok` | 관측을 발행한다. 발행에 실패하면 아래 "되돌리기" |
| `NoBudget` | 되돌리기. 500ms 쉰다 |
| `Throttled` | 되돌리기. 2초 쉰다 |
| `Failed` | 되돌리기 |

**되돌리기**: 꺼낸 숙소를 `items`에 `지금 + metasearchlayer.sync.retry-delay-ms`(기본 5000)의 마감으로 다시 넣고 `cells`를 고친다.

`Ok`인 경우 꺼낸 숙소를 `items`에 다시 넣지 않는다. 다음 일정 계산이 새 `confirmedAt`으로 마감을 정해 넣는다. 워커가 3과 5 사이에서 죽어도 다음 일정 계산이 그 숙소를 다시 넣으므로 유실되지 않는다.

2 ~ 3은 Lua 스크립트 `sync_pop.lua` 하나로 한다(여러 워커가 같은 숙소를 꺼내지 않게).

```
KEYS[1] = cells:{<sid>}
KEYS[2] = items:{<sid>}:<stayKey>
ARGV[1] = stayKey
ARGV[2] = count
반환: 꺼낸 propertyId 목록
```

요금 유형이 여럿일 때 첫 유형은 성공하고 둘째가 실패하면, 성공한 유형의 관측은 발행하고 숙소는 되돌린다.

## 5. 설정

```yaml
metasearchlayer:
  sync:
    enabled: true
    policy: uniform            # 1단계는 uniform만
    packing: true
    workers: 4
    schedule-interval-ms: 5000
    budget-share: 0.9
    min-period-ms: 10000
    retry-delay-ms: 5000
```

`enabled: false`면 일정 계산과 워커가 모두 돌지 않는다. 테스트와 일부 실험에서 쓴다.

## 6. 테스트로 확인할 것

| # | 상황 | 기대 |
| --- | --- | --- |
| Y1 | 조회된 조합 하나, 숙소 600개, 저장소 비어 있음 | 일정 계산 뒤 `items`에 600개, 모두 마감이 지금 |
| Y2 | Y1에서 워커가 묶음 250으로 돎 | 게이트웨이 호출 한 번에 숙소 250개가 실림 |
| Y3 | 묶음 채우기 끔 | 호출 한 번에 숙소 1개 |
| Y4 | 요금 유형 2개 | 셀 하나에 게이트웨이 호출 2회, 유형이 다름 |
| Y5 | 게이트웨이가 `NoBudget` | 꺼낸 숙소가 `items`에 다시 있음 |
| Y6 | 발행 실패 | 꺼낸 숙소가 `items`에 다시 있음 |
| Y7 | 워커가 숙소를 꺼낸 직후 죽음 | 다음 일정 계산 뒤 그 숙소가 `items`에 다시 있음 |
| Y8 | 워커 4개가 동시에 같은 조합을 처리 | 같은 숙소가 두 워커에 꺼내지지 않음 |
| Y9 | 담당 인스턴스가 사라짐 | TTL 뒤 다른 인스턴스가 `scorer`를 잡고 계산 |
| Y10 | 저장소에 값이 있고 `period`가 60초 | 마감이 `confirmedAt + 60초` |
| Y11 | 체크인이 지난 조합 | `seen:stays`, `items`, `cells`에서 사라짐 |
| Y12 | 묶음 채우기 끔, `batchSize` 250 | `R`이 묶음 채우기 켬일 때의 1/250 |
| Y13 | 되돌리기로 마감을 `지금 + retry-delay-ms`로 넣은 직후 일정 계산 | 그 숙소의 마감이 앞당겨지지 않음 |

## 7. 알려진 한계 (뒤 단계에서 다룸)

- 일정 계산 한 번이 `scorer` 임대(10초)보다 길면 다른 인스턴스가 같은 공급사를 동시에 계산할 수 있다. 다중 인스턴스 검증을 하는 3단계에서 계산 중 연장이나 펜싱으로 다룬다.
