# 작업 묶음

0단계와 1단계의 작업을 서로 겹치지 않는 묶음으로 나눈다. 묶음마다 고칠 수 있는 경로가 정해져 있어, 같은 시기의 묶음들은 동시에 진행해도 파일이 부딪히지 않는다.

작업 번호는 [plan.md](../plan.md)의 번호다. 묶음 안에서는 번호 순서대로 하고, 작업 하나가 커밋 하나다.

## 순서

```
묶음 0 (뼈대)  →  묶음 1 (계약)  →  ┌ A 시드와 mock 공급사 ┐
                                    │ B 방언 A 어댑터        │
                                    │ C 예산과 게이트웨이     │
                                    │ D 이벤트와 저장소       │  →  묶음 G (구조 규칙)  →  묶음 H (조립과 실험)
                                    │ E 리스트 API           │
                                    │ F 측정                 │
                                    │ S 수집 엔진            │
                                    └ Q 결제 확인            ┘
```

- 묶음 0과 1은 혼자서 차례로 한다. 끝나야 나머지가 시작된다.
- A ~ Q 여덟 묶음은 동시에 진행할 수 있다. 서로의 구현이 아니라 묶음 1이 선언한 인터페이스에만 기댄다.
- 여덟 묶음이 모두 합쳐진 뒤 G, 그다음 H를 혼자서 한다.

## 병렬 작업의 규칙

- 묶음마다 브랜치 `wp/<묶음 이름>`에서 작업한다. 예: `wp/c-budget`. 동시에 진행할 때는 묶음마다 작업 디렉터리를 따로 둔다. 브랜치를 푸시하고 PR을 여는 것까지가 묶음의 일이고, 확인과 병합은 오케스트레이터가 한다. 절차는 저장소 루트의 `CLAUDE.md`에 있다.
- **고칠 수 있는 경로 밖은 읽기만 한다.** 아래 "공용 파일"은 특히 그렇다.
- 다른 묶음의 구현이 필요하면 기다리지 말고 인터페이스의 가짜 구현을 자기 테스트 디렉터리에 만들어 쓴다. 가짜는 `src/test`에만 둔다.
- 스펙에 없는 것이 필요해지면 멈추고 보고한다. 인터페이스에 메서드를 더하는 것도 계약 변경이다.
- PR은 묶음 하나에 하나다. 경로가 겹치지 않으므로 합치는 순서는 상관없다. 충돌이 나면 누군가 경로 규칙을 어긴 것이니 합치지 말고 보고한다.
- 혼자 하는 묶음(0, 1, G, H)도 같은 방식으로 PR을 거친다.

## 공용 파일

| 파일 | 고칠 수 있는 묶음 |
| --- | --- |
| `settings.gradle.kts`, 모든 `build.gradle.kts`, `gradle/` | 0 |
| `app/src/main/resources/application.yml`, `mock-supplier/src/main/resources/application.yml` | 0 |
| `deploy/compose.yaml`, `deploy/suppliers/*.yaml` | 0 (H가 조립하며 고칠 수 있다) |
| `app/src/test/kotlin/.../support/**` | 0 |
| `core/src/main/**` 중 `core.model`, `core.supplier`, `core.event` | 1 |
| `app/src/main/**`의 인터페이스 선언 파일 (아래 묶음 1 참고) | 1 |
| `app/src/test/kotlin/.../ArchitectureTest.kt` | G |
| `app/src/main/kotlin/.../config/**` | 0이 만들고 H가 고친다 |
| `docs/**`, `CLAUDE.md` | 지시받은 경우에만 |

라이브러리가 더 필요하면 빌드 파일을 고치지 말고 보고한다. 묶음 0이 필요한 것을 미리 넣어 둔다.

## 묶음 0: 뼈대

