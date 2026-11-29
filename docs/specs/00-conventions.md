# 00. 공통 규칙

범위: 0단계 ~ 2단계. 2단계에서 더한 것은 패키지 `app.listwait`, `app.detail`, `app.partner`와 의존 규칙 R5(고침), R7, R8이다. 3단계 이후에 필요한 규칙은 그 단계를 시작할 때 이 문서에 더한다.

## 모듈

| 모듈 | 성격 | 의존해도 되는 것 |
| --- | --- | --- |
| `core` | 순수 Kotlin. Spring, Redis, Kafka, HTTP에 의존하지 않는다 | Kotlin 표준 라이브러리, `java.time` |
| `mock-supplier` | Spring Boot 앱. 가상 공급사 | `core` |
| `app` | Spring Boot 앱. 서비스 본체 | `core` |
| `lab` | Kotlin 명령줄 프로그램. 실험 실행과 사후 대조 | `core` |
| `load/` | k6 스크립트 (JavaScript). Gradle 모듈이 아니다 | - |
| `deploy/` | Compose 파일과 설정 | - |
| `scenarios/` | 실험 설정 YAML | - |
| `demo/` | 데모 화면 정적 파일(HTML, JS)과 결과 목록 스크립트. Gradle 모듈이 아니다. 공개 API만 부른다(5단계, `docs/demo-design.md`) | - |

`app`과 `mock-supplier`는 서로 의존하지 않는다. 둘은 HTTP로만 만난다. `lab`은 `app`과 `mock-supplier`의 코드에 의존하지 않고 HTTP, Kafka, 명령 실행으로만 다룬다.

## 패키지

루트 패키지는 `io.github.pkdgood.metasearchlayer`다.

| 패키지 | 내용 | 스펙 |
| --- | --- | --- |
| `core.model` | 식별자, 조합, 관측, 예산 등급 | 01 |
| `core.supplier` | 어댑터 계약, 능력 선언, 결과 타입 | 02 |
| `core.event` | 가격 관측 이벤트, 대조용 기록 | 05, 08 |
| `core.seed` | 시드 카탈로그와 가격·재고 생성 | 03 |
| `core.policy` | 수집 정책 다섯 가지의 갱신 빈도 계산. `app.sync`와 `lab`이 함께 쓴다 (2단계) | 07 |
| `mocksupplier.engine` | 가격·재고 엔진, 변경, 정답 이력 | 03 |
| `mocksupplier.dialect.a` | 방언 A의 HTTP | 03 |
| `mocksupplier.dialect.b` | 방언 B의 HTTP (2단계) | 03 |
| `mocksupplier.admin` | 혼란 주입, 정답 조회, 지표 | 03 |
| `app.adapter.a` | 방언 A 어댑터 | 02, 03 |
| `app.adapter.b` | 방언 B 어댑터 (2단계) | 02, 03 |
| `app.adapter.registry` | 어댑터 등록과 조회 | 02 |
| `app.gateway` | 예산 확인, 어댑터 호출, 결과 보고 | 04 |
| `app.budget` | Lua 스크립트, 임대 클라이언트 | 04 |
| `app.store` | 가격 저장소 읽기와 쓰기 | 05 |
| `app.projector` | 이벤트 소비와 저장소 반영 | 05 |
| `app.catalog` | 리스트 API, 필터 | 06 |
| `app.listwait` | 리스트 대기: 빈 첫 페이지를 채우는 `LIST_WAIT` 호출과 반영 대기 (2단계) | 06 |
| `app.detail` | 상세 API, 상세 재조회, 결제 실패 뒤 전체 재조회 (2단계) | 06, 09 |
| `app.partner` | 서버 간 조회 API (2단계) | 06 |
| `app.checkout` | 결제 확인 API | 06 |
| `app.sync` | 갱신 일정, 묶음 채우기, 워커. 2단계에 수요 신호와 변경 빈도 추정 소비자 | 05, 07 |
| `app.audit` | 대조용 기록 발행 | 08 |
| `app.config` | 공통 설정, 직렬화, 시계 | 이 문서 |
| `lab.run` | 설정 해석, 기동, 부하, 수집 | 08 |
| `lab.audit` | 사후 대조, 견줄 기준 계산, 판정 | 08 |

## 의존 규칙

구조 규칙 테스트(ArchUnit)로 강제한다. 테스트는 `app/src/test/kotlin/.../ArchitectureTest.kt` 하나에 모은다. 이 파일은 작업 묶음 G만 고친다.

