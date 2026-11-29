# 08. 실험 실행기, 사후 대조, 지표

모듈 `lab`, 패키지 `app.audit`, 디렉터리 `load/`, `scenarios/`. 범위는 1 ~ 3단계다.

- 1단계: 리스트와 결제 확인의 측정, 불변식 I1·I2·I4와 품질 하한 Q1 ~ Q3의 판정, 계산선과 이론 한계, G1.
- 2단계: 2단계 명세(04, 06, 07, 09)가 더한 지표(2절), 상세의 대조용 기록(1절), 이상선(작업 2-21), 리스트의 정직함과 가격 일치율(2-22), 부하 스크립트의 상세·서버 간 조회·필터(2-23), 판정 U1·U2·U4(2-24), 2단계 실험 2-25 ~ 2-33의 설정(4절).

- 3단계(작업 3-1, 3-11): 앱 여러 대(`replicas`, 4.4, 5절)와 장애 격리 판정 I3(6.6). 규칙의 출처는 [10-stage3-core.md](10-stage3-core.md)다.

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

### 1.1 상세의 기록 (2단계)

**인터페이스 규약 변경.** 2단계는 `core.event`에 기록 하나(`DetailSample`)와 그 부속 타입 둘을 더하고, `QuoteRecord` 끝에 필드 둘을 더하며, `AuditRecorder`에 메서드 하나를 더한다. 기존 타입의 필드는 바꾸거나 빼지 않는다. 영향:

| 곳 | 바뀌는 것 |
| --- | --- |
| `core.event` (`AuditRecords.kt`) | `DetailSample`, `DetailSampleSupplier`, `ListedPrice` 선언. `QuoteRecord`에 `screenId`, `checkedAtMs`(둘 다 null 허용, 기본값 null) |
| `app.audit` | `AuditRecorder.detailSample`과 그 Kafka 구현. 가짜 구현이 있는 테스트는 메서드 하나를 더 구현한다 |
| `app.detail` | 상세 요청에서 `DetailSample`을 남긴다(작업 2-22) |
| `app.checkout` | `QuoteRecord`에 `screenId`, `checkedAtMs`를 채운다(작업 2-22) |
| `lab.audit` | `DETAIL_SAMPLE` 읽기와 새 필드 읽기. 1단계에 남긴 기록(새 필드 없음)도 읽혀야 한다 |
| 06 문서 | 상세(4절)와 결제 확인(2절)이 받는 실험 전용 헤더 둘(아래). 06 4절의 "대조용 기록은 남기지 않는다"는 이 절로 바뀐다. 06 문서의 수정은 오케스트레이터가 한다 |

```kotlin
interface AuditRecorder {
    fun listSample(record: ListSample)
    fun coverageSnapshot(record: CoverageSnapshot)
    fun quote(record: QuoteRecord)
    fun detailSample(record: DetailSample)          // 2단계
}

data class DetailSample(          // type = "DETAIL_SAMPLE"
    val requestId: String,
    val atMs: Long,               // 상세 요청을 받은 시각(앱 시계). 재조회 전
    val clientId: String,
    val screenId: String,         // X-Debug-Screen
    val regionId: String,         // 숙소의 지역(카탈로그)
    val propertyId: String, val stayKey: String,
    val listed: ListedPrice?,     // X-Debug-Listed가 있을 때만
    val suppliers: List<DetailSampleSupplier>,   // 응답의 suppliers와 같은 순서, 같은 수
)
data class ListedPrice(
    val supplierId: String, val totalMinor: Long, val confirmedAtMs: Long,
    val listedAtMs: Long,         // atMs − 헤더의 경과 밀리초. 리스트 응답을 받은 시각의 앱 시계 추정
)
data class DetailSampleSupplier(
    val supplierId: String,
    val available: Boolean,       // 응답의 available
    val refetch: String,          // 응답의 refetch (RefetchOutcome 이름)
    val cheapestOptionId: String?, val cheapestRateType: String?, val cheapestTotalMinor: Long?,   // 팔 수 있는 옵션 중 가장 싼 것. 없으면 null
    val confirmedAtMs: Long,      // 응답의 공급사 confirmedAtMs
)

data class QuoteRecord(           // 1단계 필드는 그대로
    ...,
    val screenId: String? = null,     // 2단계. X-Debug-Screen. 없으면 null
    val checkedAtMs: Long? = null,    // 2단계. 응답의 checkedAtMs(PriceCheck.requestedAt). UNVERIFIED면 null
)
```

**실험 전용 헤더 둘.** 06 문서의 `X-Debug-Option`처럼 실험에서만 붙는다. 없으면 1단계와 똑같이 동작하고 기록도 남기지 않는다.

| 헤더 | 붙는 곳 | 값 |
| --- | --- | --- |
| `X-Debug-Screen` | 상세, 결제 확인 | 부하 스크립트가 상세 화면 하나를 열 때마다 새로 만든 ID. 같은 화면의 주기 재호출과 그 화면에서 부른 결제 확인이 같은 값을 쓴다. 64자 이하 |
| `X-Debug-Listed` | 상세. 리스트에서 보고 들어온 첫 요청에만 | `<supplierId>\|<totalMinor>\|<confirmedAtMs>\|<경과 밀리초>`. 앞의 셋은 리스트 응답의 `price` 그대로. 경과 밀리초는 부하 스크립트가 리스트 응답을 받은 때부터 이 요청을 보낼 때까지 잰 시간 |

규칙:

- `DetailSample`은 `X-Debug-Screen`이 있는 상세 요청마다 남긴다. 표본 비율을 두지 않는다. 이상선(6절)이 결제 확인마다 그 화면의 첫 상세 시각을 찾아야 하기 때문이다. 헤더가 없는 상세(4절의 `detailOnly` 흐름, 실험 밖의 요청)는 남기지 않는다.
- 응답을 만든 뒤 기록한다. 응답을 늦추거나 실패시키지 않는다(1절의 규칙과 같다). `suppliers`는 응답에 실은 값이다. 결제 확인의 `refreshed`는 `DetailSample`을 남기지 않는다.
- `X-Debug-Listed`가 형식에 맞지 않으면 `listed`를 null로 둔다. 요청은 실패시키지 않는다.
- **"상세에 들어온 시각"은 앱의 시계로 잰다.** 부하 스크립트는 호스트에서 돌고(5절) 앱과 mock은 Docker 안에서 돌아 시계가 같다고 볼 수 없다. 정답(`at`)과 견주는 시각은 모두 앱이나 mock의 시계여야 한다. 그래서 화면의 첫 `DetailSample.atMs`를 들어온 시각으로 쓰고, 리스트를 본 시각은 부하 스크립트가 잰 **경과 시간**(같은 시계 안의 차이라 믿을 수 있다)을 앱 시계에서 빼서 얻는다. 앱과 mock은 같은 Docker 호스트의 컨테이너라 시계가 같다고 본다.

## 2. 지표