| | |
| --- | --- |
| 작업 | 0-1 ~ 0-6 |
| 스펙 | 00 |
| 경로 | 저장소 루트의 빌드 파일, `gradle/`, 각 모듈의 `build.gradle.kts`와 빈 메인 클래스, 두 `application.yml`, `deploy/`, `app/src/test/.../support/`, `app/.../config/`, `.github/`, `README.md` |
| 넣어 둘 의존성 | Spring Web, Spring Data Redis, Spring Kafka, Actuator와 Micrometer Prometheus, Jackson Kotlin, JUnit 5, AssertJ, Testcontainers(Redis, Kafka), ArchUnit, `lab`용 YAML 파서와 Kafka 클라이언트 |
| 끝났다는 것 | `./gradlew build` 통과. `docker compose -f deploy/compose.yaml up`으로 Redis, Kafka, Prometheus가 뜸. Redis 왕복과 Kafka 발행·소비 테스트가 베이스 클래스로 통과. `deploy/suppliers/S1.yaml`이 03 문서의 예와 같음 |

0-7(가설 기록)은 저장소 주인이 직접 한다.

## 묶음 1: 계약

타입과 인터페이스를 선언만 한다. 구현은 넣지 않는다. 이 묶음이 끝나면 여덟 묶음이 서로를 기다리지 않고 컴파일된다.

| | |
| --- | --- |
| 작업 | 1-1, 1-13 |
| 스펙 | 01, 02, 그리고 04 ~ 08의 인터페이스 선언 부분 |
| 경로 | `core/src/**` 중 `core.model`, `core.supplier`, `core.event`. 아래 표의 인터페이스 파일 |
| 끝났다는 것 | 값 타입의 단위 테스트 통과(`StayQuery.key`와 `parse`의 왕복, 범위 검증, 이벤트와 관측의 변환). 아래 인터페이스가 모두 선언돼 있고 `./gradlew build` 통과 |

선언할 인터페이스와 자리:

| 인터페이스 | 파일의 패키지 | 구현하는 묶음 | 스펙 |
| --- | --- | --- | --- |
| `Catalog`, `SupplierIdMapping` | `core.model`, `core.supplier` | A | 01, 02 |
| `SupplierAdapter`와 딸린 타입 | `core.supplier` | B | 02 |
| `AdapterRegistry` | `app.adapter.registry` | B | 02 |
| `BudgetClient` | `app.budget` | C | 04 |
| `SupplierGateway`, `GatewayResult` | `app.gateway` | C | 04 |
| `ObservationPublisher` | `app.projector` | D | 05 |
| `PriceStore`, `PriceStoreWriter`와 딸린 타입 | `app.store` | D | 05 |
| `SeenStays` | `app.sync` | S | 07 |
| `AuditRecorder`와 기록 타입 | `app.audit` (타입은 `core.event`) | F | 08 |

## 묶음 A: 시드와 mock 공급사

| | |
| --- | --- |
| 작업 | 1-2 ~ 1-12 |
| 스펙 | 01의 카탈로그 계약, 03 전부 |
| 경로 | `core/src/**` 중 `core.seed`, `mock-supplier/src/**` |
| 기대는 것 | 묶음 1의 타입 |
| 끝났다는 것 | 같은 시드로 두 번 만든 카탈로그가 같음. 03 문서의 방언 A 형식대로 요청과 응답이 오감(서명, 400, 429, 503 포함). 고정 구간 제한기가 `permits`를 넘는 요청을 거부. 조회 순서를 바꿔도 같은 시드면 같은 변경 이력. 가격 확인의 고정이 유효 시간 동안 유지됨. 관리용 API 다섯 개와 지표 셋이 동작 |
| 주의 | `app`의 코드를 참조하지 않는다. 03 문서의 관리용 API에 `GET /admin/price-checks?sid=&from=&to=`(내준 가격 확인 응답의 기록)가 포함된다 |

## 묶음 B: 방언 A 어댑터

| | |
| --- | --- |
| 작업 | 1-14 ~ 1-17 |
| 스펙 | 02 전부, 03의 3절과 4절 |
| 경로 | `app/src/main/kotlin/.../adapter/**` (인터페이스 파일 제외), `app/src/test/kotlin/.../adapter/**` |
| 기대는 것 | 묶음 1의 타입. `SupplierIdMapping`은 테스트에서 가짜로 |
| 끝났다는 것 | 검증 묶음(`AdapterContractTest`)이 가짜 어댑터로 스스로 검증됨. 방언 A 어댑터가 C1 ~ C14를 통과(C4는 건너뜀). 프로필 파일에서 능력 선언을 읽음. 등록부가 프로필의 `dialect`로 어댑터를 만듦 |
| 주의 | `mock-supplier`를 띄우지 않는다. 03 문서의 형식대로 답하는 HTTP 스텁을 테스트 안에서 띄운다. 다시 시도하지 않는다. 예산을 알지 못한다 |