| # | 규칙 |
| --- | --- |
| R1 | 공급사로 나가는 HTTP 클라이언트는 `app.adapter..`에서만 쓴다 |
| R2 | `app.adapter.<방언>` 패키지를 참조할 수 있는 것은 `app.adapter.registry`뿐이다 |
| R3 | `SupplierAdapter`의 공급사를 부르는 메서드(`fetchRates`, `priceCheck`)를 부르는 것은 `app.gateway`뿐이다. 능력 선언(`capabilities`)을 읽는 것은 공급사로 나가지 않으므로 막지 않는다(예산은 능력 선언에서 한도를 읽는다, 04 문서 1절). 어댑터 구현이 자기 메서드를 안에서 부르는 것도 막지 않는다 |
| R4 | 가격 저장소에 쓰는 클래스(`PriceStoreWriter`)를 참조하는 것은 `app.projector`뿐이다. 예외는 인터페이스와 그 구현을 두는 `app.store` 자신이다 |
| R5 | `app.catalog`는 `app.gateway`, `app.adapter..`, `app.budget`, `app.detail`, `app.partner`를 참조하지 않는다. 예외는 `app.gateway.BrowseMarker`로, 공급사를 부르는 기능이 없는 탐색 스레드 표시라서 리스트 API의 요청 필터가 쓴다(04 문서 5절, 06 문서 1절). `app.listwait`에서 참조할 수 있는 것은 `ListWait`, `ListWaitOutcome`, `ListFilter`뿐이다(06 문서 1.2) |
| R6 | `core`는 Spring, Redis, Kafka, HTTP 라이브러리를 참조하지 않는다 |
| R7 | `app.partner`는 `app.gateway`, `app.adapter..`, `app.budget`, `app.listwait`, `app.detail`을 참조하지 않는다. 예외는 `app.gateway.BrowseMarker`다(06 문서 5절) |
| R8 | `SupplierGateway`의 공급사를 부르는 메서드(`fetchRates`, `priceCheck`)를 부르는 것은 `app.sync`, `app.checkout`, `app.detail`, `app.listwait`뿐이다. 넷은 예산 등급 넷(`BACKGROUND`, `CHECKOUT`, `DETAIL`, `LIST_WAIT`)의 쓰는 곳이다. 능력 선언(`capabilities`)을 읽는 것은 막지 않는다 |

R5는 1단계에서 "`app.catalog`는 게이트웨이, 어댑터, 예산을 참조하지 않는다"였다. 2단계에서 리스트가 공급사 호출을 일으키는 경로(리스트 대기)가 생기므로 이렇게 고친다.

**리스트 대기와 불변식 I1.** I1은 "리스트와 서버 간 조회는 공급사를 부르지 않는다"이고 FR-1도 같다. 리스트 대기(작업 2-12, FR-5)는 첫 페이지가 빈 조합(대개 처음 보는 조합)에서 리스트 요청이 공급사 호출을 일으키게 한다. 둘을 함께 지키는 방법은 다음 넷이고, 자세한 것은 06 문서 1.2에 있다.

| 무엇으로 | 어떻게 |
| --- | --- |
| 별도 패키지 | 호출은 `app.listwait`이 한다. `app.catalog`는 여전히 게이트웨이를 참조하지 않고(R5), `ListWait` 인터페이스만 부른다. 게이트웨이를 부를 수 있는 패키지는 R8의 넷뿐이다 |
| 별도 스레드 | `app.listwait`은 자기 실행기에서 게이트웨이를 부른다. 리스트 요청 스레드에서는 게이트웨이가 불리지 않으므로 실행 중 확인(`metasearchlayer_gateway_calls_on_browse_total = 0`, 08 문서 2절)이 그대로 성립한다 |
| 예산 등급 | 호출은 `LIST_WAIT` 등급으로만 나간다(04 문서). 그 몫이 리스트가 일으킬 수 있는 호출의 상한이라, 리스트 트래픽이 늘어도 호출은 몫을 넘지 않는다(G1). 몫이 없으면 기다리지 않는다 |
| 상한 | 기다림은 `metasearchlayer.listwait.wait-cap-ms`까지다. 채우기는 (지역, 조합)마다 한 번이고 실패하면 일정 시간 다시 하지 않는다. 리스트가 응답하는 값은 늘 저장소에서 읽는다 |

`app.partner`(서버 간 조회)는 이 경로도 타지 않는다(R7). 서버 간 조회가 일으키는 공급사 호출은 0이다(T3).

## 기술 선택

- 버전은 작업 0-2를 하는 날 기준으로 고르고 `gradle/libs.versions.toml`과 `deploy/compose.yaml`에 정확한 번호로 고정한다. 범위나 `latest`를 쓰지 않는다. 고른 뒤에는 이유 없이 올리지 않는다.
- 고르는 규칙:
  - Java는 가장 최신의 LTS.
  - LTS라는 구분이 없는 것(Spring Boot, Kotlin, Gradle, Kafka, Redis, 라이브러리)은 지원 중인 가장 최신 줄 가운데 패치가 한 번 이상 나온 것. 막 나온 `x.y.0`은 고르지 않는다.
  - Kotlin과 Gradle은 고른 Spring Boot와 Java를 공식적으로 지원하는 버전이어야 한다.
  - 번호는 각 프로젝트의 공식 릴리스 페이지에서 확인한다. 기억이나 모음 사이트의 값으로 적지 않는다.
- 2026-11-29에 조사한 후보는 아래와 같다. 모음 사이트 기준이라 서로 어긋나는 값이 있었고, 0-2에서 공식 페이지로 다시 확인한다.

