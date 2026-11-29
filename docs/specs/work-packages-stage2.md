# 2단계 작업 묶음(WP)

2단계 작업(plan.md 2-1 ~ 2-34)을 서로 겹치지 않는 WP로 나눈다. 1단계 WP의 규칙([work-packages.md](work-packages.md))을 그대로 따르고, 1단계에서 배운 것 셋을 더한다.

## 1단계에서 배운 것

| 배운 것 | 1단계에서 있었던 일 | 2단계 규칙 |
| --- | --- | --- |
| WP는 작게 | WP F(태스크 6개, 2,700줄)는 Codex 리뷰가 라운드마다 20 ~ 40분 걸렸다 | WP 하나에 태스크 3개 이하. 성격이 다른 모듈은 다른 WP |
| 빈 등록은 구현한 WP가 | 빈 등록을 WP H에 몰아 두어, E와 Q가 F의 `AuditRecorder` 빈을 기다렸다 | 구현을 만든 WP가 자기 패키지의 `@Configuration`에서 빈까지 등록한다. `app.config`에는 여러 WP에 걸친 것만 둔다 |
| 경로는 하위 패키지까지 | 배선 쪽 `app.config.CatalogConfig`와 WP E의 `app.catalog.CatalogConfig`가 같은 빈 이름으로 부딪혔다 | 한 패키지를 두 WP가 쓰면 하위 패키지로 경로를 나눈다. `@Configuration` 클래스 이름은 패키지 이름을 앞에 붙인다(예: `ListWaitConfig`) |

## 순서

```
WP 2-0 (인터페이스 규약)  →  1차: BUD, MOCKB, DEM, RATE, STORE, PARTNER, LIST, DETAIL, LAB, K6  →  2차: ADPB, POLICY, DETAIL2, CHECKOUT  →  G2  →  H2
```

- WP 2-0은 오케스트레이터가 혼자 한다. 끝나야 나머지가 시작된다.
- 1차와 2차의 WP는 2-0이 선언한 인터페이스에만 기댄다. 2차는 1차의 구현이 머지돼야 통합 테스트가 의미 있는 것들이다.
- 동시에 도는 WP는 5 ~ 6개로 제한한다(로컬 Docker 8GB에서 Testcontainers와 Gradle 빌드가 겹친다).
- 기존 테스트의 기대를 바꿔야 하는 WP는 PR 본문의 "바뀐 기존 테스트" 절에 테스트 이름과 이유를 적는다. 오케스트레이터가 작업 기록(`docs/worklog.md`)에 남긴다. 2단계 명세가 이미 예고한 것은 아래 각 WP에 적어 두었다.

## WP 2-0: 인터페이스 규약 (오케스트레이터)

| | |
| --- | --- |
| 작업 | 2단계 인터페이스 선언. 구현은 넣지 않는다(예외 아래) |
| 스펙 | 01, 02, 04, 05, 06, 07, 08, 09의 선언 부분 |
| 경로 | `core/src/**`의 `core.model`, `core.supplier`, `core.event`, 새 `core.policy`의 인터페이스. `core.seed`의 하위 지역 배정(아래). 아래 표의 app 인터페이스 파일 |
| 끝났다는 것 | 아래가 모두 선언돼 있고 `./gradlew build` 통과. 1단계 테스트 모두 통과 |

선언할 것:

| 선언 | 패키지 | 구현하는 WP | 스펙 |
| --- | --- | --- | --- |
| `SubRegionId`, `PropertyInfo.subRegionId`, `Catalog.subRegions` | `core.model` | 2-0(시드 배정까지) | 01, 03 |
| `PolicyTarget`, `SyncPolicy` | `core.policy` | POLICY | 07 9절 |
| 2단계 대조용 기록(08 1절이 더한 것) | `core.event` | LAB | 08 |
| `BudgetClient.report`, `LimitSignal`, `BudgetReader` | `app.budget` | BUD | 04 4절 |
| `DemandSignals`, `DemandChannel`, `StayDemand` | `app.sync` | DEM | 07 7절 |
| `ChangeRates` | `app.sync` | RATE | 07 8절 |
| `PiggybackQueue` | `app.sync` | POLICY | 09 4절 |
| `ListWait`, `ListWaitOutcome`, `ListFilter` | `app.listwait` | LIST | 06 1.2 |
| `DetailService`, `DetailView`, `RefetchOutcome` | `app.detail` | DETAIL | 09 |