## 묶음 C: 예산과 게이트웨이

| | |
| --- | --- |
| 작업 | 1-19 ~ 1-22 |
| 스펙 | 04 전부 |
| 경로 | `app/src/main/kotlin/.../budget/**`, `.../gateway/**` (인터페이스 파일 제외), `app/src/main/resources/lua/budget_*.lua`, 같은 패키지의 테스트 |
| 기대는 것 | 묶음 1의 `SupplierAdapter`, `AdapterRegistry`(테스트에서 가짜로), 묶음 0의 Redis 테스트 베이스 |
| 끝났다는 것 | 04 문서의 B1 ~ B7, L1 ~ L4, G1 ~ G3 통과. 08 문서의 게이트웨이와 예산 지표가 올라감. 탐색 스레드 표시가 있을 때 `metasearchlayer_gateway_calls_on_browse_total`이 올라감 |
| 주의 | 시각은 Redis `TIME`만. 한도 적응과 격벽은 넣지 않는다(2단계, 3단계). 탐색 스레드 표시는 `app.gateway`에 `BrowseMarker`(ThreadLocal을 감싼 객체)로 두고 묶음 E가 쓴다. 이 객체의 선언은 묶음 1이 한다 |

## 묶음 D: 이벤트와 저장소

| | |
| --- | --- |
| 작업 | 1-24 ~ 1-26 |
| 스펙 | 05 전부 |
| 경로 | `app/src/main/kotlin/.../store/**`, `.../projector/**` (인터페이스 파일 제외), `app/src/main/resources/lua/store_*.lua`, 같은 패키지의 테스트 |
| 기대는 것 | 묶음 1의 타입과 변환 함수, 묶음 0의 Redis·Kafka 테스트 베이스 |
| 끝났다는 것 | 05 문서의 S1 ~ S6, P1 ~ P4 통과. 반영기 지표가 올라감 |
| 주의 | `PriceStoreWriter`의 구현은 `app.store`에 두고, 그것을 쓰는 것은 `app.projector`뿐이다. 발행기는 실패해도 예외를 던지지 않는다 |

## 묶음 E: 리스트 API

| | |
| --- | --- |
| 작업 | 1-28(리스트 부분), 1-29, 1-30 |
| 스펙 | 06의 1절과 3절 |
| 경로 | `app/src/main/kotlin/.../catalog/**`, 같은 패키지의 테스트 |
| 기대는 것 | `Catalog`, `PriceStore`, `SeenStays`, `AuditRecorder`, `BrowseMarker`. 테스트에서는 모두 가짜로 |
| 끝났다는 것 | 06 문서의 A1 ~ A8 통과. 리스트 지표 둘이 올라감. 요청 필터가 탐색 스레드 표시를 달고 뗌 |
| 주의 | 게이트웨이, 어댑터, 예산을 참조하지 않는다. 예외는 `BrowseMarker`뿐이다. `X-Debug-Option` 헤더가 있을 때만 옵션 ID를 응답에 더한다(08 문서 3절) |

## 묶음 Q: 결제 확인

| | |
| --- | --- |
| 작업 | 1-28(결제 부분), 1-34, 1-35 |
| 스펙 | 06의 2절 |
| 경로 | `app/src/main/kotlin/.../checkout/**`, 같은 패키지의 테스트 |
| 기대는 것 | `SupplierGateway`, `ObservationPublisher`, `AuditRecorder`. 테스트에서는 가짜로 |
| 끝났다는 것 | 06 문서의 Q1 ~ Q7 통과. 결제 확인 지표 둘이 올라감 |
| 주의 | 저장소의 값으로 `MATCH`를 답하는 경로가 없어야 한다. 1단계에서는 품절만 관측으로 발행한다 |