| 대상 | 후보 | 근거 |
| --- | --- | --- |
| Java | 25 | 가장 최신 LTS. 다음 LTS는 29(2027년 9월 예정) |
| Spring Boot | 4.1.x의 최신 패치 | 4.2.0은 2026-11-19에 나온 첫 판이라 제외. 3.x는 공개 지원이 끝남 |
| Kotlin | 2.4.x의 최신 패치 | Java 25를 지원(2.3.0부터). Spring Boot 4.1은 Kotlin 2.2 이상을 요구하고 2.3.x를 관리하므로, `kotlin.version`을 덮어써 2.4.x로 올린다 |
| Gradle | 9.x의 최신 | Java 25는 9.1.0부터 지원 |
| Kafka | 4.3.x의 최신 패치 | 4.4.0은 2026-10에 나온 첫 판이라 제외 |
| Redis | 8.x 중 패치가 나온 가장 최신 줄 | 8.12.0은 2026-11-22에 나온 첫 판이라 제외 |

- Spring Boot는 3에서 4로 넘어오며 바뀐 것이 있다. 설정 이름, 스타터 구성, 직렬화 라이브러리의 기본 버전은 기억에 기대지 말고 4.1의 공식 문서를 보고 쓴다.
- Redis 클라이언트는 Lettuce(Spring Data Redis), Kafka는 Spring for Apache Kafka.
- 공급사 호출은 JDK `HttpClient`. 타임아웃은 호출마다 명시한다.
- 직렬화는 Jackson + Kotlin 모듈. 날짜는 ISO-8601 문자열, 시각은 epoch 밀리초 정수.
- 금액은 통화 최소 단위의 `Long`이다. 부동소수점을 쓰지 않는다.
- 시간은 `java.time.Clock`을 주입받아 쓴다. `Instant.now()`를 직접 부르지 않는다. 예산 계산만 Redis 서버 시각을 쓴다.

## 설정

- `app/src/main/resources/application.yml`은 작업 묶음 0만 고친다. 패키지별 설정은 `@ConfigurationProperties` 클래스와 그 패키지의 기본값으로 두고, 접두사는 `metasearchlayer.<패키지>`다. 예: `metasearchlayer.budget.lease-ttl-ms`.
- 공급사 프로필은 `deploy/suppliers/*.yaml`에 둔다. 형식은 03 문서.
- 비밀 값은 저장소에 넣지 않는다. mock 공급사의 키는 `deploy/suppliers/*.yaml`의 시험용 값이다.

## 테스트

- JUnit 5, AssertJ. 테스트 이름은 한글 문장으로 상황과 기대를 적는다. 예: `` `한도를 넘는 요청은 거부한다`() ``
- 구조는 준비, 실행, 확인 순서.
- Redis나 Kafka가 필요한 테스트는 `app/src/test/kotlin/.../support/`의 공용 베이스 클래스(0-6 작업)를 상속한다. 컨테이너를 직접 띄우지 않는다.
- mock 공급사가 필요한 `app` 테스트는 `mock-supplier`를 띄우지 않고, 03 문서의 형식대로 응답하는 HTTP 스텁을 쓴다. 실제 `mock-supplier`와 붙이는 것은 작업 묶음 H의 통합 테스트에서 한다.
- 시간에 기대는 테스트는 고정 시계를 주입한다. `Thread.sleep`으로 기다리지 않는다. Redis 시각에 기대는 예산 테스트만 예외로, 짧은 실제 대기를 허용한다.
- 무작위는 시드를 고정한다.
- 몇 분씩 걸리는 테스트에는 `@Tag("slow")`를 붙인다. 평소 `./gradlew build`에서는 빠지고 `-PincludeSlow`를 줄 때만 돈다. CI는 `main`에 머지된 뒤와, 그 테스트가 지키는 코드(지금은 예산: `/budget/`, `lua/budget_`)를 바꾼 PR에서 돌린다. 그 코드를 바꾸는 작업은 완료 전에 `./gradlew build -PincludeSlow`를 돌린다.

## 커밋

- 메시지 첫 줄: `<종류>(<범위>): <한 일>`. 종류는 `feat`, `fix`, `test`, `docs`, `chore`, `refactor`. 범위는 패키지나 모듈 이름.
- 본문 마지막에 `Task: <작업 번호>`를 적는다. 예: `Task: 1-19`
- 예:

```
feat(budget): rate 종류 예산의 acquire 스크립트 추가

토큰 버킷을 Redis 서버 시각으로 채우고, BACKGROUND 등급은
결제 최소치를 남기고만 받는다.

Task: 1-19
```

## 지표 이름

Prometheus 지표는 `metasearchlayer_`로 시작한다. 이름과 라벨은 08 문서에 모아 둔다. 새 지표가 필요하면 08 문서에 먼저 더한다.

## 로그

- 요청마다 한 줄씩 찍지 않는다. 상태가 바뀔 때(차단 감지, 실효 한도 변경, 담당 인계)와 실패만 찍는다.
- 형식은 `[<패키지>] <사건>: key=value ...`
