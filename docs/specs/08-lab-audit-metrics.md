# 08. 실험 실행기, 사후 대조, 지표

모듈 `lab`, 패키지 `app.audit`, 디렉터리 `load/`, `scenarios/`. 범위는 1단계와 2단계다.

- 1단계: 리스트와 결제 확인의 측정, 불변식 I1·I2·I4와 품질 하한 Q1 ~ Q3의 판정, 계산선과 이론 한계, G1.
- 2단계: 2단계 명세(04, 06, 07, 09)가 더한 지표(2절), 상세의 대조용 기록(1절), 이상선(작업 2-21), 리스트의 정직함과 가격 일치율(2-22), 부하 스크립트의 상세·서버 간 조회·필터(2-23), 판정 U1·U2·U4(2-24), 2단계 실험 2-25 ~ 2-33의 설정(4절).

각 절에서 2단계가 1단계와 달라지는 곳은 **2단계에서 바뀜** 또는 "(2단계)"로 표시한다. 1단계의 측정과 판정은 2단계에서도 그대로 쓴다.

## 1. 대조용 기록 (`app.audit`)

`app`은 판정하지 않는다. 무엇을 응답했는지만 Kafka에 남기고, 판정은 실행이 끝난 뒤 `lab`이 한다.

토픽 `audit-events`, 키는 `requestId`, 파티션 3, 보관 1일. 값은 아래 셋 중 하나의 JSON이고 `type` 필드로 구분한다.

```kotlin
interface AuditRecorder {
    fun listSample(record: ListSample)
    fun coverageSnapshot(record: CoverageSnapshot)
    fun quote(record: QuoteRecord)
}

data class ListSample(            // type = "LIST_SAMPLE"
    val requestId: String, val atMs: Long, val clientId: String,
    val regionId: String, val stayKey: String,
    val firstPage: Boolean,       // 커서 없이 부른 요청이면 true
    val items: List<ListSampleItem>,
)
data class ListSampleItem(
    val propertyId: String, val supplierId: String, val roomTypeId: String,
    val optionId: String, val rateType: String, val totalMinor: Long, val confirmedAtMs: Long,
)

data class CoverageSnapshot(      // type = "COVERAGE_SNAPSHOT"
    val requestId: String, val atMs: Long,
    val regionId: String, val stayKey: String,
    val listablePropertyIds: List<String>,   // 그 시각에 리스트에 실릴 수 있는 숙소 전부
)

data class QuoteRecord(           // type = "QUOTE"
    val requestId: String, val atMs: Long, val clientId: String,
    val supplierId: String, val propertyId: String, val roomTypeId: String, val optionId: String,
    val rateType: String, val stayKey: String,
    val displayedTotalMinor: Long,
    val result: String,           // MATCH | CHANGED | SOLD_OUT | UNVERIFIED
    val reason: String?,          // UNVERIFIED일 때
    val totalMinor: Long?, val validUntilMs: Long?,
)
```

규칙:

- `ListSample`은 리스트 응답의 `metasearchlayer.audit.list-sample-rate`(기본 0.02)만 남긴다. 뽑을지는 `requestId`의 해시로 정한다.
- `CoverageSnapshot`은 `metasearchlayer.audit.coverage-sample-rate`(기본 0.01)의 리스트 요청에서 남긴다. 그 지역의 숙소 전부를 저장소에서 읽어 실릴 수 있는 것을 모은다. 요청의 응답 경로 밖(별도 실행기)에서 한다.
- `QuoteRecord`는 모든 결제 확인에서 남긴다.
- 기록 발행은 응답을 늦추거나 실패시키지 않는다. 발행 실패는 지표로만 센다.
- `requestId`는 요청 헤더 `X-Request-Id`에서 받고 없으면 만든다. `clientId`는 `X-Client-Id`에서 받고 없으면 `"anonymous"`다.

## 2. 지표