## 묶음 S: 수집 엔진

| | |
| --- | --- |
| 작업 | 1-31 ~ 1-33 |
| 스펙 | 07 전부 |
| 경로 | `app/src/main/kotlin/.../sync/**` (인터페이스 파일 제외), `app/src/main/resources/lua/sync_*.lua`, 같은 패키지의 테스트 |
| 기대는 것 | `SupplierGateway`, `ObservationPublisher`, `PriceStore`, `Catalog`. 테스트에서는 가짜로. 묶음 0의 Redis 테스트 베이스 |
| 끝났다는 것 | 07 문서의 Y1 ~ Y11 통과. 수집 지표 둘이 올라감 |
| 주의 | 저장소에 직접 쓰지 않는다. 일정의 상태는 Redis에만 둔다. `metasearchlayer.sync.enabled=false`면 아무것도 돌지 않는다 |

## 묶음 F: 측정

| | |
| --- | --- |
| 작업 | 1-36 ~ 1-41 |
| 스펙 | 08 전부, 03의 6절과 7절 |
| 경로 | `lab/src/**`, `load/**`, `scenarios/**`, `app/src/main/kotlin/.../audit/**` (인터페이스 파일 제외), 같은 패키지의 테스트 |
| 기대는 것 | 묶음 1의 기록 타입. `mock-supplier`와 `app`은 HTTP와 Kafka로만 다룬다. 사후 대조의 테스트에서는 관리용 API를 스텁으로 |
| 끝났다는 것 | 08 문서의 M1 ~ M9 통과. `load/browse.js`가 스텁 서버를 상대로 1분 돌아감. `lab run`의 2 ~ 9단계가 각각 따로 불러 볼 수 있는 함수로 나뉘어 있음 |
| 주의 | 실제 `lab run`의 끝에서 끝까지 실행은 묶음 H에서 한다. `scenarios/relaxed.yaml`을 08 문서의 예대로 만든다 |

## 묶음 G: 구조 규칙

| | |
| --- | --- |
| 작업 | 1-18, 1-23, 1-27 |
| 스펙 | 00의 의존 규칙 R1 ~ R6 |
| 경로 | `app/src/test/kotlin/.../ArchitectureTest.kt` |
| 끝났다는 것 | 규칙 여섯 개가 테스트로 있고 통과. 규칙마다 일부러 어기는 코드를 잠깐 넣어 실패하는 것을 확인(그 코드는 커밋하지 않음) |

## 묶음 H: 조립과 실험

| | |
| --- | --- |
| 작업 | 조립, 그리고 1-42 ~ 1-48 |
| 스펙 | 전부 |
| 경로 | `app/.../config/**`, `deploy/**`, `scenarios/**`, `docs/results/**`, 각 모듈의 통합 테스트 디렉터리 |
| 조립에서 할 일 | 실제 구현들을 Spring 설정으로 잇기. `mock-supplier`와 `app`의 이미지 빌드와 Compose 등록. `app`과 실제 `mock-supplier`를 붙인 통합 테스트: 방언 A 어댑터의 검증 묶음을 실제 mock으로 한 번 더, 그리고 "수집 → 발행 → 반영 → 리스트에 나타남 → 결제 확인"의 한 줄 흐름 |
| 끝났다는 것 | `lab run scenarios/relaxed.yaml`이 0으로 끝남. 그 뒤 1-43 ~ 1-48 |
| 주의 | 조립하다 묶음들의 구현이 서로 안 맞으면 고치지 말고, 어느 스펙 문장과 어느 구현이 어긋나는지 보고한다. 실험이 실패하면 고치기 전에 실패 결과를 먼저 남긴다 |

## 묶음에 작업을 맡길 때 줄 것

1. 묶음 이름과 작업 번호
2. 읽을 스펙 문서의 번호
3. 고칠 수 있는 경로
4. 끝났다는 것의 목록
5. "막히면 고치지 말고 보고" 한 줄

이 다섯 가지와 `CLAUDE.md`만으로 시작할 수 있어야 한다. 그 이상의 배경 설명이 필요하다면 스펙이 모자란 것이다.