`PropertyInfo`에 필드를 더하면 `core.seed`의 `SeedCatalog`가 컴파일되지 않으므로, 2-0이 03의 하위 지역 시드 규칙까지 구현한다(같은 시드면 같은 배정 테스트 포함).

## 1차

### BUD: 예산 등급과 한도 적응

| | |
| --- | --- |
| 작업 | 2-1, 2-2, 2-3 |
| 스펙 | 04 전부 |
| 경로 | `app/.../budget/**`, `app/.../gateway/**`(인터페이스 파일 제외), `app/src/main/resources/lua/budget_*.lua`, 같은 패키지의 테스트, `app/src/main/resources/application.yml`의 `metasearchlayer.budget.*`(S2의 `checkout-floor-by-supplier`) |
| 끝났다는 것 | 04의 B1 ~ B15, L1 ~ L10, R1 ~ R10, P1 ~ P6, G1 ~ G7 통과. 1단계 B7은 `-PincludeSlow`로 통과 |
| 주의 | `BudgetReader`를 구현하고 빈으로 등록한다. 수집 엔진(`app.sync`)의 예산 식 복사본을 지우는 것은 POLICY의 일이다 |

### MOCKB: mock 방언 B

| | |
| --- | --- |
| 작업 | 2-4, 그리고 03 9절(시드 기간 밖 날짜) |
| 스펙 | 03의 2단계 부분 |
| 경로 | `mock-supplier/src/**` |
| 끝났다는 것 | 03의 MB1 ~ MB16, MD1 ~ MD6 통과. 방언 A 테스트 모두 통과 |
| 주의 | `deploy/suppliers/S2.yaml`은 만들지 않는다(ADPB의 일. 만들면 app이 S2 어댑터를 찾다 기동하지 못한다). 테스트용 프로필은 `mock-supplier/src/test/resources/`에 둔다 |

### DEM: 수요 신호

| | |
| --- | --- |
| 작업 | 2-6 |
| 스펙 | 07 7절 |
| 경로 | `app/.../sync/demand/**`(새 하위 패키지), `app/src/main/resources/lua/demand_*.lua`, 같은 패키지의 테스트 |
| 끝났다는 것 | 07의 수요 신호 테스트 번호 통과 |
| 주의 | 리스트, 상세, 서버 간 조회의 호출 쪽(`touch` → `record`)은 각 WP(LIST, DETAIL, PARTNER)가 바꾼다 |

### RATE: 변경 빈도 추정

| | |
| --- | --- |
| 작업 | 2-7 |
| 스펙 | 07 8절, 05 8절 |
| 경로 | `app/.../sync/rate/**`(새 하위 패키지), `app/src/main/resources/lua/rate_*.lua`, 같은 패키지의 테스트 |
| 끝났다는 것 | 07, 05의 변경 빈도 추정 테스트 번호 통과(합계 원자 갱신 Y50, P14 포함) |

### STORE: 저장소 만료와 같은 버전 확인 시각

| | |
| --- | --- |
| 작업 | 2-20, 그리고 05 5절의 같은 버전 확인 시각 갱신 |
| 스펙 | 05 4 ~ 5절의 2단계 부분 |
| 경로 | `app/.../store/**`(인터페이스 파일 제외), `app/src/main/resources/lua/store_*.lua`, 같은 패키지의 테스트 |
| 끝났다는 것 | 05의 S7 ~ S12 통과 |
| 바뀌는 기존 테스트 | `RedisPriceStoreTest`의 "TTL은 체크아웃 다음 날 0시까지다"(07 문서가 예고, TTL 기준이 체크인과 7일 미사용으로 바뀜) |

### PARTNER: 서버 간 조회

| | |
| --- | --- |
| 작업 | 2-10 |
| 스펙 | 06 5절 |
| 경로 | `app/.../partner/**`, 같은 패키지의 테스트 |
| 끝났다는 것 | 06의 N1 ~ N9 통과 |

### LIST: 리스트 필터와 리스트 대기

| | |
| --- | --- |
| 작업 | 2-11, 2-12 |
| 스펙 | 06 1.1, 1.2 |
| 경로 | `app/.../catalog/**`, `app/.../listwait/**`(인터페이스 파일 제외), 같은 패키지의 테스트 |
| 끝났다는 것 | 06의 A9 ~ A16, W1 ~ W15 통과. 1단계 A1 ~ A8 통과 |

### DETAIL: 상세 API와 재조회 판단, 실행

| | |
| --- | --- |
| 작업 | 2-13, 2-14, 2-15 |
| 스펙 | 06 4절, 09 1 ~ 3절 |
| 경로 | `app/.../detail/**`(인터페이스 파일 제외), 같은 패키지의 테스트 |
| 끝났다는 것 | 06의 H1 ~ H8, 09의 해당 K 번호 통과 |