`app`의 지표다. mock 공급사의 지표는 03 문서에 있다.

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_gateway_calls_total` | counter | `sid`, `op`(`rates`, `price_check`), `class`, `outcome`(`ok`, `no_budget`, `throttled`, `failed`) | 게이트웨이 호출 |
| `metasearchlayer_gateway_calls_on_browse_total` | counter | `endpoint` | 탐색 요청을 처리하는 스레드에서 일어난 게이트웨이 호출. 0이어야 한다 |
| `metasearchlayer_budget_granted_total` | counter | `sid`, `class` | 받은 토큰 수 |
| `metasearchlayer_sync_calls_total` | counter | `sid`, `outcome` | 수집 워커의 공급사 호출 |
| `metasearchlayer_sync_items_per_call` | histogram | `sid` | 호출 하나에 실린 숙소 수 |
| `metasearchlayer_observations_published_total` | counter | `sid`, `source`, `result`(`ok`, `failed`) | 발행한 관측 |
| `metasearchlayer_projector_applied_total` | counter | `result`(`applied`, `stale`) | 반영기가 처리한 이벤트 |
| `metasearchlayer_projector_skipped_total` | counter | - | 읽지 못해 건너뛴 메시지 |
| `metasearchlayer_projector_lag_ms` | gauge | - | 가장 최근에 반영한 이벤트의 (지금 − `requestedAtMs`) |
| `metasearchlayer_list_seconds` | histogram | - | 리스트 응답 시간 |
| `metasearchlayer_list_scanned` | histogram | - | 리스트 요청 하나가 살펴본 숙소 수 |
| `metasearchlayer_quote_total` | counter | `sid`, `result`, `reason` | 결제 확인 |
| `metasearchlayer_quote_seconds` | histogram | `sid` | 결제 확인 응답 시간 |
| `metasearchlayer_store_memory_bytes` | gauge | - | Redis `used_memory`. 10초마다 읽는다 |
| `metasearchlayer_adapter_unmapped_total` | counter | `sid` | 서비스 쪽 ID로 바꾸지 못해 버린 항목 |
| `metasearchlayer_audit_publish_failed_total` | counter | `type` | 대조용 기록 발행 실패 |

`metasearchlayer_gateway_calls_on_browse_total`은 이렇게 센다: `app.catalog`의 요청 필터가 스레드에 표시를 달고, 게이트웨이가 호출될 때 그 표시가 있으면 올린다. 구조 규칙 R5가 컴파일 시점의 보장이라면 이것은 실행 시점의 보장이다.

### 2.1 2단계에서 라벨 값이 더해지는 지표

이름과 종류는 그대로이고 라벨이 받는 값만 늘어난다.

| 이름 | 더해지는 값 | 정한 곳 |
| --- | --- | --- |
| `metasearchlayer_gateway_calls_total` | `class`에 `DETAIL`, `LIST_WAIT` | 04 문서 1.1 |
| `metasearchlayer_gateway_calls_on_browse_total` | `endpoint`에 `partner` | 06 문서 5절 |
| `metasearchlayer_budget_granted_total` | `class`에 `DETAIL`, `LIST_WAIT` | 04 문서 5.1 |
| `metasearchlayer_observations_published_total` | `source`에 `DETAIL` | 09 문서 3절 |
| `metasearchlayer_audit_publish_failed_total` | `type`에 `DETAIL_SAMPLE` | 이 문서 1절 |

### 2.2 2단계에 더하는 지표

종류와 라벨은 정한 문서의 정의를 그대로 옮겨 적는다. 뜻이 어긋나면 정한 문서가 맞다.

| 이름 | 종류 | 라벨 | 뜻 | 정한 곳 |
| --- | --- | --- | --- | --- |
| `metasearchlayer_budget_limit_signals_total` | counter | `sid`, `signal`(`throttled`, `blocked`) | `report`를 부른 횟수 | 04 문서 5.1 |
| `metasearchlayer_budget_effective_permits` | gauge | `sid` | Lua가 돌려준 마지막 `effectivePermits` | 04 문서 5.1 |
| `metasearchlayer_budget_blocked_until_ms` | gauge | `sid` | Lua가 돌려준 마지막 `blockedUntilMs`. 차단 중인지 보는 용도 | 04 문서 5.1 |
| `metasearchlayer_list_wait_total` | counter | `outcome`(`ListWaitOutcome`) | `ListWait.await`의 결과 | 06 문서 1.2 |
| `metasearchlayer_list_wait_seconds` | histogram | - | 리스트 요청이 기다린 시간(`RECENT`, `DISABLED` 제외) | 06 문서 1.2 |
| `metasearchlayer_list_nowait_seconds` | histogram | - | 기다리지 않은 리스트 요청만의 응답 시간. 참고용 | 06 문서 1.2 |
| `metasearchlayer_detail_seconds` | histogram | - | 상세 응답 시간 | 06 문서 4절 |
| `metasearchlayer_partner_seconds` | histogram | - | 서버 간 조회 응답 시간 | 06 문서 5절 |
| `metasearchlayer_partner_items_total` | counter | `priced`(`true`, `false`) | 서버 간 조회가 응답한 숙소 수. 가격 응답률의 원천 | 06 문서 5절 |
| `metasearchlayer_partner_deadline_missed_total` | counter | - | 시한을 넘겨 모두 null로 답한 요청 | 06 문서 5절 |
| `metasearchlayer_detail_requests_total` | counter | `called`(`true`, `false`) | 상세 요청 수. 시작한 재조회 중 하나라도 어댑터까지 갔으면 `true` | 09 문서 8절 |
| `metasearchlayer_detail_refetch_total` | counter | `sid`, `class`(`DETAIL`, `CHECKOUT`), `outcome`(`RefetchOutcome`), `joined`(`true`, `false`) | 공급사별 판단과 재조회의 결과 | 09 문서 8절 |
| `metasearchlayer_detail_refetch_wait_seconds` | histogram | - | 재조회가 있었던 상세 요청이 기다린 시간 | 09 문서 8절 |
| `metasearchlayer_detail_piggyback_items` | histogram | `sid` | 재조회 호출 하나에 끼워 실은 숙소 수 | 09 문서 8절 |
| `metasearchlayer_detail_client_capped_total` | counter | - | 클라이언트별 상한에 걸린 요청 | 09 문서 8절 |
| `metasearchlayer_sync_workers` | gauge | `sid` | 지금 일하는 수집 워커 수(07 문서 11절의 `W`). `workers`를 고정하면 그 값 | 이 문서 (07 문서 11절이 제안) |
| `metasearchlayer_demand_signals_dropped_total` | counter | `channel`(`LIST`, `DETAIL`, `PARTNER`) | 클라이언트별 상한에 걸려 버린 수요 신호 | 이 문서 (07 문서 7절이 제안) |
| `metasearchlayer_rate_estimator_skipped_total` | counter | `reason`(`unreadable`, `checkout`, `stale`) | 변경 빈도 추정 소비자가 통계에 넣지 않은 메시지. `unreadable`은 역직렬화 실패, `checkout`은 `source`가 `CHECKOUT`이라 쓰지 않은 것, `stale`은 `rate_observe.lua`가 `{0}`을 돌려준 것(중복이나 늦게 도착) | 이 문서 (05 문서 8절, 07 문서 8절이 제안) |
| `metasearchlayer_sync_targets` | gauge | `sid` | 마지막 일정 계산의 대상 수 `N`(07 문서 3절 2) | 이 문서 (6절 이론 한계) |
| `metasearchlayer_sync_observation_rate` | gauge | `sid` | 마지막 일정 계산의 초당 관측 수 `R`(07 문서 3절 2, 2단계 식) | 이 문서 (6절 이론 한계) |

이름을 이 문서가 정한 다섯(`sync_workers`, `demand_signals_dropped_total`, `rate_estimator_skipped_total`, `sync_targets`, `sync_observation_rate`)은 `app.sync`가 올린다. 07 문서는 이것을 제안만 했으므로 구현 작업(2-6, 2-7, 2-9)이 이 표의 이름을 쓴다.

**히스토그램의 버킷 경계 (2단계).** 6절의 판정은 분위수를 보간하지 않고 버킷의 개수로 한다(`le` 버킷의 수 ÷ 전체 수). 그래서 아래 경계를 Micrometer의 `serviceLevelObjectives`로 반드시 둔다. 이름, 종류, 라벨은 바뀌지 않는다.

| 지표 | 경계 (초) | 쓰는 판정 |
| --- | --- | --- |
| `metasearchlayer_list_seconds`, `metasearchlayer_list_nowait_seconds` | 0.3 | N1 |
| `metasearchlayer_detail_seconds` | 0.3, `(metasearchlayer.detail.wait-cap-ms + 100) ÷ 1000` | I1, N1 |
| `metasearchlayer_partner_seconds` | `metasearchlayer.partner.deadline-ms ÷ 1000` | N1 |

경계가 설정값에서 오는 것은 앱이 기동할 때 그 설정으로 계산해 둔다. 실험 설정이 `detail.waitCap`을 바꾸면(4절) 경계도 따라 바뀐다.

### 2.3 mock 공급사의 지표 (03 문서 7절)

정의는 03 문서에 있다. `lab`이 읽는 것이라 2단계에 더해진 값과 함께 옮겨 적는다.

| 이름 | 종류 | 라벨 | 2단계에서 더해진 것 |
| --- | --- | --- | --- |
| `mocksupplier_requests_total` | counter | `sid`, `endpoint`(`rates`, `price_check`, `availability`), `outcome`(`ok`, `rate_limited`, `blocked`, `unavailable`, `unauthorized`, `bad_request`) | `endpoint="availability"`(방언 B의 요금 조회), `outcome="blocked"`(방언 B의 차단 중 요청) |
| `mocksupplier_window_requests_max` | gauge | `sid` | - |
| `mocksupplier_response_seconds` | histogram | `sid`, `endpoint` | 새 지표 |

방언 B의 `rate_limited`는 차단을 시작시킨 요청이고, `blocked`는 차단 중에 들어와 거부된 요청이다(03 문서 7절). 6절의 I2가 둘을 다르게 센다.

## 3. 부하 스크립트 (`load/browse.js`)

k6 스크립트 하나다. 설정은 환경 변수로 받는다.

| 변수 | 뜻 |
| --- | --- |
| `BASE_URL` | `app`의 주소 |
| `SEED`, `PROPERTIES`, `REGIONS` | 지역과 숙소 순위를 `app`과 같게 뽑기 위한 값 |
| `LIST_RPS` | 리스트 요청의 초당 도착 수 (첫 페이지 기준) |
| `SHAPE` | `constant` \| `burst:<배수>:<도달 초>:<유지 초>` |
| `REGION_ZIPF`, `COMBO_ZIPF` | 지역과 조합의 편중 |
| `STAY_UNIVERSE` | 조합 후보의 수. 기본 200. 체크인 1 ~ 60일 뒤, 박수 1 ~ 3, 인원 `2-0`·`1-0`·`2-1`·`3-0`에서 만든다 |
| `SCROLL_MEAN` | 한 사용자가 넘기는 페이지 수의 평균. 기하 분포. 기본 3 |
| `CHECKOUT_RATIO` | 리스트를 본 사용자 중 결제 확인으로 가는 비율. 기본 0.01 |
| `DURATION` | 실행 시간 |

가상 사용자 한 명의 흐름:

1. 지역과 조합을 편중에 따라 고른다.
2. 리스트 첫 페이지를 부르고, 뽑은 페이지 수만큼 `nextCursor`로 이어 부른다. 페이지 사이에 0.5 ~ 2초 쉰다.
3. `CHECKOUT_RATIO`의 확률로, 본 숙소 중 하나를 골라 그 응답의 가격으로 `quote`를 부른다. 고르고 부르기까지 5 ~ 30초 쉰다. 리스트 응답에는 옵션 ID가 없으므로 실험 전용 헤더 `X-Debug-Option: true`를 붙여 응답에 `roomTypeId`, `optionId`, `rateType`을 함께 받는다(06 문서의 응답에 더해지는 필드이고, 이 헤더가 있을 때만 나온다).
4. 모든 요청에 `X-Client-Id`(가상 사용자 번호)와 `X-Request-Id`를 붙인다.

k6의 요약은 `--summary-export`로 파일에 남긴다.

## 4. 실험 설정 (`scenarios/*.yaml`)

1단계에서 쓰는 필드다. 여기 없는 필드가 있으면 실행기가 오류로 끝낸다.

```yaml
name: relaxed
seed: 20261129
data: { properties: 20000, regions: 40, days: 180, losRuleRatio: 0.2 }
suppliers: [S1]                       # deploy/suppliers/<id>.yaml
supplierOverrides:                    # 선택. 프로필 값을 덮어쓴다
  S1: { latencyMultiplier: 1.0, changeRateMultiplier: 1.0 }
traffic:
  demandToBudget: 0.5                 # listRps를 직접 줄 수도 있다. 둘 다 주면 오류
  shape: constant
  regionZipf: 1.0
  comboZipf: 1.2
  stayUniverse: 200
  scrollMean: 3
  checkoutRatio: 0.01
legacyModel: { callsPerListPage: 2, cacheHit: 0.7 }
sync: { policy: uniform, packing: true }
warmStays: 20                         # 시작 전에 seen:stays에 넣을 상위 조합 수
warmup: 2m                            # 부하 전에 수집만 돌리는 시간
duration: 10m
faults:                               # 선택
  - { at: 4m, supplier: S1, set: { outage: true } }
  - { at: 6m, supplier: S1, set: { outage: false } }
storeMemoryCapMb: 512
assert: [I1, I2, I4, Q1, Q2, Q3]
```

`assert`에는 I1, I2, I4, Q1, Q2, Q3, G1을 쓸 수 있다.

`demandToBudget`에서 리스트 도착 수를 구하는 식:

```
한 사용자의 페이지 수 = scrollMean
리스트 요청 수/초 = listRps × scrollMean
계산선 호출/초 = 리스트 요청 수/초 × callsPerListPage × (1 − cacheHit) + listRps × checkoutRatio
demandToBudget = 계산선 호출/초 ÷ Σ 공급사의 (permits ÷ per초)
```

## 5. `lab run <설정 파일>`

1. 설정을 읽고 검증한다.
2. `deploy/compose.yaml`로 Redis, Kafka, Prometheus, `mock-supplier`, `app`을 띄운다. 시드와 데이터 규모, 수집 설정은 환경 변수로 넘긴다.
3. 모두 건강해질 때까지 기다린다(최대 2분).
4. `POST /admin/reset`, 그리고 `supplierOverrides`를 `PUT /admin/suppliers/{sid}/chaos`로 건다.
5. `warmStays`만큼 `seen:stays`에 넣고 `warmup` 동안 기다린다.
6. k6를 띄운다. `faults`는 정해진 시각에 관리용 API로 건다.
7. k6가 끝나면 30초 기다린 뒤 수집한다.
   - Prometheus 조회 API로 2절과 03 문서의 지표
   - `audit-events` 토픽 전부
   - k6 요약
8. 사후 대조와 판정(6절)을 하고 `results/<name>-<시각>/`에 쓴다.
9. Compose를 내린다. `--keep` 옵션이 있으면 내리지 않는다.
10. 판정이 모두 통과면 0, 하나라도 실패면 1, 실행 자체가 실패면 2로 끝난다.

결과 디렉터리:

```
results/<name>-<yyyyMMdd-HHmmss>/
  scenario.yaml        쓴 설정 그대로
  summary.json         7절
  k6-summary.json
  audit-events.jsonl
  metrics.json         수집한 지표 원본
  environment.json     이미지 태그, JVM 옵션, CPU와 메모리, OS
```

## 6. 사후 대조와 판정 (`lab.audit`)

정답은 mock 공급사의 관리용 API에서 얻는다(03 문서).

**측정값**

| 이름 | 계산 |
| --- | --- |
| `realtimeMatchRate` | `ListSample`의 항목마다 `GET /admin/truth/option?...&at=atMs`와 비교. 팔 수 있고 금액이 같으면 일치. 일치 수 ÷ 전체 항목 수 |
| `listInclusionRate` | `CoverageSnapshot`마다 `GET /admin/truth/bookable?...&at=atMs`와 비교. `\|listable ∩ bookable\| ÷ \|bookable\|`. `bookable`이 비면 그 기록은 뺀다 |
| `listInclusionTop80` | (지역, 조합)을 `ListSample`에 나온 횟수 순으로 늘어놓고 누적 80%까지의 조건에 속한 `CoverageSnapshot`만으로 계산한 `listInclusionRate` |
| `emptyListWithBookable` | `ListSample` 중 `items`가 비었고 `firstPage`가 true인데 그 시각 `bookable`이 비어 있지 않은 건수 |
| `quoteCounts` | `QuoteRecord`의 `result`별, `reason`별 건수 |
| `selectionFailureRate` | (`CHANGED` + `SOLD_OUT`) ÷ (`MATCH` + `CHANGED` + `SOLD_OUT`) |
| `supplierCallsPerSec` | mock 지표 `mocksupplier_requests_total`의 실행 구간 평균. 공급사별 |
| `pricesPerCall` | `metasearchlayer_projector_applied_total{result="applied"}` ÷ 공급사 호출 수 |
| `supplierCallsPerSecBeforeBurst`, `supplierCallsPerSecDuringBurst` | `traffic.shape`이 burst일 때만. 평상시 구간과 버스트 유지 구간에서 `mocksupplier_requests_total`의 증가량(공급사 합) ÷ 구간 초. 구간은 아래 G1에서 정한다. burst가 아니거나 평상시 구간이 20초 미만이면 없다(null) |
| `listP95Ms`, `quoteP95Ms` | 히스토그램에서 |
| `legacyCallsPerSec` | 4절의 식에 실제 들어온 요청 수를 넣은 값 (계산선) |
| `demandToBudgetActual` | `legacyCallsPerSec` ÷ 공급사 한도 합 |
| `theoreticalFreshness` | 아래 식 (이론 한계) |

1단계의 이론 한계는 `uniform` 정책에 대한 것이다. 대상 수 `N`, 초당 관측 수 `R`, 대상 하나의 평균 변경 빈도 `Δ`(초당. `GET /admin/truth/changes`에서 변경 수 ÷ 단위 수 ÷ 구간 초, 조합 하나가 걸치는 단위 수를 곱한다)일 때:

```
T = N ÷ R                              # 한 바퀴 도는 시간
theoreticalFreshness = (1 − exp(−Δ × T)) ÷ (Δ × T)
```

주기적으로 갱신할 때 임의 시점에 값이 맞을 확률이다(1.7절의 선행 연구). `realtimeMatchRate`와 나란히 보고한다. 발표된 최적 배분에 대한 이론 한계는 2단계에서 더한다.

**판정**

| 항목 | 통과 조건 |
| --- | --- |
| I1 | `metasearchlayer_gateway_calls_on_browse_total`의 합이 0. `faults`에 `outage`가 있으면, 그 구간의 `listP95Ms`가 그 전 구간의 110% 이하 |
| I2 | 공급사마다 `mocksupplier_requests_total{outcome="rate_limited"}`가 0이고 `mocksupplier_window_requests_max`가 그 공급사의 `permits` 이하 |
| I4 | `result`가 `MATCH`나 `CHANGED`인 `QuoteRecord`마다, mock의 `GET /admin/price-checks`에 같은 대상·같은 금액으로 그 요청 시각 직전(`checkout.timeout-ms` 이내)에 내준 기록이 있다. 없는 건수가 0 |
| Q1 | `listInclusionTop80`이 0.95 이상이고 `emptyListWithBookable`이 0 |
| Q2 | `reason`이 `NO_BUDGET`인 `QuoteRecord`가 0 |
| Q3 | `metasearchlayer_store_memory_bytes`의 최댓값이 `storeMemoryCapMb` 이하 |
| G1 | `traffic.shape`이 burst면, 버스트 전 평상시 구간과 버스트 유지 구간의 공급사 호출률(초당, 공급사 합)을 비교해 변화가 5% 이내(`abs(유지 − 평상시) ÷ 평상시 <= 0.05`. 평상시가 0이면 유지도 0일 때만 통과). 두 구간의 길이가 달라도 초당 호출률로 비교한다. 평상시 구간이 20초 미만이면 판정 불가. shape이 burst가 아니면 판정 불가 |

G1의 구간(`load/browse.js`의 단계와 같다). `burst:<배수>:<도달 초>:<유지 초>`와 `DURATION`(초)에서 `pre = min(30, floor(DURATION ÷ 4))`로 두면, 부하 시작을 0초로 하여:

| 구간 | 시작 | 끝 |
| --- | --- | --- |
| 평상시 | 0 | `pre` |
| 버스트 유지 | `pre + 도달 초` | `pre + 도달 초 + 유지 초` |

올라가는 구간(`pre`부터 `pre + 도달 초`)은 어느 쪽에도 넣지 않는다. `pre`가 20초 미만이면(`DURATION`이 80초 미만) 평상시 구간이 너무 짧아 판정 불가다. 비교하려는 것은 평상시에서 배수만큼 뛰어도 공급사 호출률이 같은지이므로 기준은 평상시 구간이다. 유지 구간도 10초(스크레이프 간격 5초의 2배) 미만이면 판정 불가다. 두 구간 중 어느 쪽이든 Prometheus가 값을 주지 못하면(결과가 비거나 NaN) 0으로 치지 않고 "측정 없음"으로 두어 판정 불가다. 변화 비교는 부동소수점 오차로 정확히 5%가 실패하지 않도록 호출 수를 교차 곱셈해 한다(`20 × abs(유지 호출 수 × 평상시 초 − 평상시 호출 수 × 유지 초) <= 평상시 호출 수 × 유지 초`). 예: `burst:100:10:300`, 10분이면 평상시 0 ~ 30초, 유지 40 ~ 340초.

I4를 정답 가격과 직접 비교하지 않는 이유: 공급사는 가격 확인 응답을 유효 시간 동안 고정해 준다(03 문서). 그 값으로 진행한 결제는 그사이 가격이 변했어도 옳다. 확인할 것은 "응답한 금액이 공급사가 실제로 내준 금액인가"다.

## 7. `summary.json`

```json
{
  "name": "relaxed", "startedAtMs": 0, "durationSec": 600, "seed": 20261129,
  "measures": {
    "realtimeMatchRate": 0.0, "listInclusionRate": 0.0, "listInclusionTop80": 0.0,
    "emptyListWithBookable": 0, "selectionFailureRate": 0.0,
    "quoteCounts": { "MATCH": 0, "CHANGED": 0, "SOLD_OUT": 0, "UNVERIFIED": { "NO_BUDGET": 0 } },
    "supplierCallsPerSec": { "S1": 0.0 }, "pricesPerCall": 0.0,
    "supplierCallsPerSecBeforeBurst": 0.0, "supplierCallsPerSecDuringBurst": 0.0,
    "listP95Ms": 0, "quoteP95Ms": 0,
    "legacyCallsPerSec": 0.0, "demandToBudgetActual": 0.0, "theoreticalFreshness": 0.0,
    "storeMemoryMaxBytes": 0, "samples": { "listSample": 0, "coverageSnapshot": 0, "quote": 0 }
  },
  "verdicts": { "I1": { "pass": true, "detail": "…" }, "I2": { "pass": true, "detail": "…" } },
  "pass": true
}
```

표본이 너무 적으면(예: `coverageSnapshot`이 30 미만) 그 측정값을 쓰는 판정은 통과도 실패도 아닌 `"pass": null`로 두고 `detail`에 이유를 적는다. 이 경우 종료 코드는 1이다.

## 8. 스윕과 그래프

`lab sweep <설정 파일> --param traffic.demandToBudget --values 0.5,1,2,5,10`은 값마다 `lab run`을 차례로 돌리고 `results/<name>-sweep-<시각>/sweep.csv`에 측정값을 모은다. 그래프는 `lab plot <sweep.csv>`가 SVG로 그린다. 가로축은 스윕한 값, 세로축은 `listInclusionRate`, `realtimeMatchRate`, `supplierCallsPerSec`이고, `legacyCallsPerSec`과 공급사 한도를 선으로 함께 긋는다.

## 9. 테스트로 확인할 것

| # | 상황 | 기대 |
| --- | --- | --- |
| M1 | 정답과 금액이 다른 항목을 넣은 `ListSample` | `realtimeMatchRate`에 불일치로 집계 |
| M2 | `bookable`에 있는데 `listable`에 없는 숙소 | `listInclusionRate`가 그만큼 낮음 |
| M3 | mock이 내준 적 없는 금액의 `MATCH` 기록 | I4 실패 |
| M4 | 유효 시간 안에 고정된 값으로 `MATCH`한 기록, 그사이 정답은 변함 | I4 통과 |
| M5 | `rate_limited`가 1건 | I2 실패 |
| M6 | 탐색 스레드에서 게이트웨이 호출 1건 | I1 실패 |
| M7 | 설정에 모르는 필드 | 오류로 끝남, 종료 코드 2 |
| M8 | 주어진 요청 수와 한도 | `legacyCallsPerSec`과 `demandToBudgetActual`이 손 계산과 일치 |
| M9 | 주어진 `N`, `R`, `Δ` | `theoreticalFreshness`가 손 계산과 일치 |