`app`의 지표다. mock 공급사의 지표는 03 문서에 있다.

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_gateway_calls_total` | counter | `sid`, `op`(`rates`, `price_check`), `class`, `outcome`(`ok`, `no_budget`, `throttled`, `failed`, 3단계에서 `rejected`) | 게이트웨이 호출. `rejected`는 공급사 격벽이 차서 거절한 것이고 돌려주는 결과는 `NoBudget`이다(04 문서 5.2절) |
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
| `metasearchlayer_store_memory_bytes` | gauge | - | Redis `used_memory`. `metasearchlayer.store.memory-poll-interval-ms`(기본 10000)마다 읽는다 |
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
| `metasearchlayer_detail_seconds` | histogram | `refetched`(`true`, `false`) | 상세 응답 시간. `refetched`는 그 요청이 재조회를 하나라도 시작하거나 합류했는지(09 문서 3절의 `refetch`가 모든 공급사에서 `NOT_NEEDED`이면 `false`). 라벨은 이 문서가 더한다(오케스트레이터 결정) | 06 문서 4절 |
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

### 2.2a 3단계에 더하는 지표

| 이름 | 종류 | 라벨 | 뜻 | 정한 곳 |
| --- | --- | --- | --- | --- |
| `metasearchlayer_gateway_call_seconds` | histogram(percentile histogram) | `sid`, `op`, `class` | 부른 스레드에서 잰 게이트웨이 호출 시간(격벽에 넣는 때부터 결과를 받을 때까지). `NoBudget`(거절 포함)은 넣지 않는다 | 04 문서 5.2절, 10 문서 3.5절 |
| `metasearchlayer_gateway_bulkhead_active` | gauge | `sid` | 그 공급사 실행기에서 일하는 스레드 수 | 04 문서 5.2절, 10 문서 3.5절 |
| `metasearchlayer_sync_scorer_held` | gauge | `sid` | 이 인스턴스가 그 공급사의 `scorer`를 지금 잡고 있으면 1, 아니면 0. `app.sync`가 올린다 | 07 문서 3절, 10 문서 3.3절 |

`metasearchlayer_sync_targets`, `metasearchlayer_sync_observation_rate`는 담당인 인스턴스에만 시리즈가 있다. 담당을 놓치면 그 인스턴스는 두 시리즈를 레지스트리에서 지운다(07 문서 3절).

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

### 3.1 2단계에서 더하는 것 (작업 2-23)

스크립트는 하나(`load/browse.js`)로 두고 k6 시나리오를 셋으로 나눈다. 새 변수가 모두 기본값이면 1단계와 똑같이 돈다.

| 변수 | 뜻 | 기본 |
| --- | --- | --- |
| `DETAIL_RATIO` | 리스트를 본 사용자 중 상세를 여는 비율 | 0 (1단계 흐름) |
| `DWELL_MEAN` | 상세에 머무는 시간의 평균. 지수 분포이고 평균의 10배와 남은 실행 시간 중 작은 값에서 자른다 | `2m` |
| `REPOLL` | 머무는 동안 상세를 다시 부르는 주기 (FR-9) | `30s` |
| `PARTNER_RATIO` | (리스트 요청 + 서버 간 조회) 중 서버 간 조회의 비율 | 0 |
| `FILTER_CHANGE_RATIO` | 다음 페이지로 넘어갈 때 필터를 바꿔 첫 페이지부터 다시 부를 확률 | 0 |
| `SCROLL_DIST` | `geometric`(1단계) \| `fixed`(모든 사용자가 `SCROLL_MEAN` 페이지) | `geometric` |
| `DETAIL_ONLY_RPS`, `DETAIL_ONLY_USERS` | 리스트 없이 상세만 여는 흐름의 초당 도착 수, 또는 동시 사용자 수. 둘 중 하나만 | 0 |
| `DETAIL_ONLY_SHAPE` | 그 흐름의 도착 모양. `SHAPE`와 같은 형식. `DETAIL_ONLY_RPS`일 때만 | `constant` |
| `SUB_REGION_MAX` | 필터의 `subRegion`을 `<지역>-s01` ~ `<지역>-s<SUB_REGION_MAX>`에서 고른다. 스크립트는 지역별 하위 지역 수를 모르므로, 모든 지역에 있는 `s01`만 쓰는 1이 기본이다. 없는 하위 지역을 보내면 400이다(06 문서 1.1) | 1 |
| `DETAIL_ONLY_TARGET` | `spread`(숙소와 조합을 편중에 따라) \| `hot`(숙소 `p000000`과 조합 후보의 첫째 하나) | `spread` |

**k6 시나리오 셋.**

| 시나리오 | 실행기 | 함수 |
| --- | --- | --- |
| `browse` | 1단계와 같음(`LIST_RPS`, `SHAPE`) | 리스트, 상세, 결제 확인 |
| `partner` | `PARTNER_RATIO > 0`일 때. 도착 수 `LIST_RPS × SCROLL_MEAN × PARTNER_RATIO ÷ (1 − PARTNER_RATIO)`, 모양은 `SHAPE` | 서버 간 조회 하나 |
| `detailOnly` | `DETAIL_ONLY_RPS > 0`이면 도착 수 실행기(`DETAIL_ONLY_SHAPE`), `DETAIL_ONLY_USERS > 0`이면 그 수의 고정 사용자(`constant-vus`)가 끝날 때까지 되풀이 | 상세 하나에 머물기 |

`maxVUs`는 동시에 머무는 사용자 수의 어림(도착 수 × 한 사용자의 평균 시간)의 2배 이상으로 잡는다. 상세에 머무는 사용자가 수 분씩 VU를 잡기 때문이다.

**`browse` 사용자 한 명의 흐름 (2단계).** 1단계의 1, 2, 4는 그대로이고 아래가 더해진다.

1. 지역과 조합을 고른다(1단계).
2. 리스트를 넘긴다(1단계). 페이지 수는 `SCROLL_DIST`대로 뽑는다. 둘째 페이지부터 넘어가기 전마다 `FILTER_CHANGE_RATIO`의 확률로 필터를 새로 뽑고 커서를 버려 첫 페이지부터 다시 부른다. 필터는 `stars`(1 ~ 5 중 하나 이상을 고른 부분집합)와 `minReview`(3.0, 3.5, 4.0, 4.5 중 하나), `subRegion`(`SUB_REGION_MAX` 안에서 하나) 중 비지 않은 부분집합을 고르게 뽑는다. 다시 부른 첫 페이지도 뽑은 페이지 수에 든다. 받은 항목마다 받은 때(k6 시계)를 같이 적어 둔다.
3. `DETAIL_RATIO`가 0이면 1단계의 결제 확인 흐름(3)을 그대로 한다. 끝.
4. `DETAIL_RATIO`의 확률로 본 항목 중 하나를 고르게 골라 1 ~ 5초 쉰 뒤 상세를 부른다. 화면 ID(16자 무작위)를 새로 만들어 `X-Debug-Screen`에, 그 항목의 `price`와 경과 밀리초를 `X-Debug-Listed`에 붙인다(1.1).
5. 머무는 시간 `D`를 뽑는다. `REPOLL`마다(남은 시간이 그보다 짧으면 남은 시간만큼 쉬고 끝) 같은 화면 ID로 상세를 다시 부른다. `X-Debug-Listed`는 붙이지 않는다. 마지막 응답을 화면 값으로 둔다.
6. 머무름이 남은 실행 시간 때문에 잘렸으면(뽑은 `D`가 남은 시간보다 길었으면) 여기서 끝낸다. 잘린 머무름은 측정 경계일 뿐 사용자 행동이 아니고, 그대로 두면 부하가 끝나는 순간 상세에 머물던 사용자들이 한꺼번에 결제 확인을 보내 실제에 없는 몰림을 만든다(2단계 바탕 실험의 Q2: 같은 밀리초에 결제 확인 10건, 그중 5건 `NO_BUDGET`). 잘리지 않았으면 `CHECKOUT_RATIO ÷ DETAIL_RATIO`의 확률로 객실을 고른다: 화면 값에서 팔 수 있는 옵션 중 가장 싼 것(같으면 `supplierId`, `optionId` 순). 그 금액을 `displayedTotalMinor`로 결제 확인을 부르고 `X-Debug-Screen`을 붙인다. 고를 옵션이 없으면 끝.
7. 결과가 `CHANGED`나 `SOLD_OUT`이고 `refreshed`에 팔 수 있는 옵션이 있으면 2 ~ 10초 쉰 뒤 다시 고른다: `refreshed`에서 같은 `roomTypeId`의 가장 싼 옵션, 없으면 전체에서 가장 싼 옵션. 같은 화면 ID로 결제 확인을 한 번 더 부른다. 세 번째는 없다(U2는 두 번째 실패만 본다).

`CHECKOUT_RATIO`의 뜻은 1단계와 같다(리스트를 본 사용자 중 결제 확인으로 가는 비율). 그래서 4절의 계산선 식이 바뀌지 않는다. 7의 다시 고르기는 이 비율 밖이다.

**`partner` 한 번.** 숙소 ID 20개를 `[0, PROPERTIES)`에서 중복 없이 고르게 뽑아(`p` + 6자리) 조합 하나로 `POST /api/partner/availability`를 부른다. 조합은 "임의 조합"(설계 T3)이다: 체크인 내일 ~ 180일 뒤, 박수 1 ~ 7, 인원 `2-0`·`1-0`·`2-1`·`3-0`에서 고르게. 조합 후보(`STAY_UNIVERSE`)와 편중을 쓰지 않는다. `X-Client-Id`는 가상 파트너 10개(`partner-0` ~ `partner-9`)를 요청마다 돌려 쓴다. 클라이언트 하나로 보내면 수요 신호의 클라이언트별 상한(분당 60, 07 문서 7절)에 걸려 서버 간 조회의 수요가 거의 버려진다. 파트너 하나가 분당 60을 넘으면(T3의 비율 0.8에서는 넘는다) 넘는 몫은 그대로 버려지고 `metasearchlayer_demand_signals_dropped_total{channel="PARTNER"}`로 보인다.

**`detailOnly` 한 번.** `spread`면 숙소를 `[0, PROPERTIES)`에서 고르게, 조합을 `COMBO_ZIPF`로 고른다. `hot`이면 늘 같은 숙소와 조합이다. 상세를 부르고 `DWELL_MEAN`, `REPOLL`대로 머문다. `X-Debug-Screen`과 `X-Debug-Listed`를 붙이지 않는다(대조용 기록을 남기지 않는다). 결제 확인을 부르지 않는다. `X-Client-Id`는 사용자마다 다르다(`d<VU>-<반복>`).

**k6 쪽에서 세는 것** (`--summary-export`에 나오게 한다):

| 이름 | 종류 | 뜻 |
| --- | --- | --- |
| `browse_quote_results` | counter, 태그 `result` | 1단계와 같음. 태그 `attempt`(`1`, `2`)를 더한다 |
| `list_short_pages` | counter | `nextCursor`가 null이 아닌데 `items`가 20개 미만인 응답 (T6의 "페이지 크기 미달 0") |
| `list_duplicates` | counter | 한 사용자의 같은 필터 스크롤 안에서 이미 받은 숙소가 다시 실린 수 (T6의 "중복 0") |
| `http_req_duration{name:list, page:<구간>}` | 1단계 지표에 태그 | 리스트 요청에 `page` 태그(`1`, `2-10`, `11+`)를 단다. 태그별 p95가 요약에 나오도록 그 태그의 임계값(늘 통과하는 값)을 둔다 (T6의 "페이지별 p95 일정") |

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

### 4.1 2단계에서 더하는 필드

모두 선택이고, 없으면 1단계와 같게 돈다. 그래서 1단계의 설정 파일(`scenarios/*.yaml`)은 그대로 읽힌다. 모르는 필드는 여전히 오류다.

```yaml
suppliers: [S1, S2]
traffic:
  detailRatio: 0.1          # 리스트를 본 사용자 중 상세를 여는 비율. 0이면 1단계 흐름
  dwellMean: 2m             # 상세에 머무는 시간 평균 (지수 분포)
  repoll: 30s               # 머무는 동안 상세를 다시 부르는 주기
  partnerRatio: 0.1         # (리스트 요청 + 서버 간 조회) 중 서버 간 조회의 비율
  filterChangeRatio: 0.0    # 페이지를 넘길 때 필터를 바꿀 확률
  subRegionMax: 1           # 필터의 subRegion을 고르는 범위(부하 스크립트의 SUB_REGION_MAX). 없으면 넘기지 않아 스크립트 기본값 1
  scrollDist: geometric     # geometric | fixed
  detailOnly:               # 선택. 리스트 없이 상세만 여는 흐름 (D2, D3)
    rps: 1                  # rps와 users 중 하나만
    shape: constant         # rps일 때만. traffic.shape와 같은 형식
    target: spread          # spread | hot
legacyModel: { callsPerListPage: 2, callsPerDetail: auto, callsPerPartnerRequest: 1, cacheHit: 0.7 }
prices: { skew: 1.0 }       # mock의 변경 빈도 편중
sync: { policy: harmonic-optimal, packing: true }
detail: { recheckThreshold: 0.1, waitCap: 1s }      # 선택. 앱 기본값을 덮어쓴다
budget: { detailShare: 0.1, listWaitShare: 0.15 }   # 선택. 앱 기본값을 덮어쓴다
audit: { listSampleRate: 0.06, coverageSampleRate: 0.03 }   # 선택. 앱의 대조용 기록 표본 비율을 덮어쓴다(4.3)
assert: [I1, I2, I4, Q1, Q2, Q3, U1, U2, U4]
```

| 필드 | 기본 | 넘기는 곳 | 검증 (어기면 종료 코드 2) |
| --- | --- | --- | --- |
| `audit.listSampleRate`, `audit.coverageSampleRate` | 앱 기본(0.02, 0.01) | 앱 `metasearchlayer.audit.list-sample-rate`, `coverage-sample-rate` | 0보다 크고 1 이하 |
| `suppliers` | - | 1단계와 같음 | 1단계와 같음 |
| `traffic.detailRatio` | 0 | k6 `DETAIL_RATIO` | 0 ~ 1. 0보다 크면 `checkoutRatio ≤ detailRatio` |
| `traffic.dwellMean` | `2m` | k6 `DWELL_MEAN` | 1초 이상 |
| `traffic.repoll` | `30s` | k6 `REPOLL` | 1초 이상 |
| `traffic.partnerRatio` | 0 | k6 `PARTNER_RATIO` | 0 이상 0.95 이하 |
| `traffic.filterChangeRatio` | 0 | k6 `FILTER_CHANGE_RATIO` | 0 ~ 1 |
| `traffic.scrollDist` | `geometric` | k6 `SCROLL_DIST` | 두 값 중 하나 |
| `traffic.detailOnly` | 없음 | k6 `DETAIL_ONLY_*` | `rps`와 `users` 중 정확히 하나가 0보다 큼. `users`면 `shape`를 주지 않음. `target`은 두 값 중 하나. `traffic.shape`와 `detailOnly.shape`가 둘 다 burst면 오류(6.5의 구간이 하나여야 한다) |
| `legacyModel.callsPerDetail` | `auto` | `lab`의 계산선 | `auto`이거나 0 이상의 수. `auto`는 `Σ 공급사의 share`(숙소 하나를 파는 공급사 수의 평균. AS-14의 "상세 한 번에 공급사 수만큼") |
| `legacyModel.callsPerPartnerRequest` | 1 | `lab`의 계산선 | 0 이상 (AS-14) |
| `prices.skew` | 1.0 | mock의 `changeSkew` 설정 | 0 이상 |
| `sync.policy` | `uniform` | 앱 `metasearchlayer.sync.policy` | 07 문서 9절의 다섯 이름 중 하나. **2단계에서 바뀜**: 1단계는 `uniform`만 받았다 |
| `detail.recheckThreshold` | 앱 기본 | 앱 `metasearchlayer.detail.recheck-threshold` | 0 초과 1 미만 |
| `detail.waitCap` | 앱 기본 | 앱 `metasearchlayer.detail.wait-cap-ms` | 100ms 이상. 2.2의 버킷 경계와 6.4의 I1, N1도 이 값을 쓴다 |
| `budget.detailShare`, `budget.listWaitShare` | 앱 기본 | 앱 `metasearchlayer.budget.share.detail`, `.list-wait` | 04 문서 1절의 규칙(0 이상, 합 1 미만) |
| `assert` | - | - | U1, U2, U4, N1을 더 받는다. U1, U2, U4가 있는데 `traffic.detailRatio`가 0이면 오류(판정할 화면이 생기지 않는다) |

- `faults`는 바뀌지 않는다. 한도 하락은 1단계의 `set: { limitPermits: <값> }`으로 건다. 6.4의 I2는 `limitPermits`가 직전 값보다 낮아지는 항목의 수를 센다.
- `detailOnly`의 요청은 `demandToBudget`에서 `listRps`를 구하는 식에 들어가지 않는다. 따로 주는 양이다. 실제로 들어온 상세 요청은 계산선(`legacyCallsPerSec`)에 모두 들어간다.

`assert`에는 I1, I2, I4, Q1, Q2, Q3, G1, U1, U2, U4, N1을 쓸 수 있다(2단계). I3은 4.4에서 더한다.

**`demandToBudget`의 식 (2단계에서 바뀜).** 상세와 서버 간 조회를 계산선에 넣는다(설계 3.12). 1단계 설정(상세와 서버 간 조회가 0)에서는 1단계 식과 같다.

```
한 사용자의 리스트 요청   = scrollMean
한 사용자의 상세 요청     = detailRatio × (1 + dwellMean ÷ repoll)         # 주기 재호출을 포함한 어림
한 사용자의 서버 간 조회  = scrollMean × partnerRatio ÷ (1 − partnerRatio)
한 사용자의 계산선 호출   = (scrollMean × callsPerListPage
                            + 상세 요청 × callsPerDetail
                            + 서버 간 조회 × callsPerPartnerRequest) × (1 − cacheHit)
                          + checkoutRatio
demandToBudget = listRps × 한 사용자의 계산선 호출 ÷ Σ 공급사의 (permits ÷ per초)
```

6절의 `legacyCallsPerSec`은 같은 식에 실제 요청 수를 넣는다: 리스트(`metasearchlayer_list_seconds`의 수), 상세(`metasearchlayer_detail_requests_total`, 주기 재호출과 `detailOnly` 포함), 서버 간 조회(`metasearchlayer_partner_seconds`의 수), 결제 확인(`metasearchlayer_quote_total`).

**규모.** 로컬 Docker 메모리는 8GB다. 1단계에서 숙소 2만(지역 40, 조합 후보 200)으로 수요 대 예산 비율 0.31일 때 Redis 485MB, mock 3.26GiB였고(`docs/results/stage-1-runlog.md` 1-42 실행 4), 숙소 5천(지역 10, 조합 후보 50)으로 비율 13.4일 때 Redis 279MB였다(1-45). 저장소 크기는 수집 대상인 (지역, 조합) 수 × 지역의 숙소 수에 비례하고, 비율이 높을수록 조회되는 조합이 늘어난다. 그래서 2단계 실험은 1-45의 규모를 기본으로 한다: 숙소 5천, 지역 10(지역당 500. S1의 묶음 250으로 나누어떨어진다, 07 문서 13절), 조합 후보 50, `storeMemoryCapMb` 512. 2-25의 스윕은 비율 10(X3의 최소선)까지만 돈다. 설계 B1의 "0.5 ~ 100"은 로컬에서 재지 않고, 결과 문서에 적는다. 규모를 줄인 결과는 추세만 유효하다(AS-15).

### 4.2 2단계 실험의 설정 예

공통 바탕(`scenarios/stage2-base.yaml`). 아래 실험은 이 파일에서 바뀌는 것만 적는다.

```yaml
name: stage2-base
seed: 20261129
data: { properties: 5000, regions: 10, days: 180, losRuleRatio: 0.2 }
suppliers: [S1, S2]
traffic:
  demandToBudget: 1
  shape: constant
  regionZipf: 1.0
  comboZipf: 1.2
  stayUniverse: 50
  scrollMean: 3
  checkoutRatio: 0.01
  detailRatio: 0.1
  dwellMean: 2m
  repoll: 30s
  partnerRatio: 0.1
legacyModel: { callsPerListPage: 2, callsPerDetail: auto, callsPerPartnerRequest: 1, cacheHit: 0.7 }
prices: { skew: 1.0 }
sync: { policy: harmonic-optimal, packing: true }
warmStays: 20
warmup: 2m
duration: 15m
storeMemoryCapMb: 512
assert: [I1, I2, I4, Q1, Q2, Q3, U1, U2, U4]
```

### 4.3 실험 크기 (2026-11-29, 위 설정보다 앞선다)

**작게 자주, 크게 드물게.** 위 표의 길이(준비 2분, 부하 15분, 스윕 5지점)대로면 실행 한 번이 약 20분이고 2단계만 38회(약 12시간), 3 ~ 4단계까지 30 ~ 35시간이다. 부하 15분은 1단계 규모(숙소 2만, 수집 한 바퀴 270 ~ 400초)에서 옮겨 온 값이고, 2단계의 숙소 5천 규모에서는 한 바퀴가 훨씬 짧아 근거가 없다. 그래서 아래를 기본으로 한다(저장소 오너 결정).

| 구분 | 설정 | 쓰는 때 |
| --- | --- | --- |
| 작은 실험 (기본) | `warmup: 1m`, `duration: 5m`, 스윕 3지점(B1은 `0.5,2,10`, 다른 축은 양 끝과 가운데) | 모든 실험의 첫 측정, 고친 것의 확인 |
| 큰 실험 (드물게) | `warmup: 2m`, `duration: 15m`, 스윕 5지점 | 단계 결과 문서의 판정이 기준에 가깝거나(±2%p 안) 작은 실험끼리 엇갈릴 때만. 무엇 때문에 키웠는지 실행 기록에 적는다 |
| 긴 현상 | 그 현상이 두 번 이상 들어가는 길이 | D1(머무름 5분): `duration: 15m`. 장애 구간이 있는 실험: 장애 전후 각 2분 이상 |

- 표본 수는 시간을 늘리지 않고 비율로 맞춘다: 작은 실험은 `audit: { listSampleRate: 0.06, coverageSampleRate: 0.03 }`(앱 기본의 3배), `traffic.checkoutRatio`는 U1의 최소 30건이 5분 안에 나오게 0.03(비율 0.5에서도 30건 안팎). `detailRatio`는 그 이상으로 둔다.
- 표본 비율은 앱 동작을 바꾸지 않는다(기록만 더 남긴다). 다만 `CoverageSnapshot`은 지역의 숙소를 모두 읽으므로 Redis 부하가 늘어난다. 리스트 p95가 1단계보다 눈에 띄게 오르면 실행 기록에 적는다.

어림: 한도 합은 초당 20(S1 10, S2 10)이고, 한 사용자의 계산선 호출은 `(3 × 2 + 0.1 × 5 × 1.35 + 0.333 × 1) × 0.3 + 0.01 ≈ 2.11`이라 비율 1에서 `listRps` ≈ 9.5다. 15분이면 결제 확인이 85건 안팎이라 U1의 최소 30건을 넘는다. 비율 0.5에서는 40건 안팎이다. 이보다 낮은 비율에서 U1이 판정 불가로 나오면 `duration`을 늘린다.

| 작업 | 실험 | 바꾸는 것 | 판정과 보는 것 |
| --- | --- | --- | --- |
| 2-25 | B1(전체) | `name: b1-full`. `lab sweep scenarios/b1-full.yaml --param traffic.demandToBudget --values 0.5,1,2,5,10` | 각 실행의 판정. 그래프는 8절(포함률, 실시간 일치율, 선택 실패율에 계산선과 이상선). X3: 비율 10까지 Q1 ~ Q3, U1, U2, U4가 통과하는지 |
| 2-26 | A1 | `name: a1-policies`, `demandToBudget: 2`, `supplierOverrides: { S1: { changeRateMultiplier: 5 }, S2: { changeRateMultiplier: 5 } }`. `--param sync.policy --values uniform,change-proportional,demand-only,binary-optimal,harmonic-optimal` | 정책별 `realtimeMatchRate`, `listInclusionRate`, `firstSelectionFailureRate`와 `theoreticalLimit`. 변경률을 올리는 이유: 기본 변경률(시간당 0.05)에서는 `ΔT`가 작아 정책끼리 차이가 나지 않는다(6.1). X4, G5는 결과 문서에서 |
| 2-27 | A3 | 파일 둘: `a3-combo-zipf-uniform.yaml`(`sync.policy: uniform`), `a3-combo-zipf-harmonic.yaml`(`harmonic-optimal`). `name`은 파일 이름과 같게 해 결과 디렉터리가 섞이지 않게 한다. 부하와 변경 빈도는 A1과 같다(`demandToBudget: 2`, 두 공급사 `changeRateMultiplier: 5`. 기본값이면 정책 차이가 드러나지 않을 수 있다, 6.1). 각각 `--param traffic.comboZipf --values 0.5,0.8,1.0,1.2,1.5` | 두 스윕의 차이가 사라지는 편중 |
| 2-27 | A4 | A3처럼 파일 둘(`a4-skew-uniform.yaml`, `a4-skew-harmonic.yaml`), 같은 부하와 변경 빈도. 각각 `--param prices.skew --values 0,0.5,1,1.5,2` | 최적 배분의 이득이 사라지는 `skew`. 포아송 가정을 어기는 변경은 2단계에서 다루지 않는다(11절) |
| 2-28 | T3 | `name: t3-partner`. `demandToBudget` 대신 `listRps`를 B1의 비율 1에서 구한 값으로 고정하고 `partnerRatio: 0.8`. 견줄 실행은 같은 `listRps`에 `partnerRatio: 0.1`인 바탕 | I1(서버 간 조회 처리 중 게이트웨이 호출 0, `endpoint="partner"` 포함). 사람 트래픽의 `listInclusionRate`, `firstSelectionFailureRate` 변화 10% 이내는 두 실행의 `summary.json`을 결과 문서에서 견준다 |
| 2-29 | T4 | `name: t4-cold-peak`. `warmStays: 0`, `warmup: 0s`, `demandToBudget: 3`(적정 등급의 피크. 설계 3.14), `shape: constant`. 부하가 처음부터 피크로 들어온다 | Q1(빈 첫 페이지 0)과 `listWaitOutcomes`. NFR-6의 채움 시간은 보고만 한다(11절) |
| 2-30 | T6 | `name: t6-deep-scroll`. `scrollDist: fixed`, `scrollMean: 50`, `filterChangeRatio: 0.2`, `detailRatio: 0.05`, `checkoutRatio: 0.005`, `assert: [I1, I2, I4, Q1, Q2, Q3]` | I1(페이지 깊이와 무관하게 게이트웨이 호출 0). k6의 `list_short_pages` 0, `list_duplicates` 0, `page` 태그별 p95 |
| 2-31 | D1 | `name: d1-long-dwell`. `dwellMean: 5m`, `detailRatio: 0.2`, `checkoutRatio: 0.02`, `supplierOverrides: { S1: { changeRateMultiplier: 10 }, S2: { changeRateMultiplier: 10 } }`, `duration: 25m` | U1(이상선 + 2%p), U2(연속 실패 0) |
| 2-32 | D2 | `name: d2-detail-burst`. `detailOnly: { rps: 1, shape: burst:100:10:300, target: spread }`, `duration: 10m`, `assert: [I1, I2, I4, Q2]` | I2(한도 초과 0). `windows`의 `detailRefetchNoBudget`(상세 몫 소진), `detailP95Ms`, `quoteP95Ms`(결제 확인 지연 변화 10% 이내), `grantedPerSec`. G2는 결과 문서에서 |
| 2-32 | D3 | `name: d3-hot-detail`. `detailRatio: 0`, `checkoutRatio: 0`, `partnerRatio: 0`, `detailOnly: { users: 1000, target: hot }`, `assert: [I1, I2]` | `budgetGranted`의 `DETAIL`(재조회 주기당 공급사 × 요금 유형마다 1회 이하인지: `DETAIL 호출 ÷ 요금 유형 수 ÷ (부하 초 ÷ repoll 초)`), `detailRefetchOutcomes`의 `joined` |
| 2-33 | L5 | `name: l5-block-storm`. `detailRatio: 0.3`, `checkoutRatio: 0.03`, `faults: [{ at: 4m, supplier: S2, set: { limitPermits: 5 } }, { at: 9m, supplier: S2, set: { limitPermits: 10 } }]`, `assert: [I1, I2, I4]` | I2(차단 중 호출 0, 하락 1회당 차단 1회 이하). `limitSignals`, 지표 원본의 `metasearchlayer_budget_effective_permits{sid="S2"}`로 해제 뒤 점진 재개 |

- L5에서 S2의 `limitPermits`를 5로 낮추면, 앱은 실효 한도 10의 `ratePerSec` 7(04 문서 1절)로 보내므로 mock이 차단한다. 차단을 받은 앱이 실효 한도를 반으로 낮추고 회복하는 동안 다시 차단되지 않는지가 NFR-4의 "하락 1회당 최대 1회"다.
- D3의 1,000명은 각자 `X-Client-Id`가 달라 클라이언트별 재조회 상한(09 문서 5절)에 걸리지 않는다. 재조회를 1회로 묶는 것은 합치기(09 문서 4절)와 재조회 기준(바뀌었을 확률)이다.

### 4.4 3단계에서 더하는 필드 (작업 3-1, 3-11)

| 필드 | 기본 | 넘기는 곳 | 검증 (어기면 종료 코드 2) |
| --- | --- | --- | --- |
| `replicas` | 1 | `docker compose up --scale app=<값>` (5절) | 1 이상의 정수. 0, 음수, 소수(1.5)는 오류 |
| `assert`의 `I3` | - | - | `faults`에 장애 공급사가 없거나(6.6) 다른 공급사가 하나도 없으면 오류 |

- `replicas`가 없으면 1이라 1단계와 2단계의 설정 파일은 그대로 읽힌다. 레플리카가 1이어도 부하는 `app-lb`를 거친다(1대와 3대의 경로를 같게).
- `lab sweep … --param replicas --values 1,3`이 돈다(8절은 최상위 키도 바꾼다).
- 실험 설정은 `scenarios/l1-replicas.yaml`(L1), `scenarios/f1-largest-outage.yaml`, `scenarios/f2-slow-death.yaml`(F1, F2)다. 값은 10 문서 5절의 표와 같다.

## 5. `lab run <설정 파일>`

1. 설정을 읽고 검증한다.
2. `deploy/compose.yaml`로 Redis, Kafka, Prometheus, `mock-supplier`, `app`(`replicas`대), `app-lb`를 띄운다. 시드와 데이터 규모, 수집 설정은 환경 변수로 넘긴다.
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

**2단계에서 바뀜.**

| 단계 | 바뀌는 것 |
| --- | --- |
| 2 | 4.1의 "넘기는 곳"대로 넘긴다. 앱 설정(`sync.policy`, `detail.*`, `budget.*`)은 Spring 설정 이름의 환경 변수로, `prices.skew`는 mock의 `changeSkew` 설정으로 |
| 6 | k6에 3.1의 변수를 더해 넘긴다 |
| 7 | k6가 끝나자마자(30초를 기다리기 전) Redis의 `seen:stays`와 `demand:` 키를 `docker compose exec redis redis-cli`로 읽어 `redis-snapshot.json`에 쓴다(6.1). 그 뒤 30초 기다리고 1단계처럼 수집한다. 지표는 2.2와 2.3을 더한다 |
| 8 | 6.1 ~ 6.5를 더한다 |

**3단계에서 바뀜.**

| 단계 | 바뀌는 것 |
| --- | --- |
| 2 | `docker compose up -d --build --scale app=<replicas> redis kafka prometheus mock-supplier app app-lb`. `replicas`가 2 이상이면 환경 변수 `APP_JAVA_OPTS=-Xmx1g`를 넘긴다(앱 셋, mock 3GB, Kafka, Redis가 로컬 Docker 8GB에 들어가야 한다). 1이면 넘기지 않아 2단계와 같다(비면 compose가 `app.Dockerfile`의 기본값 `-Xms256m -Xmx768m`을 쓴다) |
| 3 | `replicas`가 2 이상이면 건강 확인에 하나를 더한다: Prometheus의 `count(up{job="app"} == 1)`이 `replicas`와 같다. 최대 2분은 그대로. 1이면 앱 주소가 건강한 것으로 충분하다(2단계와 같다) |
| 7 | 지표에 6.6의 값을 더한다(`replicasObserved`, `grantedByInstance`, `scorerHolders`, I3의 구간 값) |
| 8 | 6.6의 판정과 `summary.json`의 새 값(7절) |
| 결과 디렉터리 | `environment.json`에 `replicas`와 `APP_JAVA_OPTS` 값(넘기지 않았으면 null)을 적는다 |

앱 지표는 인스턴스별로 긁히므로(`prometheus.yml`의 `dns_sd_configs`) `lab`은 앱 지표를 늘 집계해서 읽는다: 카운터와 히스토그램은 `sum`, `metasearchlayer_store_memory_bytes`는 `max(max_over_time(…))`, 일정 게이지는 `max by (sid)`와 `avg by (sid)`. 집계 없이 읽는 조회를 두지 않는다.

결과 디렉터리에 `redis-snapshot.json`(읽은 `seen:stays`와 `demand:` 키 원본)이 더해진다. 크기는 조합 수 × 숙소 수에 비례한다(비율 10에서 수십 MB 안팎으로 어림).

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

주기적으로 갱신할 때 임의 시점에 값이 맞을 확률이다(1.7절의 선행 연구). `realtimeMatchRate`와 나란히 보고한다. 발표된 최적 배분에 대한 이론 한계는 2단계에서 더한다(6.1). **2단계에서 바뀜**: `N`, `R`, `Δ`를 구하는 방법이 6.1로 바뀐다. 식은 그대로다.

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

I4를 정답 가격과 직접 비교하지 않는 이유: 공급사는 가격 확인 응답을 유효 시간 동안 고정해 준다(03 문서). 그 값으로 진행한 결제는 그사이 가격이 변했어도 옳다. 확인할 것은 "응답한 금액이 공급사가 실제로 내준 금액인가"다. 이 이유는 가격 확인 결과를 고정하는 공급사에만 맞다. 고정하지 않는 공급사(방언 B)는 6.4의 방식으로 대조한다.

### 6.1 이론 한계 (2단계에서 바뀜)

**1단계 값이 왜 틀렸나.** 1-42 실행 4의 `theoreticalFreshness`는 0.99999였다(`docs/results/stage-1-runlog.md`). 1단계 구현(`Judge.theoreticalFreshness`)은 스펙이 정하지 않은 입력을 이렇게 잡았다: `N` = 표본(`ListSample`, `CoverageSnapshot`)에 나온 (지역, 조합) 수 × 지역당 숙소 수 × `share` 합, `Δ` = `/admin/truth/changes`의 변경 수 ÷ 단위 수 ÷ 구간 초 × 평균 박수. 표본은 리스트 요청의 2%라 수집 대상인 조합의 일부만 나와 `N`이 작았고, 대상 하나가 걸치는 단위를 박수만큼만 곱해(옵션과 객실 수를 빠뜨림) `Δ`도 작았다. `ΔT`가 0에 가까워 값이 1에 붙었다.

**2단계의 정의.** 대상과 `Δ`는 07 문서 8절과 같게 둔다: 대상은 (공급사, 숙소, 조합)이고, `Δ`는 그 대상의 옵션과 날짜 전체(요금 유형을 합친 것)의 변경 빈도다.

| 입력 | 구하는 방법 |
| --- | --- |
| 대상 | 부하가 끝난 직후 Redis의 `seen:stays` 전부(07 문서 1절). (지역, 조합)마다 그 지역에서 공급사 `s`가 파는 숙소. 카탈로그는 `core.seed`의 `SeedCatalog`를 실험 설정의 `seed`, `data`, 공급사 `share`로 만들어 쓴다 |
| `N_s` | 위 대상 수. 지표 `metasearchlayer_sync_targets{sid}`의 마지막 값과 함께 보고한다(둘이 크게 다르면 `seen:stays`를 읽은 시각과 마지막 일정 계산의 차이다) |
| `R_s` | 지표 `metasearchlayer_sync_observation_rate{sid}`의 부하 구간 시간 평균(Prometheus `avg_over_time`). 07 문서의 2단계 식(BACKGROUND 몫 × 실효 묶음 크기 ÷ 요금 유형 수)이라 묶음이 늘 가득 찬다고 본 값이고, 한도 하락(실효 한도)도 들어 있다 |
| `μ_i` | 부하가 끝난 직후 Redis의 `demand:{<stayKey>}`(07 문서 7절)를 읽어 07 문서의 식 `μ = d(p:) + d(r:) ÷ n`으로. 감쇠는 07 문서의 반감기(앱 설정 `metasearchlayer.sync.demand.half-life-ms`, 기본 30분)로 모두 같은 시각까지 맞춘다. 정책은 μ의 상수배에 무관하므로(07 문서 7절) 기준 시각은 결과를 바꾸지 않는다 |
| `Δ_i` | 정답 쪽의 실제 빈도를 `core.seed`의 변경 모델로 계산한다. `Δ_i = 단위당 빈도(s, 숙소 순위) × (그 조합에서 팔 수 있는 옵션 수 + 그 옵션들의 객실 수) × 박수 ÷ 3600`. 단위당 빈도는 `SeedPricing.changeRatePerHour(프로필의 changeRatePerHour × changeRateMultiplier, 순위, skew)`(03 문서 2절). 팔 수 있는 옵션은 정원과 박수 규칙으로 거른다. `changeRateMultiplier`를 실행 중에 `faults`로 바꾸면 부하 구간의 시간 가중 평균을 쓴다. 맞는 옵션이 하나도 없으면 `Δ_i = 0`이다(아래 "바뀌지 않는 대상") |
| `maxRate` | `1000 ÷ min-period-ms`(07 문서 9절). 앱 기본값 10000을 쓴다 |

- `seen:stays`와 `demand:` 키는 `docker compose exec`로 `redis-cli`를 불러 읽는다(00 문서: `lab`은 명령 실행으로 다룬다). 5절 7단계에서 k6가 끝나자마자, 30초를 기다리기 전에 읽는다. 읽지 못하면 이론 한계 값들은 null이고 `summary.json`의 `theoreticalLimit.note`에 이유를 적는다.
- `Δ_i`를 앱의 추정(07 문서 8절의 `ChangeRates`)이 아니라 정답 쪽 모델로 두는 이유: 이론 한계는 "예산이 고정일 때 가능한 최선"이라 변경 빈도를 정확히 안다고 본 값이어야 한다. 추정이 틀린 손해는 측정값과 한계의 차이로 드러나야 한다. 1단계처럼 `/admin/truth/changes`를 쓰지 않는 이유: 그 응답은 실행 중 계산된 단위만 세서(03 문서 2절의 "조회되거나 정답을 물을 때 이어 붙인다") 인기 있는 단위로 치우친다.
- 요금 유형 B는 A에서 옵션별 상수를 곱해 만들어지므로(03 문서 2절) 단위 하나의 변경이 두 요금 유형을 함께 바꾼다. 그래서 정답 쪽 `Δ_i`에는 요금 유형 수를 곱하지 않는다. 07 문서 8절의 추정 식은 요금 유형 수를 곱한다(요금 유형끼리 독립이라고 본다). S1에서 추정이 정답의 최대 2배로 나올 수 있다. **알려진 편향**으로 두고 2단계에서 고치지 않는다. 실행 중 정책과 상세 재조회 판단이 변경을 크게 잡는 쪽(더 자주 묻는 쪽)으로 치우치고, 결과 문서에 적는다.

**바뀌지 않는 대상.** 인원이 모든 옵션의 정원을 넘거나 박수 규칙에 걸려 그 조합에 팔 수 있는 옵션이 없는 대상은 `Δ_i = 0`이다(예: 시드에서 정원이 모두 2명인 숙소에 성인 3명). 그 대상의 응답은 늘 판매 불가로 같으므로 한 번 관측하면 영원히 맞다. 이론 한계 계산은 이런 대상을 정책 입력에서 빼고, 신선도 1로 따로 더한다. 그래야 `ρ ÷ (ρ + Δ)`와 주기 갱신 식에서 `0 ÷ 0`이 나오지 않는다. `μ_i`와 대상 수에는 그대로 넣는다.

- 실행 중의 정책은 07 문서 8절의 `ChangeRates`가 돌려주는 추정값을 쓰고, 그 값은 늘 0보다 크다(공급사 평균에서 출발하므로). 그래서 앱 쪽에는 `Δ = 0`인 대상이 없고 이 처리도 필요 없다. 참값 `Δ = 0`을 다루는 것은 이론 한계 계산뿐이다. 앱은 이런 대상에도 예산을 조금 쓰고, 그 손해는 `running`과 측정값의 차이에 들어간다.
- `R_s`는 빼지 않는다. 남은 대상이 같은 예산을 나눠 쓴다(가능한 최선은 바뀌지 않는 대상에 예산을 쓰지 않는 것이다).

**계산.** 공급사마다 따로 푼다. 정책의 식은 07 문서 9절이 `core.policy`에 두는 `SyncPolicy` 구현을 **그대로** 쓴다. `lab`이 식을 다시 짜지 않는다.

```
ρ^P_s        = SyncPolicy(P).rates(공급사 s의 대상들의 PolicyTarget(μ_i, Δ_i), R_s, maxRate)
F(P)         = (Σ_s Σ_{i: Δ_i > 0} μ_i × ρ_i ÷ (ρ_i + Δ_i) + Σ_s Σ_{i: Δ_i = 0} μ_i)  ÷  Σ_s Σ_i μ_i
               # 요청 시점에 값이 맞을 확률의 수요 가중 평균. ρ는 Δ_i > 0인 대상만으로 푼다
```

| `summary.json`의 값 | 뜻 |
| --- | --- |
| `theoreticalLimit.binaryOptimal` | `F(binary-optimal)`. 이 목적함수의 최댓값이라 이것이 이론 한계다. `realtimeMatchRate`와 견준다 |
| `theoreticalLimit.harmonicOptimal` | `harmonic-optimal`의 ρ를 같은 `F`로 잰 값. 벌점 목적함수의 값은 `F`와 단위가 달라 견줄 수 없으므로 같은 잣대로 잰다 |
| `theoreticalLimit.running` | 실행한 정책(`sync.policy`)의 ρ를 같은 `F`로 잰 값. 측정값이 이 값에 못 미치면 정책이 아니라 실행(묶음이 덜 참, 워커, 반영 지연)의 손해다 |
| `theoreticalLimit.targets`, `theoreticalLimit.observationsPerSec` | 공급사별 `N_s`(스냅샷)와 지표의 마지막 `N`, `R_s` |
| `theoreticalFreshness` | 1단계 값. 위 입력으로 `uniform`의 주기적 갱신 식을 대상마다 적용한 단순 평균: `Σ_s Σ_i f_i ÷ Σ_s N_s`, `f_i = (1 − exp(−Δ_i T_s)) ÷ (Δ_i T_s)`(`Δ_i = 0`이면 1), `T_s = max(N_s ÷ R_s, min-period-ms ÷ 1000)`. `Δ`가 하나뿐이면 1단계 식과 같다 |

`F`는 갱신을 포아송 과정으로 본 값(Azar 외 2018의 목적함수)이고, 07 문서 9절의 손 계산 예 E1의 "목적함수"와 같다. `realtimeMatchRate`는 `ListSample`의 항목(요청에 실린 값)으로 재므로 수요로 가중된 값이고, 그래서 `F`도 수요로 가중한다.

대상이 수백만이 될 수 있다(조합 8천 × 지역의 숙소 500 × 공급사 둘). 정렬과 이분 탐색 한 번씩이라 `lab`에서 몇 초 안에 끝난다. 메모리는 대상 하나에 `Double` 셋이다.

### 6.2 이상선 (작업 2-21)

설계 3.12: "각 결제 확인에 대해, 고객이 상세에 들어온 시각의 정답과 확인 시각의 정답을 비교한다. 다르면 완전한 실시간이어도 실패했을 건이다."

**대상.** 화면(`screenId`)마다 첫 결제 확인 하나. 첫 결제 확인은 그 화면의 `QuoteRecord` 중 `atMs`가 가장 이르고 `result`가 `MATCH`, `CHANGED`, `SOLD_OUT` 중 하나인 것이다(U1의 "첫 결제 확인", 설계 3.3). `screenId`가 null인 기록(1단계처럼 리스트에서 바로 부른 결제 확인)은 이상선과 U1에 들어가지 않는다.

**시각.**

| 시각 | 값 |
| --- | --- |
| 들어온 시각 `t_enter` | 같은 `screenId`의 `DetailSample` 중 가장 이른 `atMs`. 없으면 그 결제 확인은 빼고 `idealUnmatched`로 센다 |
| 확인 시각 `t_check` | `QuoteRecord.checkedAtMs`. null이면(1.1 이전 기록) `atMs` |

**판정.** 결제 확인의 대상(`supplierId`, `propertyId`, `roomTypeId`, `optionId`, `rateType`, `stayKey`)으로 `GET /admin/truth/option?...&at=`을 두 번 부른다.

| `t_enter`의 정답 | `t_check`의 정답 | 이상선에서 |
| --- | --- | --- |
| 팔 수 있음, 금액 `a` | 팔 수 있음, 금액 `a` | 성공 |
| 팔 수 있음, 금액 `a` | 팔 수 있음, 다른 금액 / 팔 수 없음 | **실패** (머문 사이의 변경) |
| 팔 수 없음 | 아무것 | 성공으로 센다. `idealNotSelectable`로 따로 센다 |

마지막 줄의 이유: 들어온 순간 완전한 실시간 값을 받았다면 고객은 그 옵션을 고를 수 없었다. 이상선은 선택 실패율의 하한이므로 낮게(엄격하게) 잡는 쪽으로 정한다.

```
idealFailureRate = 이상선에서 실패한 수 ÷ 대상 수
```

- 같은 대상의 가격 확인이 유효 시간 안에 다시 오면 방언 A의 공급사는 고정된 값을 준다(03 문서 4절). 이상선은 정답과 비교하므로 이 고정을 반영하지 않는다. 고정 때문에 실제 결과가 `MATCH`가 된 건은 이상선보다 유리하게 나올 수 있고, 그만큼 U1이 너그러워진다. 2단계에는 같은 옵션을 여러 사람이 60초 안에 고르는 일이 드물어 받아들인다.
- **참고값 `idealFailureRateAtLastView`.** 화면은 머무는 동안 상세를 주기적으로 다시 부른다(FR-9). 그래서 실제 선택 실패율이 들어온 시각 기준의 이상선보다 낮게 나올 수 있다. 같은 계산을 `t_enter` 대신 "그 결제 확인 직전의 마지막 `DetailSample.atMs`"로 한 값을 함께 보고한다. 판정에는 쓰지 않는다.

### 6.3 고객 경험의 측정 (작업 2-22)

**U1 선택 실패율.**

```
firstSelectionFailureRate = 6.2의 대상 중 result가 CHANGED나 SOLD_OUT인 수 ÷ 6.2의 대상 수
```

1단계의 `selectionFailureRate`(모든 결제 확인)는 그대로 두고 보고한다. U1은 같은 화면의 두 번째 결제 확인을 넣지 않는 이 값으로 판정한다. 같은 집합에서 이상선을 재므로 둘의 차이가 서비스 탓이다.

**U2 연속 실패.** 화면마다 결제 확인을 `atMs` 순으로 놓는다. 첫 실패 `f`(`CHANGED`나 `SOLD_OUT`) 뒤, 같은 화면에서 `f.atMs`부터 유효 시간 `w` 안에 온 결제 확인 `g`가 `CHANGED`나 `SOLD_OUT`이면 두 번째 실패다.

- 창은 `f.atMs`부터 아래 끝까지다. `f.validUntilMs`가 있으면(가격 확인 결과를 고정하는 공급사) 끝은 절대 시각 `f.validUntilMs`다. `f.atMs`에 유효 시간의 길이를 더하지 않는다. 그렇게 하면 확인과 전체 재조회에 걸린 시간만큼 창이 공급사의 유효 시간보다 길어진다. `validUntilMs`가 null이면(방언 B, 유효 시간 없음) 끝은 `f.atMs + 60초`(S1의 `priceCheckValidity`와 같은 길이)다.
- 두 번째 실패는 둘로 나눈다. `g`의 대상으로 정답을 `f.atMs`와 `g.checkedAtMs`에 묻는다.

| 두 정답 | 분류 | U2 위반 |
| --- | --- | --- |
| 같다 | `avoidable`: `f`의 응답(`refreshed`)을 만들 때 이미 알 수 있었던 값으로 실패 | 예 |
| 다르다 | `afterRefresh`: 새로 고친 뒤 다시 바뀜 | 아니오. 보고만 |

`f.atMs`는 `QuoteRecord`를 남긴 시각이라 전체 재조회(06 문서 2.1)가 끝난 뒤다. 부하 스크립트는 실패한 화면에서 `refreshed`의 값으로 한 번만 다시 고른다(3절).

**U3 가격 일치율.** 쌍은 화면마다 첫 `DetailSample` 중 `listed`가 있는 것이다. `d`는 그 기록의 `suppliers` 중 `listed.supplierId`와 같은 공급사다.

- 일치: `d`가 있고 `d.cheapestTotalMinor == listed.totalMinor`. 리스트의 가격은 같은 공급사의 가장 싼 옵션과 같은 규칙으로 읽으므로(06 문서 4절) 같은 공급사끼리 견준다.
- 어긋남의 원인:

| 원인 | 조건 (위에서부터 먼저 맞는 것) | 뜻 |
| --- | --- | --- |
| `MISSING` | `d`가 없음 | 리스트에 실렸던 공급사의 저장값이 상세에 없음(만료 등) |
| `REFETCHED` | `d.refetch`가 `REFRESHED`나 `TIMED_OUT`이고 `d.confirmedAtMs > listed.confirmedAtMs` | 상세 재조회가 새 값을 가져옴 (설계의 "상세 재조회") |
| `CHANGED_BETWEEN` | `d.confirmedAtMs > listed.confirmedAtMs` | 리스트를 본 뒤 상세를 열기 전에 다른 관측(수집, 다른 사람의 재조회)이 저장소를 바꿈 (설계의 "그사이 변경") |
| `UNEXPLAINED` | 그 밖 | 같은 확인 시각인데 값이 다름. 리스트와 상세가 다른 값을 읽은 것이라 G3의 위반 후보다. 0이어야 하고, 아니면 결과 문서에 적는다 |

```
priceMatchRate = 일치 수 ÷ 쌍 수
```

U3는 판정하지 않고 일치율과 원인별 수를 보고한다(설계 1.3).

**U4 리스트의 정직함.** U3와 같은 쌍을 쓴다.

| 값 | 조건 |
| --- | --- |
| 상세에서 예약 불가 | 그 `DetailSample`의 어느 공급사도 `cheapestTotalMinor`가 없음(`suppliers`가 비어도 포함) |
| 그사이 실제로 품절 | `GET /admin/truth/bookable?region=&...&at=listed.listedAtMs`에 숙소가 있고, `at=atMs`에는 없음 |

```
unbookableInDetailRate = 상세에서 예약 불가인 쌍 ÷ 쌍 수
soldOutMeanwhileRate   = 그사이 실제로 품절된 쌍 ÷ 쌍 수
```

- 기준선을 "그사이 품절"로 두는 이유: 리스트가 본 시각에 이미 팔 수 없던 숙소를 실은 것은 리스트의 결함이라 기준선에 넣지 않는다. 상세가 연 시각에 정답상 팔 수 있는데 예약 불가로 보인 쌍은 `unbookableButBookable`로 따로 센다(재조회가 틀렸거나 저장값이 품절인 채 낡음).
- 정답 조회가 쌍마다 두 번이라, 쌍이 2,000개를 넘으면 `screenId`의 해시 순으로 앞의 2,000개만 쓴다(같은 실행이면 같은 쌍). 쓴 수를 `samples`에 적는다.

### 6.4 2단계의 판정

| 항목 | 통과 조건 |
| --- | --- |
| U1 | 6.2의 대상이 30개 이상. `firstSelectionFailureRate ≤ idealFailureRate + 0.02`. 부동소수점 오차가 없게 수로 비교한다: `50 × 실패 수 ≤ 50 × 이상선 실패 수 + 대상 수` |
| U2 | `avoidable` 두 번째 실패가 0. 첫 실패 뒤 유효 시간 안에 다시 고른 화면이 하나도 없으면 판정 불가 |
| U4 | 쌍이 30개 이상. `unbookableInDetailRate ≤ soldOutMeanwhileRate + 0.02`. 수로: `50 × 예약 불가 수 ≤ 50 × 그사이 품절 수 + 쌍 수` |
| N1 | 아래 넷 중 그 실행에 요청이 있는 것을 모두 만족. 요청이 하나도 없는 항목은 건너뛰고 `detail`에 적는다 |

N1 (NFR-1, 설계 3.2). 항목은 넷이다:

| 화면 | 조건 | 쓰는 지표 |
| --- | --- | --- |
| 리스트 | 300ms 안의 비율 ≥ 0.95 | `metasearchlayer_list_seconds` (대기한 요청 포함, 06 문서 1.2). `metasearchlayer_list_nowait_seconds`의 같은 비율은 참고로 보고 |
| 상세 (다시 묻지 않음) | 300ms 안의 비율 ≥ 0.95 | `metasearchlayer_detail_seconds{refetched="false"}` |
| 상세 (다시 물음) | 모든 요청이 `wait-cap-ms + 100ms` 안 | `metasearchlayer_detail_seconds{refetched="true"}` |
| 서버 간 조회 | `deadline-ms` 안의 비율 ≥ 0.99 | `metasearchlayer_partner_seconds` |

- "300ms 안의 비율 ≥ 0.95"는 p95 ≤ 300ms와 같은 뜻이고, 보간 없이 버킷(2.2)으로 센다.
- 상세는 `refetched` 라벨(2.2)로 다시 묻지 않은 요청과 다시 물은 요청을 가른다. 상세 전체의 `detailP95Ms`도 참고로 보고한다.
- 설계는 NFR-1을 "측정 환경에서만 판정"으로 둔다. 로컬 실행(부하기와 앱이 한 머신)의 2단계 설정은 `assert`에 N1을 넣지 않고 측정값(`nfr1`)만 보고한다. N1은 측정 환경(6단계)에서 `assert`에 넣는다.

**1단계 판정의 2단계 확장.**

| 항목 | 2단계에서 더하는 것 |
| --- | --- |
| I1 | 상세 요청이 있으면 모든 상세 응답이 `wait-cap-ms + 100ms` 안(`metasearchlayer_detail_seconds`의 그 버킷 수 = 전체 수). 설계 I1의 "상세는 상한 시간 안에 응답". `metasearchlayer_gateway_calls_on_browse_total`의 합 0은 `endpoint="partner"`를 포함한다 |
| I2 | 공급사마다 `mocksupplier_requests_total{outcome="blocked"}`도 0이어야 한다(차단 중 호출 0, NFR-4). `faults`가 그 공급사의 `limitPermits`를 직전 값보다 낮추는 횟수를 `k`라 하면: `k = 0`이면 1단계와 같다. `k > 0`이고 차단하는 공급사(프로필에 `limit.blockFor`가 있음)면 `rate_limited ≤ k`(하락 1회당 차단 최대 1회, NFR-4)와 `blocked = 0`. `k > 0`이고 차단하지 않는 공급사(방언 A)면 NFR-3의 상한으로 판정해야 하는데, 이것은 3단계(L4)에서 정하므로 판정 불가로 둔다. `window_requests_max ≤ permits`는 프로필의 `permits`(하락 전 상한)로 본다 |
| I4 | 공급사마다 방식이 다르다. 아래 |
| Q1 | 바뀌지 않는다. 엄격하게 센다: 리스트 대기(06 문서 1.2)가 `TIMED_OUT`, `NO_BUDGET`, `FAILED`로 끝나 남은 빈 첫 페이지도 `emptyListWithBookable`에 들어간다. 필터가 걸린 요청은 `ListSample`을 남기지 않으므로(06 문서 1.1) Q1은 필터 없는 요청만으로 판정된다. 원인은 판정에 쓰지 않고 `listWaitOutcomes`(`metasearchlayer_list_wait_total`의 실행 구간 증가량)로 보고한다 |

**I4 (2단계).** 프로필에 `priceCheckValidity`가 있는 공급사(가격 확인 결과를 고정함, 방언 A)는 1단계 방식 그대로다. 없는 공급사(방언 B)는 `result`가 `MATCH`나 `CHANGED`인 `QuoteRecord`마다 정답과 직접 비교한다(03 문서 8절).

1. `checkedAtMs`가 null이면 그 기록은 판정할 수 없다(`unverifiable`).
2. 대상으로 `GET /admin/truth/option?sid=&...&at=checkedAtMs`를 부른다. `available`이 true이고 `total`이 기록의 `totalMinor`와 같으면 일치.
3. 아니면 `at=atMs`로 한 번 더 부른다. 같으면 일치로 보고 `matchedAtWindowEnd`로 따로 센다.
4. 둘 다 아니면 위반.

- 3의 이유: `checkedAtMs`는 어댑터가 요청을 보내기 직전의 시각이고(02 문서 A8), mock은 요청을 받은 시각의 값을 준다(03 문서 8절). 값의 시각은 `[checkedAtMs, atMs]` 안 어딘가다. 그 사이에 변경이 하나 있으면 앞 끝의 정답과 다를 수 있으므로 뒤 끝도 본다. 그 짧은 구간에 두 번 바뀌어 둘 다 어긋나는 경우는 위반으로 센다(엄격한 쪽으로 틀린다).
- 판정: 위반이 하나라도 있으면 실패. 위반이 없고 `unverifiable`이 있으면 판정 불가. `detail`에 공급사별로 확인한 수, 위반 수, `matchedAtWindowEnd` 수, `unverifiable` 수를 적는다.
- 기록 발행 실패가 판정을 막는 규칙(`Judge.gate`)은 U1, U2, U4에도 쓴다. 기대는 기록 종류: U1과 U2는 `QUOTE`, `DETAIL_SAMPLE`, U4는 `DETAIL_SAMPLE`.

### 6.5 그 밖의 2단계 측정값

| 이름 | 계산 |
| --- | --- |
| `detailRefetchRate` | `metasearchlayer_detail_requests_total{called="true"}` ÷ 전체 (09 문서 8절) |
| `detailRefetchOutcomes` | `metasearchlayer_detail_refetch_total`의 증가량을 `class`, `outcome`, `joined`별로. D3에서 합치기(09 문서 4절)를 보는 데 쓴다 |
| `partnerPricedRate` | `metasearchlayer_partner_items_total{priced="true"}` ÷ 전체 (설계 3.3의 가격 응답률) |
| `listWaitOutcomes` | `metasearchlayer_list_wait_total`의 `outcome`별 증가량 |
| `budgetGranted` | `metasearchlayer_budget_granted_total`의 공급사, 등급별 증가량 |
| `limitSignals` | `metasearchlayer_budget_limit_signals_total`의 공급사, `signal`별 증가량 |
| `detailP95Ms`, `listNowaitP95Ms`, `partnerP95Ms` | 히스토그램에서 (참고) |
| `nfr1` | N1의 네 값 |
| `windows` | 아래 |

**구간 측정 (`windows`).** 1단계의 G1은 버스트 전 평상시 구간과 유지 구간의 공급사 호출만 쟀다. 2단계는 같은 두 구간에서 아래도 잰다. D2(상세 100배)에서 G2를 판단하는 근거다.

| 값 | 구간마다 |
| --- | --- |
| `supplierCallsPerSec` | 1단계 G1과 같음 |
| `quoteP95Ms`, `listP95Ms`, `detailP95Ms` | 그 구간의 히스토그램 증가량에서 |
| `detailRefetchNoBudget` | `metasearchlayer_detail_refetch_total{class="DETAIL", outcome="NO_BUDGET"}`의 증가량 (상세 몫 소진의 증거) |
| `grantedPerSec` | `metasearchlayer_budget_granted_total`의 등급별 증가량 ÷ 구간 초 |

구간은 G1과 같은 식으로 정한다. 버스트 모양은 `traffic.shape`나 `traffic.detailOnly.shape`(4절) 중 burst인 것 하나에서 온다. 둘 다 burst면 설정 오류다.

### 6.6 3단계의 측정과 판정 (작업 3-1, 3-11)

**앱 여러 대의 측정값** (`measures`, 7절)

| 이름 | 계산 |
| --- | --- |
| `replicas` | 설정의 값 |
| `replicasObserved` | 수집 시점의 `count(up{job="app"} == 1)` |
| `budgetUtilization` | 공급사마다 `budgetGranted`의 등급 합 ÷ (`permits ÷ per초` × 부하 초). 보고만 한다 |
| `grantedByInstance` | `sum by (sid, instance) (increase(metasearchlayer_budget_granted_total[run]))` |
| `scorerHolders` | 공급사마다 `max_over_time((sum by (sid) (metasearchlayer_sync_scorer_held))[<run>s:5s])`(`max`)와 수집 시점의 `sum by (sid) (metasearchlayer_sync_scorer_held)`(`atEnd`) |

**I2의 근거.** I2의 통과 조건은 바뀌지 않는다. 다만 통과로 끝난 I2에 아래가 하나라도 있으면 판정 불가(`pass: null`)로 바꾸고 `detail`에 이유를 적는다. 대수를 재지 못했거나 담당이 겹친 실행은 I2의 근거가 되지 못한다. 실패는 그대로 실패다.

- `replicasObserved`가 `replicas`와 다르다
- `scorerHolders`의 `max`가 1보다 크다
- `replicas`가 2 이상인데 `replicasObserved`를 재지 못했거나, 공급사의 `scorerHolders`가 없다(지표를 못 읽음). `replicas`가 1이면 이 둘은 값이 없어도 통과를 막지 않는다(2단계 이전 결과와 같다)

**I3 (장애 격리)**

*장애 공급사와 다른 공급사.* `faults`의 항목 중 `set`에 아래 하나라도 있으면 그 공급사는 장애 공급사다. 나머지 공급사가 "다른 공급사" `O`다. `outage: true`, `latencyMultiplier`가 1보다 큼, `errorRate`가 프로필(과 `supplierOverrides`)의 값보다 큼. `limitPermits`, `changeRateMultiplier`만 바꾸는 항목은 장애가 아니다.

*구간.* 부하 시작을 0으로 하고 `settle`은 30초다.

| 구간 | 시작 | 끝 |
| --- | --- | --- |
| 평상시 `B` | `settle` | 장애 항목의 가장 이른 `at` (`t0`) |
| 장애 `D` | `t0 + settle` | 장애 공급사마다 마지막 되돌림(`outage: false`, `latencyMultiplier ≤ 1`, `errorRate`가 프로필 값 이하, 그 공급사의 마지막 장애 항목보다 뒤)의 `at`을 구해 그 최댓값. 되돌림이 없는 공급사는 부하 끝 |

*값.* `O`의 공급사 `s`마다 두 구간에서 `sid="s"`로 잰다(구간 조회는 6.5의 `windows`와 같은 방식).

| 값 | 식 |
| --- | --- |
| 수집 처리량 `r(s)` | `sum(increase(metasearchlayer_sync_calls_total{outcome="ok"}[w]))` ÷ 구간 초 |
| 결제 확인 지연 `q(s)` | `histogram_quantile(0.95, sum by (le) (increase(metasearchlayer_quote_seconds_bucket[w])))` |
| 결제 확인 수 `n(s)` | `sum(increase(metasearchlayer_quote_seconds_count[w]))` |

*통과 조건.* `O`의 모든 공급사에서 둘 다 만족한다. 나빠지는 쪽만 본다(10 문서 9절): 늘거나 빨라진 것은 통과다.

- 수집: `r_D ≥ 0.9 × r_B`. 오차 없이 `10 × calls_D × sec_B ≥ 9 × calls_B × sec_D`
- 결제: `q_D ≤ 1.1 × q_B + 50ms`. 오차 없이 `10 × q_D ≤ 11 × q_B + 500`(ms)

*판정 불가.* 구간 하나라도 60초 미만, `calls_B = 0`, `n_B`나 `n_D`가 30 미만, Prometheus가 값을 주지 못함(빈 결과나 NaN). 하나라도 실패한 공급사가 있으면 판정 불가보다 실패가 먼저다. 공급사의 결제 확인 시리즈가 비어도 `sid` 없이 센 결제 확인 수에 값이 있으면 그 공급사의 `n`은 0이다(10 문서 6절). `detail`은 건수 부족으로 적는다.

*설정 오류(종료 코드 2).* `assert`에 I3이 있는데 장애 공급사가 없거나 `O`가 비었다. 실행기는 compose를 띄우기 전에 확인한다.

`faultEvidence`(7절)는 보고만 한다. 장애 공급사마다 `metasearchlayer_sync_calls_total{outcome="ok"}`의 초당 처리량과 `mocksupplier_response_seconds{sid}`의 p99(ms)를 두 구간에서 적는다. F1의 `outage`는 mock 지표에 잡히지 않아 비거나 낮게 나온다. 장애가 실제로 걸렸는지는 결과 문서에서 이 둘로 확인한다.

## 7. `summary.json`

```json
{
  "name": "relaxed", "startedAtMs": 0, "durationSec": 600, "seed": 20261129,
  "measures": {
    "realtimeMatchRate": 0.0, "listInclusionRate": 0.0, "listInclusionTop80": 0.0,
    "emptyListWithBookable": 0, "selectionFailureRate": 0.0,
    "quoteCounts": { "match": 0, "changed": 0, "soldOut": 0, "unverified": { "NO_BUDGET": 0 } },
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

**2단계에서 더하는 것.** `measures`에 아래를 더한다. 1단계의 키는 그대로다. 값을 구할 수 없으면 null이다.

```json
{
  "firstSelectionFailureRate": 0.0, "idealFailureRate": 0.0, "idealFailureRateAtLastView": 0.0,
  "ideal": { "targets": 0, "failures": 0, "notSelectable": 0, "unmatched": 0 },
  "secondFailures": { "avoidable": 0, "afterRefresh": 0, "reselectedScreens": 0 },
  "priceMatchRate": 0.0,
  "priceMismatch": { "MISSING": 0, "REFETCHED": 0, "CHANGED_BETWEEN": 0, "UNEXPLAINED": 0 },
  "unbookableInDetailRate": 0.0, "soldOutMeanwhileRate": 0.0, "unbookableButBookable": 0,
  "detailRefetchRate": 0.0, "detailRefetchOutcomes": { "DETAIL": { "REFRESHED": { "joined": 0, "new": 0 } }, "CHECKOUT": {} },
  "partnerPricedRate": 0.0,
  "listWaitOutcomes": { "FILLED": 0, "TIMED_OUT": 0, "NO_BUDGET": 0 },
  "budgetGranted": { "S1": { "CHECKOUT": 0, "DETAIL": 0, "LIST_WAIT": 0, "BACKGROUND": 0 } },
  "limitSignals": { "S2": { "throttled": 0, "blocked": 0 } },
  "detailP95Ms": 0, "listNowaitP95Ms": 0, "partnerP95Ms": 0,
  "nfr1": { "listWithin300ms": 0.0, "listNowaitWithin300ms": 0.0, "detailRefetchedWithinCap": 0.0, "detailNotRefetchedWithin300ms": 0.0, "partnerWithinDeadline": 0.0 },
  "theoreticalLimit": {
    "binaryOptimal": 0.0, "harmonicOptimal": 0.0, "running": 0.0,
    "targets": { "S1": { "snapshot": 0, "gauge": 0 } }, "observationsPerSec": { "S1": 0.0 }, "note": null
  },
  "i4": { "S2": { "checked": 0, "violations": 0, "matchedAtWindowEnd": 0, "unverifiable": 0 } },
  "windows": { "baseline": { "seconds": 0, "supplierCallsPerSec": 0.0, "quoteP95Ms": 0, "listP95Ms": 0, "detailP95Ms": 0, "detailRefetchNoBudget": 0, "grantedPerSec": {} },
               "hold": { "seconds": 0 } },
  "samples": { "listSample": 0, "coverageSnapshot": 0, "quote": 0, "detailSample": 0, "honestyPairs": 0, "honestyPairsUsed": 0 }
}
```

`windows`는 버스트 모양이 없으면 null이다. 1단계의 `supplierCallsPerSecBeforeBurst`, `supplierCallsPerSecDuringBurst`는 `windows`와 같은 값을 그대로 둔다.

**3단계에서 더하는 것.** `measures`에 아래를 더한다(6.6). 값을 구할 수 없으면 null이고 I3을 `assert`하지 않으면 `i3`는 null이다.

```json
{
  "replicas": 3, "replicasObserved": 3,
  "budgetUtilization": { "S1": 0.0, "S2": 0.0 },
  "grantedByInstance": { "S1": { "<instance>": 0 } },
  "scorerHolders": { "S1": { "max": 1, "atEnd": 1 } },
  "i3": {
    "faulted": ["S1"], "baseline": { "fromSec": 30, "toSec": 240 }, "fault": { "fromSec": 270, "toSec": 480 },
    "others": { "S2": { "syncOkPerSec": { "baseline": 0.0, "fault": 0.0 },
                        "quoteP95Ms": { "baseline": 0, "fault": 0 }, "quotes": { "baseline": 0, "fault": 0 } } },
    "faultEvidence": { "S1": { "syncOkPerSec": { "baseline": 0.0, "fault": 0.0 }, "mockResponseP99Ms": { "baseline": 0, "fault": 0 } } }
  }
}
```

표본이 너무 적으면(예: `coverageSnapshot`이 30 미만) 그 측정값을 쓰는 판정은 통과도 실패도 아닌 `"pass": null`로 두고 `detail`에 이유를 적는다. 이 경우 종료 코드는 1이다.

## 8. 스윕과 그래프

`lab sweep <설정 파일> --param traffic.demandToBudget --values 0.5,1,2,5,10`은 값마다 `lab run`을 차례로 돌리고 `results/<name>-sweep-<시각>/sweep.csv`에 측정값을 모은다. 그래프는 `lab plot <sweep.csv>`가 SVG로 그린다. 가로축은 스윕한 값, 세로축은 `listInclusionRate`, `realtimeMatchRate`, `supplierCallsPerSec`이고, `legacyCallsPerSec`과 공급사 한도를 선으로 함께 긋는다.

**2단계에서 더하는 것.**

- `sweep.csv`에 열을 더한다: `firstSelectionFailureRate`, `idealFailureRate`, `priceMatchRate`, `unbookableInDetailRate`, `soldOutMeanwhileRate`, `detailRefetchRate`, `partnerPricedRate`, `theoreticalLimit.binaryOptimal`, `theoreticalLimit.running`, 그리고 판정별 통과 여부(`U1`, `U2`, `U4` 등, 값은 `true`, `false`, 빈칸).
- 그래프 하나를 더 그린다: 세로축 `firstSelectionFailureRate`에 `idealFailureRate`를 선으로(설계 B1 "이상선을 함께 긋는다"). 기존 그래프의 `realtimeMatchRate` 옆에 `theoreticalLimit.binaryOptimal`을 선으로 긋는다.
- `--values`가 숫자가 아니면(예: `sync.policy`, A1) 가로축을 값의 순서대로 놓은 범주로 그리고 선 대신 점을 찍는다.
- 스윕의 값마다 같은 시드로 돌린다. 설정 파일의 다른 값은 바꾸지 않는다(1단계와 같다).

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

2단계 (사후 대조와 판정, `lab.audit`. 정답은 가짜 `GroundTruth`):

| # | 상황 | 기대 |
| --- | --- | --- |
| M10 | 화면의 첫 결제 확인. 대상 옵션의 정답이 들어온 시각과 확인 시각 사이에 바뀜 / 바뀌지 않음 | 이상선 실패로 셈 / 세지 않음 (작업 2-21의 "머문 사이 변경이 있는 건만 집계됨") |
| M11 | 들어온 시각에 정답상 팔 수 없던 옵션의 결제 확인 | 이상선 실패로 세지 않고 `notSelectable` 1 |
| M12 | 한 화면에 결제 확인 둘(첫째 `CHANGED`, 둘째 `MATCH`) | `firstSelectionFailureRate`의 대상은 첫째 하나. 1단계 `selectionFailureRate`는 둘 다 셈 |
| M13 | `screenId`는 있는데 같은 `screenId`의 `DetailSample`이 없음 | 이상선과 U1에서 빠지고 `unmatched` 1 |
| M14 | 첫 실패 뒤 유효 시간 안의 둘째 실패. 둘째 대상의 정답이 `f.atMs`와 `g.checkedAtMs`에서 같음 / 다름 | `avoidable` 1, U2 실패 / `afterRefresh` 1, U2 통과 |
| M15 | 첫 실패 뒤 유효 시간이 지나서 온 둘째 실패 | 두 번째 실패로 세지 않음 |
| M16 | 방언 B의 첫 실패(`validUntilMs` null) 뒤 50초에 둘째 실패 | 60초 창 안이라 두 번째 실패로 셈 |
| M16a | 방언 A의 첫 실패: `checkedAtMs` = t, `validUntilMs` = t + 60초, `atMs` = t + 3초(재조회에 3초). 둘째 실패가 t + 61초 | 창(`validUntilMs`까지) 밖이라 두 번째 실패로 세지 않음 |
| M17 | U3 쌍: 같은 공급사 가격이 같음 / `refetch` `REFRESHED`이고 확인 시각이 늦어짐 / `NOT_NEEDED`이고 확인 시각이 늦어짐 / 확인 시각이 같은데 금액이 다름 / 공급사가 없음 | 일치 / `REFETCHED` / `CHANGED_BETWEEN` / `UNEXPLAINED` / `MISSING` |
| M18 | U4 쌍: 상세의 모든 공급사에 가장 싼 옵션이 없음, 정답은 `listedAtMs`에 팔 수 있고 `atMs`에 없음 | 예약 불가 1, 그사이 품절 1 |
| M19 | U4 쌍: 상세에서 예약 불가인데 정답은 `atMs`에 팔 수 있음 | 예약 불가 1, 그사이 품절 0, `unbookableButBookable` 1 |
| M20 | U1: 대상 100, 실패 7, 이상선 실패 5 / 대상 100, 실패 8, 이상선 실패 5 / 대상 29 | 통과(정확히 2%p) / 실패 / 판정 불가 |
| M21 | U4: 쌍 100, 예약 불가 3, 그사이 품절 1 / 예약 불가 4 | 통과 / 실패 |
| M22 | 방언 B 공급사의 `MATCH`: `checkedAtMs`의 정답과 같음 / 앞 끝은 다르고 `atMs`의 정답과 같음 / 둘 다 다름 / `checkedAtMs`가 null | 통과 / 통과, `matchedAtWindowEnd` 1 / I4 실패 / 판정 불가 |
| M23 | 방언 A 공급사와 방언 B 공급사의 기록이 섞임 | A는 가격 확인 기록과, B는 정답과 대조. `/admin/price-checks?sid=S2`를 부르지 않음 |
| M24 | `DetailSample`, 새 필드가 있는 `QuoteRecord`, 1단계 형식의 `QuoteRecord`가 섞인 `audit-events.jsonl` | 모두 읽힘. 1단계 기록의 새 필드는 null |
| M25 | 차단하는 공급사에 `blocked` 1건 | I2 실패 |
| M26 | `limitPermits`를 한 번 낮추는 `faults`, 차단하는 공급사의 `rate_limited` 1건 / 2건 | I2 통과 / 실패 |
| M27 | 상세 히스토그램에서 `le = 상한 + 0.1`의 수가 전체보다 1 작음 | I1 실패 |
| M28 | 리스트 300ms 안 비율 0.95 / 0.94, 서버 간 조회 요청이 없음 | N1 통과, 서버 간 조회는 건너뛰었다고 `detail`에 적음 / 실패 |
| M29 | 07 문서 9절의 E1(대상 넷, `R` 시간당 12)을 한 공급사의 대상으로 넣음. `maxRate`는 걸리지 않게 크게 | `theoreticalLimit.binaryOptimal`이 0.6333, `running`(`uniform`)이 0.5238 (손 계산, `core.policy`를 그대로 씀) |
| M30 | 순위와 옵션·객실 수를 아는 숙소 하나, 박수 2, `changeRatePerHour` 0.05, `skew` 1 | `Δ_i`가 손 계산과 일치. 정원을 넘는 옵션은 세지 않음 |
| M30a | E1의 대상 넷에 `Δ = 0`, μ = 2인 대상 하나를 더함 | 정책 입력은 넷 그대로(값이 NaN이 아님), `binaryOptimal` = (0.6333 × 15 + 2) ÷ 17. `theoreticalFreshness`의 그 대상 몫은 1 |
| M31 | `seen:stays`를 읽지 못함 | 이론 한계 값들이 null이고 `note`에 이유. 다른 측정과 판정은 그대로 |
| M32 | `DETAIL_SAMPLE` 발행 실패가 1건, 읽은 기록만으로는 U1 통과 | U1 판정 불가(`Judge.gate`) |

2단계 (설정, 계산선, 부하 스크립트):

| # | 상황 | 기대 |
| --- | --- | --- |
| M33 | `sync.policy`에 다섯 이름 각각 / `optimal` | 읽힘 / 종료 코드 2 |
| M34 | `detailRatio: 0.1`, `checkoutRatio: 0.2` | 종료 코드 2 |
| M35 | `assert`에 U1이 있고 `detailRatio`가 0 | 종료 코드 2 |
| M36 | `traffic.shape`와 `detailOnly.shape`가 둘 다 burst / `detailOnly`에 `rps`와 `users`를 함께 줌 | 종료 코드 2 |
| M37 | 1단계의 `scenarios/*.yaml` 전부 | 오류 없이 읽히고, k6에 넘기는 1단계 변수의 값이 2단계 이전과 같음 |
| M38 | 주어진 리스트, 상세, 서버 간 조회, 결제 확인 요청 수와 한도, `callsPerDetail: auto`(S1 1.0, S2 0.35) | `legacyCallsPerSec`이 손 계산과 일치 (M8의 2단계판) |
| M39 | 4.2의 바탕 설정, `demandToBudget: 1` | 구한 `listRps`가 손 계산(≈ 9.5)과 일치 |
| M40 | 상세와 서버 간 조회가 0인 설정 | `listRps`와 `legacyCallsPerSec`이 1단계 식과 같음 |

부하 스크립트 (`load/lib.test.mjs`. 순수 함수만):

| # | 상황 | 기대 |
| --- | --- | --- |
| K1 | 머무는 시간 1만 번 뽑기, 평균 2분 | 평균이 2분의 ±5%, 최댓값이 평균의 10배 이하 |
| K2 | 리스트 항목과 경과 시간으로 `X-Debug-Listed` 만들기 | `<sid>\|<totalMinor>\|<confirmedAtMs>\|<경과 ms>` 형식. 경과는 0 이상의 정수 |
| K3 | 상세 응답에서 객실 고르기 | 팔 수 있는 옵션 중 가장 싼 것. 같으면 `supplierId`, `optionId` 순. 옵션이 없으면 null |
| K4 | `refreshed`에서 다시 고르기 | 같은 `roomTypeId`가 있으면 그 객실의 가장 싼 옵션, 없으면 전체에서 가장 싼 옵션 |
| K5 | 서버 간 조회의 숙소 뽑기 | 20개, 중복 없음, 모두 `[0, PROPERTIES)`의 `p` + 6자리 |
| K6 | 필터 뽑기 1만 번 | 항목 셋(`stars`, `minReview`, `subRegion`) 중 비지 않은 부분집합. `stars`는 1 ~ 5의 비지 않은 부분집합, `minReview`는 네 값 중 하나, `subRegion`은 `<지역>-s01` ~ `-s<SUB_REGION_MAX>`. 06 문서 1.1의 범위 안 |
| K7 | `PARTNER_RATIO` 0.8, `LIST_RPS` 2, `SCROLL_MEAN` 3 | `partner` 시나리오의 도착 수 24 |
| K8 | 스텁 서버(`load/stub-server.mjs`에 상세, 서버 간 조회, `refreshed`를 더함)로 1분 실행 | 세 시나리오가 모두 돌고 오류 0 (작업 2-23의 "로컬 1분 실행") |

3단계 (`lab`의 단위 테스트. 가짜 `CommandRunner`, `PrometheusApi`). 상황과 기대는 10 문서 7절의 표가 정한다:

| # | 대상 |
| --- | --- |
| RP5 ~ RP11 | `replicas`의 검증, `startStack`의 명령과 환경, 건강 확인, 앱 지표의 집계, `budgetUtilization`, I2의 근거, compose와 nginx와 Prometheus 설정 |
| I3-1 ~ I3-10 | 장애 공급사와 구간, 통과 조건과 경계, 판정 불가, 설정 오류, 인스턴스별 시리즈의 합, 나빠지는 쪽만 보기, `faultEvidence` |

## 10. 설계와 다르게 정한 것 (2단계)

| 설계 | 이 문서 | 이유 |
| --- | --- | --- |
| 이상선은 "각 결제 확인"에 대해 (3.12) | 화면마다 첫 결제 확인만. 들어온 시각에 정답상 팔 수 없던 옵션은 이상선에서 성공으로 셈 | U1이 "첫 결제 확인"의 실패율이다(3.3). 같은 집합에서 재야 차이가 서비스 탓이 된다. 팔 수 없던 옵션은 완전한 실시간이면 고를 수 없었으므로, 하한을 엄격한 쪽으로 둔다(6.2) |
| U2 "같은 화면에서 유효 시간 안에 두 번째 실패 0" (1.3) | 두 번째 실패 중 새로 고친 뒤 정답이 다시 바뀐 것(`afterRefresh`)은 위반이 아니고 보고만 함. 유효 시간이 없는 공급사는 60초 | 이상선과 같은 생각이다: 새로 고친 뒤의 변경은 누구도 못 막는다. U2가 막으려는 것은 낡은 화면에서 다시 고르는 것이다(FR-11). 60초는 S1의 유효 시간이다(6.3) |
| I4 "진행된 결제 중 정답과 다른 가격 0건" (1.3) | 가격 확인을 고정하는 공급사는 공급사가 내준 기록과 대조(1단계), 고정하지 않는 공급사는 확인 시각의 정답과 직접 비교하고 응답 시각의 정답도 허용 | 03 문서 8절. 값의 시각이 요청과 응답 사이 어딘가라서다(6.4) |
| 이론 한계는 "실행 중 관측된 대상별 수요와 변경 빈도"로 (3.12) | 수요는 부하가 끝난 직후의 `demand:` 스냅샷(감쇠된 값), 변경 빈도는 정답 쪽 변경 모델의 실제 값 | 대상별 수요를 실행 내내 따로 모을 곳이 없고, 앱이 정책에 쓰는 수요가 바로 그 스냅샷이다. 변경 빈도를 정답으로 두어야 "가능한 최선"이 된다(6.1) |
| 이론 한계는 두 최적 정책의 목적함수 최댓값 (3.12) | 두 정책의 ρ를 모두 `binary-optimal`의 목적함수(요청 시점에 맞을 확률의 수요 가중 평균)로 잼 | `harmonic-optimal`의 벌점은 일치율과 단위가 달라 견줄 수 없다. 이 목적함수의 최댓값은 `binary-optimal`의 값이다(6.1) |
| NFR-1 (3.2) | `metasearchlayer_detail_seconds`에 `refetched` 라벨을 더해 상세의 두 조건을 모두 N1에 넣음. N1은 로컬 실행에서 `assert`에 넣지 않고 보고만 | 설계가 NFR-1을 측정 환경에서만 판정한다(6.4) |
| 서버 간 조회 비중 (3.14 "전체의 80%") | (리스트 요청 + 서버 간 조회) 중 서버 간 조회의 비율 | 상세는 리스트를 본 사용자 중에서 생겨 따로 정해진다. 리스트와의 비율로 두면 도착 수를 한 식으로 구한다(4.1) |
| 계산선의 상세 (AS-14 "공급사 수만큼") | `callsPerDetail: auto` = 공급사 `share`의 합. 캐시 적중률은 상세와 서버 간 조회에도 곱함 | 숙소 하나를 파는 공급사 수의 평균이다. 설계 1.1의 식이 모든 조회에 캐시를 곱한다(4.1) |
| B1 비율 0.5 ~ 100 (3.14) | 로컬에서 0.5 ~ 10, 숙소 5천 | 8GB 안에 들어가는 규모다. 10은 X3의 최소선이다(4.1) |
| 서버 간 조회의 클라이언트 (설계에 없음) | 부하 스크립트가 가상 파트너 10개의 클라이언트 ID를 돌려 씀 | 하나로 보내면 수요 신호가 분당 60개로 잘려 서버 간 조회의 수요가 수집에 거의 반영되지 않는다(3.1) |

## 11. 정한 것과 남은 것

오케스트레이터가 정한 것:

| 항목 | 결정 |
| --- | --- |
| 상세 응답 시간의 재조회 여부 | `metasearchlayer_detail_seconds`에 `refetched` 라벨을 더하고(2.2), NFR-1의 두 상세 조건을 N1에 넣는다(6.4). 로컬 실행은 보고만 |
| A4의 포아송 가정을 어기는 변경 | 2단계에서 다루지 않는다. A4는 `prices.skew`만 바꾼다. 03 문서에 mock 기능이 없다 |
| T4의 NFR-6 채움 시간 | 판정하지 않고 보고만 한다. 값은 상위 80% 조건의 `CoverageSnapshot`을 30초 구간으로 묶어 포함률이 0.95 이상이 되는 첫 구간의 시작으로 어림해 결과 문서에 적는다 |
| G2, G5, X3, X4와 T3·T6·D2·D3·L5의 추가 통과 조건 | `lab`이 자동 판정하지 않는다. 측정값(4.2의 "판정과 보는 것")만 내고 결과 문서에서 판단한다 |
| 07 문서 8절의 추정 Δ가 요금 유형 수를 곱함 | 알려진 편향으로 둔다(6.1). 정답 쪽 Δ에는 곱하지 않는다 |
| 서버 간 조회의 수요 신호가 클라이언트 상한에 걸림 | 부하 스크립트가 가상 파트너 10개의 클라이언트 ID를 돌려 쓴다(3.1) |

다른 문서에 맞출 것은 오케스트레이터가 다른 PR에서 고친다: 06 문서의 실험 전용 헤더 둘과 4절의 "대조용 기록은 남기지 않는다"(1.1), 06·09 문서의 지표 정의에 대한 버킷 경계와 `refetched` 라벨(2.2), 03 문서 3절의 "`lab`은 `id`, `share`, `limit`만 읽는다"(6.1, 6.4에서 `lab`이 `changeRatePerHour`, `priceCheckValidity`, `limit.blockFor`도 읽는다).

남은 것:

| 항목 | 왜 | 권하는 것 |
| --- | --- | --- |
| (없음) | 부하 스크립트의 `subRegion` 필터는 01 문서의 `subRegionId`가 정해져 3.1에 더했다(`SUB_REGION_MAX`) | - |