### LAB: 이상선, 사후 대조, 고객 경험 판정

| | |
| --- | --- |
| 작업 | 2-21, 2-22, 2-24 |
| 스펙 | 08의 2단계 부분 |
| 경로 | `lab/src/**`, `app/.../audit/**`(인터페이스 파일 제외), 같은 패키지의 테스트 |
| 끝났다는 것 | 08의 2단계 M 번호 통과 |

### K6: 부하 스크립트 확장

| | |
| --- | --- |
| 작업 | 2-23 |
| 스펙 | 08 3절 |
| 경로 | `load/**` |
| 끝났다는 것 | 스텁 서버 상대로 1분 실행. 상세에 머무는 시간과 주기 재호출, 객실 선택, 서버 간 조회, 필터 변경이 모두 요청에 나타남 |

## 2차

### ADPB: 방언 B 어댑터

| | |
| --- | --- |
| 작업 | 2-5 |
| 스펙 | 02의 2단계 부분, 03 8절 |
| 경로 | `app/.../adapter/b/**`, `app/.../adapter/registry/ProfileAdapterRegistry.kt`(방언 표에 한 줄), `app/src/test/.../adapter/**`, `deploy/suppliers/S2.yaml` |
| 끝났다는 것 | 02의 검증 세트(바뀐 C1 ~ C3 포함)와 BB1 ~ BB10 통과. 방언 A 검증 세트 통과. **`app.adapter..` 밖의 app 코드 변경 0줄**(G6) |
| 바뀌는 기존 테스트 | 02가 예고한 검증 세트 변경(요청 숙소 수 `min(2, batchSize)`, C1, C2, C3의 `overLimitIsBlocked`) |

### POLICY: 수집 정책, 마감 규칙, 워커 수

| | |
| --- | --- |
| 작업 | 2-8, 2-9, 그리고 07 10 ~ 11절(마감 규칙, 워커 수 자동) |
| 스펙 | 07 9 ~ 11절 |
| 경로 | `core/src/**/core/policy/**`(구현), `app/.../sync/**` 중 `demand`, `rate`를 뺀 곳, `app/src/main/resources/lua/sync_*.lua`, 같은 패키지의 테스트 |
| 끝났다는 것 | 07의 정책 예제 E1, E2와 Y14 ~ Y50 중 해당 번호 통과. 예산 식 복사본을 지우고 `BudgetReader`를 씀 |
| 바뀌는 기존 테스트 | `UniformSchedulerTest`의 "새 마감이 더 늦으면 이미 있는 마감을 그대로 둔다", "새 마감이 더 이르더라도 이미 있는 마감은 앞당기지 않는다"(07 10절의 마감 규칙) |

### DETAIL2: 재조회 합치기, 끼워 싣기, 클라이언트 상한

| | |
| --- | --- |
| 작업 | 2-16, 2-17, 2-18 |
| 스펙 | 09 4 ~ 6절 |
| 경로 | `app/.../detail/**` |
| 끝났다는 것 | 09의 나머지 K 번호 통과 |
| 주의 | DETAIL과 같은 패키지라 DETAIL이 머지된 뒤 시작한다 |

### CHECKOUT: 결제 실패 뒤 전체 재조회

| | |
| --- | --- |
| 작업 | 2-19 |
| 스펙 | 06 2.1 |
| 경로 | `app/.../checkout/**` |
| 끝났다는 것 | 06의 Q8 ~ Q13 통과. 1단계 Q1 ~ Q7 통과 |

## G2: 의존 규칙

| | |
| --- | --- |
| 작업 | 00의 R5(2단계로 고친 것), R7, R8을 테스트로 |
| 경로 | `app/src/test/kotlin/.../ArchitectureTest.kt` |
| 끝났다는 것 | 규칙마다 일부러 어겨 실패를 확인. `./gradlew build` 통과 |

## H2: 조립과 실험

| | |
| --- | --- |
| 작업 | 조립, 2-25 ~ 2-34 |
| 경로 | `app/.../config/**`, `deploy/**`, `scenarios/**`, `docs/results/**`, 통합 테스트 디렉터리 |
| 끝났다는 것 | 2단계 시나리오가 돌고, 결과 문서 `docs/results/stage-2.md` |
| 주의 | 1단계 H와 같다. 실험이 실패하면 고치기 전에 실패 결과를 먼저 남긴다 |
