# 10. 3단계 핵심: 앱 여러 대, 격벽, 장애 격리

범위는 [plan.md](../plan.md)의 우선 경로 P2뿐이다: 3-1(Compose 레플리카와 nginx, `lab`의 `replicas`), 3-3(L1: 앱 1대와 3대), 3-7(공급사별 격벽), 3-11(`lab` 판정 I3), 3-12의 F1과 F2. 장애는 mock의 기존 설정(`outage`, `latencyMultiplier`)으로 넣는다.

범위 밖: 앱 6대, Toxiproxy(3-2), 임대 불변식 무작위 시험(3-4), 방언 C(3-8 ~ 3-10), F3, 인스턴스 간 결제 확인 합치기(3-14). 결과 문서에는 "재지 않음"으로 남긴다.

이 문서는 다른 명세(04, 07, 08)의 절을 바꾸는 규칙을 담는다. 그 절을 고치는 것은 각 WP PR의 첫 커밋이다(8절).

## 1. 목적

| 무엇 | 왜 |
| --- | --- |
| 앱을 여러 대 띄워 실험한다 | I2의 "서버 대수에 상관없이"(설계 1.3)를 재려면 앱이 여러 대여야 한다 |
| L1: 앱 1대와 3대에서 한도 초과 0 | I2를 대수별로 판정하고 예산 이용률을 보고한다(설계 3.14) |
| 공급사별 격벽 | 설계 3.6의 "그 공급사의 격벽 안에서 어댑터 호출". 한 공급사가 느려도 다른 공급사 호출이 밀리지 않게 한다 |
| I3 판정과 F1, F2 | I3 "한 공급사의 장애는 그 공급사만 파는 상품에 영향"(설계 1.3)을 `lab`이 자동으로 판정한다 |

## 2. 지금 코드의 상태 (확인한 것)

명세를 쓰기 전에 코드에서 확인한 것이다. 위치는 저장소 루트 기준이고 `…/app`은 `app/src/main/kotlin/io/github/pkdgood/metasearchlayer/app`이다.

### 2.1 앱 여러 대에서 이미 맞는 것

| 대상 | 코드 | 여러 대에서 |
| --- | --- | --- |
| 일정 계산 담당 `scorer:{<sid>}` | `…/app/sync/UniformScheduler.kt` 61 ~ 76행(`setIfAbsent(key, instanceId, 10초)`, 아니면 `lua/sync_renew.lua`로 내 것일 때만 `PEXPIRE`). `instanceId`는 인스턴스마다 `UUID` | 맞다. 공급사마다 한 인스턴스만 계산한다. 남은 틈은 07 문서 13절의 "계산 한 번이 10초보다 길면 둘이 겹칠 수 있음"이고 P2에서는 재기만 한다(3.3) |
| 예산 버킷 | `budget:{<sid>}` 해시 하나를 `budget_acquire.lua`가 Redis `TIME`으로 원자적으로 고친다(04 문서 3.1) | 맞다. 토큰은 내줄 때 버킷에서 빠지고 돌아오지 않는다 |
| `BACKGROUND` 임대 | `…/app/budget/LeasingBudgetClient.kt` 109 ~ 140행. 임대는 인스턴스 메모리에만 있고, 남은 토큰은 만료(2초, `windowAligned`면 Redis 시각 기준 구간 경계)에 버린다 | 맞다. 인스턴스가 몇이든 받은 토큰의 합은 버킷이 내준 양을 넘지 않는다. 설계 3.6의 `lease:{<sid>}:<instanceId>` 키는 구현에 없다. 임대를 Redis에 적을 일이 없어 필요 없다 |
| 리스트 대기, 상세 재조회 합치기 | `…/app/listwait/RedisListWait.kt` 104 ~ 107행, `…/app/detail/FlightStore.kt` 64행. 둘 다 `SET NX` 키 | 맞다 |
| 관측 반영, 변경 빈도 추정 | 소비자 그룹 `store-projector`, `rate-estimator`, 토픽 파티션 6(`…/app/projector/ProjectorConfig.kt` 26행) | 맞다. 인스턴스끼리 파티션을 나눈다 |
| mock의 한도 판정 | mock 쪽 창 계수(`mocksupplier_window_requests_max`)와 `rate_limited`로 판정(08 문서 6절 I2) | 앱 대수와 무관하게 공급사 쪽에서 센다 |

### 2.2 여러 대에서 고칠 것

| 대상 | 코드 | 문제 | 고칠 규칙 |
| --- | --- | --- | --- |
| 일정 게이지 | `UniformScheduler.kt` 89 ~ 93행. `metasearchlayer_sync_targets`, `metasearchlayer_sync_observation_rate`는 담당일 때만 만들어지고 값을 둔다 | 담당이 다른 인스턴스로 옮겨 가면 예전 인스턴스의 게이지가 마지막 값으로 남는다. `lab`의 `avg by (sid)`, `max by (sid)`(`lab/.../run/Prometheus.kt` 144 ~ 145행)가 낡은 값을 섞는다 | 3.3 |
| 담당이 몇인지 보이지 않음 | 담당을 잡았을 때 로그만 남긴다(72행) | L1에서 "공급사마다 담당 하나"를 확인할 수 없다 | 3.3의 `metasearchlayer_sync_scorer_held` |
| 앱의 호스트 포트 | `deploy/compose.yaml`의 `app.ports: "8080:8080"` | 레플리카가 둘 이상이면 호스트 포트가 부딪힌다 | 3.1 |
| Prometheus 스크랩 | `deploy/prometheus/prometheus.yml`의 `static_configs: app:8080` | Docker DNS가 레플리카 하나만 골라 준다. 인스턴스별로 긁지 못한다 | 3.2 |
| 저장소 메모리 조회 | `Prometheus.kt` 89행 `max_over_time(metasearchlayer_store_memory_bytes…)`에 집계가 없음 | 인스턴스마다 시리즈가 나와 `firstOrNull`이 아무것이나 고른다 | 3.2 |

인스턴스별로 정해 그대로 두는 것: 워커 수 `W`(`…/app/sync/WorkerSizer.kt`, 07 문서 11절)는 인스턴스마다 구해 대수만큼 늘어난다. 넘치는 워커는 `NoBudget`을 받고 500ms 쉬므로(`…/app/sync/CellFetcher.kt` 52행) 한도는 지켜진다. 인스턴스마다 1초 분량을 임대하므로(`want = ceil(ratePerSec)`) 쓰지 못하고 버려지는 임대가 늘어 예산 이용률이 떨어질 수 있다. L1에서 이용률로 재고(5.2), 떨어지면 후속에서 다룬다.

### 2.3 격벽이 지금 없는 곳

| 대상 | 코드 | 지금 |
| --- | --- | --- |
| 게이트웨이 | `…/app/gateway/DefaultSupplierGateway.kt` 38 ~ 53행 | 부른 스레드에서 예산 확인과 어댑터 호출을 바로 한다. 클래스 주석에 "격벽은 하지 않는다(3단계)" |
| 공급사 HTTP 연결 | `…/app/adapter/a/DialectAAdapter.kt` 57행, `…/app/adapter/b/DialectBAdapter.kt` 57행의 `HttpClient.newHttpClient()`. `…/app/adapter/registry/ProfileAdapterRegistry.kt` 28행이 프로필마다 어댑터를 하나씩 만든다 | **이미 나뉘어 있다.** JDK `HttpClient`는 인스턴스마다 연결 풀과 실행기를 따로 가진다. 공급사 둘이 같은 mock 주소를 써도 연결은 섞이지 않는다 |
| 부르는 쪽 스레드 | 수집 워커 루프는 공급사마다 따로 돈다(`…/app/sync/SyncEngine.kt` 34 ~ 40행). 상세 재조회 실행기(`…/app/detail/DetailConfig.kt` 26행, 32개)와 리스트 대기 실행기(`RedisListWait.kt` 63행, 8개), 결제 확인(Tomcat 요청 스레드)은 공급사 사이에 함께 쓴다 | 느린 공급사의 호출이 끝날 때까지 함께 쓰는 스레드를 잡는다. 호출마다 시한(기본 5초)이 있어 끝은 있다 |
| 호출 시한 | 부르는 쪽이 `RateRequest.timeout`, `PriceCheckRequest.timeout`에 넣는다. 수집은 `metasearchlayer.gateway.timeout-ms`(기본 5000, `…/app/sync/SyncConfig.kt` 41행), 상세 `detail.fetch-timeout-ms`, 리스트 대기 `listwait.fetch-timeout-ms`, 결제 `checkout.timeout-ms`(모두 기본 5000) | JDK `HttpClient`의 요청 시한은 응답 머리까지만 잰다. 본문을 천천히 보내는 공급사에는 부르는 쪽이 시한을 넘겨 묶일 수 있다 |
| 호출 시간 지표 | 없음. `metasearchlayer_gateway_calls_total`은 횟수만 | 3-7의 "다른 공급사 호출 시간 유지"를 잴 수 없다 |

## 3. 인터페이스와 설정

### 3.1 Compose: 레플리카와 nginx (3-1)

- `app` 서비스에서 `ports`를 뺀다. 컨테이너끼리는 `app:8080`으로 만난다.
- 새 서비스 `app-lb`: 이미지 `nginx:1.30.8-alpine`(데모와 같은 고정 태그), `ports: "8080:80"`, `depends_on: app: { condition: service_healthy }`, 설정 `deploy/nginx/app-lb.conf`를 읽기 전용으로 마운트한다.
- `app`의 환경에 `JAVA_OPTS: ${APP_JAVA_OPTS:--Xms256m -Xmx768m}`를 더한다(진입점 `deploy/entrypoint.sh`가 `$JAVA_OPTS`를 이미 쓴다). 기본값을 비워 두면 빈 문자열이 `app.Dockerfile`의 `ENV JAVA_OPTS`를 덮어써 앱 1대 실행의 힙 상한이 사라지므로, 그 값을 기본으로 둔다.
- 레플리카 수는 Compose 파일에 적지 않고 `lab`이 `docker compose up --scale app=<replicas>`로 준다.

`deploy/nginx/app-lb.conf`:

```nginx
upstream app {
    server app:8080;        # 기동할 때 Docker DNS가 돌려준 레플리카 주소 모두로 돌아가며 보낸다
    keepalive 64;
}
server {
    listen 80;
    location / {
        proxy_pass http://app;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host $host;
        proxy_read_timeout 30s;   # 결제 확인 시한(5초)보다 넉넉히
    }
}
```

- 분배는 nginx 기본(라운드 로빈)이다. 사용자를 한 인스턴스에 붙이지 않는다. 앱의 상태는 Redis와 Kafka에 있으므로 어느 인스턴스로 가도 같아야 하고, 붙이지 않아야 그것이 시험된다.
- nginx는 기동할 때 `app`을 한 번 풀어 둔다. 실험 중에 앱 컨테이너를 다시 만드는 시나리오(L2)는 범위 밖이다.
- `lab`이 부하를 거는 주소는 그대로 `http://localhost:8080`이고, 이제 `app-lb`다. 레플리카가 1이어도 같은 경로를 탄다(1대와 3대의 경로를 같게).

### 3.2 지표 수집: 인스턴스별 스크랩

`deploy/prometheus/prometheus.yml`의 `app` 작업을 DNS 발견으로 바꾼다.

```yaml
  - job_name: app
    metrics_path: /actuator/prometheus
    dns_sd_configs:
      - names: [app]
        type: A
        port: 8080
        refresh_interval: 5s
```

- 레플리카마다 시리즈가 따로 생기고 `instance` 라벨(컨테이너 주소)로 갈린다. nginx를 거치지 않는다.
- `lab`의 조회 규칙: 앱 지표는 늘 집계해서 읽는다. 카운터와 히스토그램은 지금처럼 `sum`(`sum by (le)` 포함), 게이지는 아래 표대로. 집계 없이 읽는 조회를 두지 않는다.

| 게이지 | 읽는 식 |
| --- | --- |
| `metasearchlayer_store_memory_bytes` | `max(max_over_time(…[run]))`. 인스턴스마다 같은 Redis를 읽으므로 가장 큰 값 |
| `metasearchlayer_sync_targets`, `metasearchlayer_sync_observation_rate` | 지금 식 그대로(`max by (sid)`, `avg by (sid)`). 3.3의 규칙으로 담당이 아닌 인스턴스에는 시리즈가 없다 |
| `metasearchlayer_sync_scorer_held` | 3.3 |

### 3.3 담당 게이지 (3-1의 앱 쪽, WP 3A)

새 지표(08 문서 2절에 더한다):

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_sync_scorer_held` | gauge | `sid` | 이 인스턴스가 그 공급사의 `scorer`를 지금 잡고 있으면 1, 아니면 0. 모든 인스턴스가 기동 때 공급사마다 0으로 만든다 |

규칙(`UniformScheduler.runOnce`):

- 매 주기 `holdsScorer`의 결과를 게이지에 쓴다.
- 직전 주기에 담당이었는데 이번에 아니면, 이 인스턴스의 `metasearchlayer_sync_targets{sid}`, `metasearchlayer_sync_observation_rate{sid}`를 레지스트리에서 지운다(`MeterRegistry.remove`). 낡은 값이 남지 않게 한다. 로그 `[sync] 일정 계산 담당 놓침: sid= instance=`를 남긴다.
- 일정 계산 한 번의 시간을 재서 `scorer` TTL(10초)의 절반을 넘으면 경고 로그 `[sync] 일정 계산이 김: sid= ms=`를 남긴다.
- 계산하는 동안 TTL의 1/3마다 임대를 늘리고, 늘리지 못하면 다음 조합을 쓰기 전에 멈추고 담당 놓침으로 처리한다(07 문서 3절). L1 앱 3대 실행(`l1-replicas-20261129-192544`)에서 S1 계산이 8 ~ 19초 걸려 키가 계산 중에 풀렸고, 다른 인스턴스가 키를 잡아 계산이 실제로 겹쳤다(`scorerHolders.max` 2). 그래서 연장을 넣었다.

`lab`이 읽는 것(5.2의 `scorerHolders`): 공급사마다 `max_over_time((sum by (sid) (metasearchlayer_sync_scorer_held))[<run>s:5s])`와 수집 시점의 `sum by (sid) (metasearchlayer_sync_scorer_held)`.

### 3.4 `lab`의 `replicas` (3-1)

실험 설정에 더하는 필드(08 문서 4절):

| 필드 | 기본 | 넘기는 곳 | 검증 (어기면 종료 코드 2) |
| --- | --- | --- | --- |
| `replicas` | 1 | `docker compose up --scale app=<값>` | 1 이상의 정수 |

`lab run`의 단계(08 문서 5절)에서 바뀌는 것:

| 단계 | 바뀌는 것 |
| --- | --- |
| 2 | `compose up -d --build --scale app=<replicas> redis kafka prometheus mock-supplier app app-lb`. `replicas`가 2 이상이면 환경 변수 `APP_JAVA_OPTS=-Xmx1g`를 넘긴다(로컬 Docker 8GB에 앱 셋, mock 3GB, Kafka, Redis가 들어가야 한다). 1이면 넘기지 않아 2단계와 같다 |
| 3 | 지금의 건강 확인(앱 주소와 mock의 `/actuator/health`)에, `replicas`가 2 이상일 때만 하나를 더한다: Prometheus의 `count(up{job="app"} == 1)`이 `replicas`와 같다. 1이면 앱 주소 확인으로 충분하다(2단계와 같다). 최대 2분은 그대로 |
| 8 | `summary.json`에 5.2의 값을 더한다 |
| 결과 디렉터리 | `environment.json`에 `replicas`와 `APP_JAVA_OPTS` 값을 적는다 |

`lab sweep … --param replicas --values 1,3`이 돌아야 한다(스윕은 최상위 키도 바꾼다, `lab/.../run/Sweep.kt` 72 ~ 96행).

### 3.5 공급사별 격벽 (3-7, WP 3A)

**규칙.** 게이트웨이가 공급사마다 실행기 하나를 갖고, 어댑터 호출은 그 실행기의 스레드에서만 한다. 부르는 스레드는 시한까지만 기다린다.

| 설정 (`metasearchlayer.gateway.bulkhead.*`) | 기본 | 뜻 |
| --- | --- | --- |
| `threads` | 64 | 공급사 하나에 이 인스턴스가 동시에 낼 수 있는 호출 수. 실행기의 스레드 수 |
| `threads-by-supplier.<sid>` | 없음 | 공급사별 덮어쓰기 |
| `grace-ms` | 500 | 부르는 쪽이 `request.timeout`에 더해 기다리는 여유 |

- 기본 64의 근거: 수집 워커의 상한 `workers-max`(07 문서 11절)와 같다. 평소 수집이 혼자 실행기를 채우지 않는다. 평소 동시 호출은 `한도 × 호출 시간`이다(S1: 초당 9.83 × 0.58초 ≈ 6).
- 1 미만이면 기동 때 거부한다. `grace-ms`가 음수면 거부한다.

실행기: 등록된 공급사(`AdapterRegistry.supplierIds()`)마다 `ThreadPoolExecutor(threads, threads, 60초, SynchronousQueue, AbortPolicy)`, `allowCoreThreadTimeOut(true)`, 데몬 스레드 이름 `gateway-<sid>-<n>`. 대기열이 없으므로 스레드가 다 차면 곧바로 거절된다.

`fetchRates`, `priceCheck`의 순서(04 문서 5절을 바꾼다):

1. 부른 스레드에서 `BrowseMarker.current()`를 확인해 지표를 올린다(지금과 같다. 표시는 부른 스레드에 있다).
2. 그 공급사의 실행기에 작업을 넣는다. 거절되면 예산을 받지 않고 어댑터를 부르지 않고 `NoBudget`을 돌려준다. `metasearchlayer_gateway_calls_total`의 `outcome`은 `rejected`다.
3. 작업(실행기 스레드): `BudgetClient.tryAcquire` → false면 `NoBudget`(`outcome="no_budget"`). 참이면 어댑터를 부르고 지금처럼 결과를 바꾸고 보고한다.
4. 부른 스레드는 `request.timeout + grace-ms`까지 기다린다. 넘으면 `Failed(TIMEOUT, "bulkhead deadline")`을 돌려준다(`outcome="failed"`). 작업은 끝까지 가고 그동안 실행기 자리를 차지한다. 그 결과(예산 보고 포함)는 버리지 않고 작업 안에서 처리한다.
5. 등록되지 않은 공급사는 지금처럼 `NoSuchElementException`이다. 실행기에 넣기 전에 던진다.

거절을 `NoBudget`으로 돌려주는 이유: 부르는 쪽 넷(07, 09, 06, 결제)이 이미 "공급사를 부르지 않았다"로 다룬다. 수집은 500ms 쉬고 숙소를 되돌리고, 호출 시간을 재지 않는다(`CellFetcher.kt` 43, 52행). `Failed`로 돌려주면 수집 워커가 쉬지 않고 다시 꺼내(`Retry(0)`) Redis를 두드린다. `GatewayResult`에 새 경우를 더하면 부르는 쪽 넷의 `when`을 모두 고쳐야 한다. 그래서 04 문서 5절의 `NoBudget` 설명을 "예산이 없거나 격벽이 차서 공급사를 부르지 않았다"로 고치고 타입은 그대로 둔다. 둘은 지표의 `outcome`으로 가른다.

결과: 결제 확인이 격벽에 거절되면 `UNVERIFIED`, `reason = NO_BUDGET`이다. Q2(08 문서 6절)는 이것도 센다. 격벽이 차는 것은 그 공급사가 느릴 때뿐이고, Q2는 "공급사가 정상일 때"의 기준이라 F1, F2의 `assert`에 Q2를 넣지 않는다(5.3).

**연결.** 공급사마다 `HttpClient` 하나(2.3)를 규칙으로 못 박는다: 어댑터는 다른 공급사와 `HttpClient`를 나눠 쓰지 않는다. 지금 코드가 이미 그렇다. 어댑터 코드는 바꾸지 않고 BH7로 지킨다.

**부르는 쪽 실행기.** 상세 재조회(32개)와 리스트 대기(8개) 실행기는 나누지 않는다. 느린 공급사가 그 스레드를 잡는 시간은 4단계의 시한(`timeout + grace`)으로 끝이 있고, 잡는 수는 그 공급사의 `DETAIL`, `LIST_WAIT` 몫의 초당 토큰 × 시한으로 묶인다(S1 기본값으로 `DETAIL` 초당 약 1 × 5.5초 ≈ 6). 이것이 문제가 되는지는 F2에서 `metasearchlayer_detail_refetch_total{outcome="FAILED"}`의 S2 값으로 본다.

**새 지표**(08 문서 2절에 더한다):

| 이름 | 종류 | 라벨 | 뜻 |
| --- | --- | --- | --- |
| `metasearchlayer_gateway_call_seconds` | histogram(percentile histogram) | `sid`, `op`, `class` | 부른 스레드에서 잰 게이트웨이 호출 시간(1단계부터 4단계까지). `NoBudget`(거절 포함)은 넣지 않는다 |
| `metasearchlayer_gateway_bulkhead_active` | gauge | `sid` | 그 공급사 실행기에서 일하는 스레드 수 |
| `metasearchlayer_gateway_calls_total` | (있음) | `outcome`에 `rejected`를 더함 | 격벽이 차서 거절 |

## 4. 동작 규칙 요약

| # | 규칙 |
| --- | --- |
| RULE-1 | 앱은 상태를 인스턴스 메모리에 두지 않는다. 예외는 `BACKGROUND` 임대(만료되면 버림), 결제 확인 합치기(인스턴스 안에서만, 3-14는 범위 밖), 리스트 대기의 진행 중 표시(같은 인스턴스의 요청만 합침)다 |
| RULE-2 | 공급사마다 `scorer` 담당은 언제나 많아야 하나다. `lab`은 `scorerHolders`의 최댓값으로 확인한다 |
| RULE-3 | 앱 지표는 인스턴스별로 긁고 `lab`은 늘 집계해 읽는다(3.2) |
| RULE-4 | 어댑터 호출은 그 공급사 실행기 안에서만 한다. 한 공급사가 쓸 수 있는 스레드는 `threads`개이고, 부르는 쪽은 `timeout + grace-ms`보다 오래 기다리지 않는다 |
| RULE-5 | 공급사마다 `HttpClient`는 하나이고 다른 공급사와 나눠 쓰지 않는다 |
| RULE-6 | 격벽 거절은 예산을 쓰지 않는다 |

## 5. 실험

### 5.1 공통

08 문서 4.3의 작은 실험 크기를 따른다: `warmup: 1m`, 표본 비율 `audit: { listSampleRate: 0.06, coverageSampleRate: 0.03 }`. 장애 구간이 있는 실험은 장애 전후 각 2분 이상이다. 규모는 2단계 바탕(`scenarios/stage2-base.yaml`)과 같다: 숙소 5천, 지역 10, 조합 후보 50, 공급사 S1, S2.

공급사: S1은 모든 숙소를 판다(`share: 1.0`, 묶음 250, 요금 유형 둘). S2는 35%를 판다. "가장 큰 공급사"는 S1이고, "다른 공급사"는 S2다.

### 5.2 L1 (3-3)

`scenarios/l1-replicas.yaml`:

```yaml
name: l1-replicas
seed: 20261129
data: { properties: 5000, regions: 10, days: 180, losRuleRatio: 0.2 }
suppliers: [S1, S2]
traffic:
  demandToBudget: 2
  shape: constant
  regionZipf: 1.0
  comboZipf: 1.2
  stayUniverse: 50
  scrollMean: 3
  checkoutRatio: 0.03
  detailRatio: 0.1
  dwellMean: 2m
  repoll: 30s
  partnerRatio: 0.1
legacyModel: { callsPerListPage: 2, callsPerDetail: auto, callsPerPartnerRequest: 1, cacheHit: 0.7 }
prices: { skew: 1.0 }
sync: { policy: harmonic-optimal, packing: true }
audit: { listSampleRate: 0.06, coverageSampleRate: 0.03 }
replicas: 1
warmStays: 20
warmup: 1m
duration: 5m
storeMemoryCapMb: 512
assert: [I1, I2, I4]
```

실행: `lab sweep scenarios/l1-replicas.yaml --param replicas --values 1,3`.

`summary.json`의 `measures`에 더하는 것(WP 3B):

```json
{
  "replicas": 3, "replicasObserved": 3,
  "budgetUtilization": { "S1": 0.0, "S2": 0.0 },
  "grantedByInstance": { "S1": { "<instance>": 0 } },
  "scorerHolders": { "S1": { "max": 1, "atEnd": 1 } }
}
```

| 값 | 계산 |
| --- | --- |
| `replicasObserved` | 수집 시점의 `count(up{job="app"} == 1)` |
| `budgetUtilization` | 공급사마다 `sum(increase(metasearchlayer_budget_granted_total{sid}[run]))` ÷ (`permits ÷ per초` × 부하 초). 등급을 모두 합친다 |
| `grantedByInstance` | `sum by (sid, instance) (increase(metasearchlayer_budget_granted_total[run]))` |
| `scorerHolders` | 3.3 |

L1의 판정: I2(대수마다, 08 문서 6절 그대로)를 `assert`로. `scorerHolders.max ≤ 1`과 `replicasObserved = replicas`는 I2의 `detail`에 함께 적고, 어기면 I2를 판정 불가로 둔다(대수를 재지 못했거나 담당이 겹친 실행은 I2의 근거가 되지 못한다). 예산 이용률은 보고만 한다.

### 5.3 F1, F2 (3-12)

공통 바탕(파일마다 같은 값을 적는다):

```yaml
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
  checkoutRatio: 0.5
  detailRatio: 0.5
  dwellMean: 5s
  repoll: 30s
  partnerRatio: 0
legacyModel: { callsPerListPage: 2, callsPerDetail: auto, callsPerPartnerRequest: 1, cacheHit: 0.7 }
prices: { skew: 1.0 }
sync: { policy: harmonic-optimal, packing: true }
audit: { listSampleRate: 0.06, coverageSampleRate: 0.03 }
replicas: 1
warmStays: 20
warmup: 1m
storeMemoryCapMb: 512
assert: [I1, I2, I3, I4]
```

- `detailRatio: 0.5`, `checkoutRatio: 0.5`, `dwellMean: 5s`: I3의 결제 확인 지연을 S2만으로 재려면 S2 결제 확인이 구간마다 30건 이상 있어야 한다(6절). 상세 흐름(상세를 열고 가장 싼 옵션으로 결제 확인)을 쓰고, 머무는 시간을 5초로 줄여 결제 확인이 구간 안에 고르게 들어오게 한다. 비율이 같아 상세를 연 사용자는 모두 결제 확인을 한다.
  - 처음에는 1단계 흐름(`detailRatio: 0`, 리스트에 보인 가격으로 결제 확인)에서 S2 몫을 약 1/6으로 어림했다. F1 실행(`f1-largest-outage-20261129-193430`)에서 리스트에 S2 가격이 보인 것은 표본 19,964개 중 33개(0.17%)였고, 결제 확인 1,156건 중 S2는 1건이었다. S2는 초당 10, 묶음 1이라 저장소에 새 값이 적어 리스트의 최저가가 되는 일이 드물다. `checkoutRatio`를 1로 올려도 몇 건이다.
  - 상세 흐름에서는 상세가 S2 값을 다시 받아 오므로 S2가 가장 싼 옵션이 되는 일이 잦다. L1 실행(`l1-replicas-20261129-192544`)에서 결제 확인 97건 중 S2가 11건(11%)이었다. 어림: 비율 1에서 한 사용자의 계산선 호출은 `(3 × 2 + 0.5 × (1 + 5/30) × 1.35) × 0.3 + 0.5 ≈ 2.54`(`callsPerDetail: auto`는 1.35), 한도 합 초당 20이라 `listRps`(사용자 초당) ≈ 7.9, 결제 확인 초당 약 3.9, S2 몫 11%면 초당 0.43, 210초 구간에 약 90건이다. 이전 흐름의 `listRps` ≈ 10은 F1 실행의 리스트 요청 초당 28.8(= 10 × `scrollMean` 3 근처)과 결제 확인 초당 1.93으로 맞았다. 실행 결과로 다시 본다. 30건에 못 미치면 두 비율을 함께 올리고 실행 기록에 적는다.
- `replicas: 1`: I3는 공급사 사이의 격리를 본다. 앱 대수는 L1이 따로 본다. 둘을 섞으면 결과가 갈렸을 때 원인을 가를 수 없다. 앱 3대와 장애를 함께 거는 것은 P3의 복합 시험이다.
- Q2를 넣지 않는 이유는 3.5. Q1, Q3, U1 ~ U4도 넣지 않는다(상세 흐름은 S2 결제 확인 수를 채우려고 쓸 뿐이고, 이 실험이 재는 것이 아니다).

**F1 (가장 큰 공급사 중단)**, `scenarios/f1-largest-outage.yaml`:

```yaml
name: f1-largest-outage
duration: 10m
faults:
  - { at: 4m, supplier: S1, set: { outage: true } }
  - { at: 8m, supplier: S1, set: { outage: false } }
```

중단 전 4분(앞 30초는 구간에서 뺀다), 중단 4분, 중단 뒤 2분. mock의 `outage`는 응답 머리를 보낸 뒤 연결을 끊는다(`mock-supplier/.../dialect/a/OutageFilter.kt`). 한도와 mock 지표에 잡히지 않으므로 S1의 장애 증거는 앱 쪽 `metasearchlayer_sync_calls_total{sid="S1", outcome="ok"}`가 구간에서 0에 가까운 것으로 본다(6절 `faultEvidence`).

**F2 (느린 죽음)**, `scenarios/f2-slow-death.yaml`:

```yaml
name: f2-slow-death
duration: 11m
faults:
  - { at: 4m, supplier: S1, set: { latencyMultiplier: 2.5 } }
  - { at: 5m, supplier: S1, set: { latencyMultiplier: 5 } }
  - { at: 6m, supplier: S1, set: { latencyMultiplier: 7.5 } }
  - { at: 7m, supplier: S1, set: { latencyMultiplier: 10 } }
  - { at: 9m, supplier: S1, set: { latencyMultiplier: 1 } }
```

- S1 프로필의 지연은 p50 400ms, p99 3초의 로그 정규다(`deploy/suppliers/S1.yaml`). mock은 뽑은 지연에 배수를 곱해 그만큼 잔다(`mock-supplier/.../engine/LatencySampler.kt`, `dialect/a/DialectAController.kt` 127 ~ 130행). 배수 10이면 p99가 30초로 설계 F2의 "p99가 30초까지"에 닿는다. 1분마다 올려 "서서히"를 흉내 낸다.
- 앱의 호출 시한이 5초라, 배수가 커지면 S1 호출 대부분이 `Failed(TIMEOUT)`이 된다. 앱 쪽에서는 "느려지다가 실패하는" 공급사로 보인다.
- mock이 병목이 되지 않는지: mock은 Tomcat 기본 스레드(200)로 잠을 잔다. S1으로 가는 요청은 예산 때문에 초당 10건 이하이고, 배수 10에서 지연 평균은 `400ms × e^(σ²/2) × 10 ≈ 5.8초`(σ = ln(3000/400) ÷ 2.326 ≈ 0.87)라 S1이 잡는 mock 스레드는 약 58개다. S2 요청이 mock 안에서 줄을 서지 않는다. 앱이 시한으로 끊어도 mock 스레드는 끝까지 자므로 이 어림은 앱의 시한과 무관하다.

### 5.4 3-7의 확인 (실험 아님)

3-7의 완료 확인 "한 공급사 30초 지연에도 다른 공급사 호출 시간 유지"는 `app`의 시험(BH1, BH7)으로 한다. 00 문서의 테스트 규칙대로 mock을 띄우지 않고 HTTP 스텁을 쓴다. F2는 그 실행 환경판이다.

## 6. I3 판정 (3-11, WP 3B)

**장애 공급사와 다른 공급사.** `faults`의 항목 중 `set`에 아래 하나라도 있으면 그 공급사는 장애 공급사다. 나머지 공급사가 "다른 공급사" `O`다.

- `outage: true`
- `latencyMultiplier`가 1보다 큼
- `errorRate`가 프로필(과 `supplierOverrides`)의 값보다 큼

`limitPermits`, `changeRateMultiplier`만 바꾸는 항목은 장애가 아니다(L5와 A1이 쓴다).

**구간.** 부하 시작을 0으로 하여:

| 구간 | 시작 | 끝 |
| --- | --- | --- |
| 평상시 `B` | `settle` | 장애 항목의 가장 이른 `at` (`t0`) |
| 장애 `D` | `t0 + settle` | 모든 장애 공급사가 되돌아온 가장 이른 시각(`outage: false`, `latencyMultiplier ≤ 1`, `errorRate`가 프로필 값 이하인 항목의 `at` 중, 장애 공급사마다 마지막 되돌림의 최댓값). 되돌림이 없으면 부하 끝 |

`settle`은 30초다(평상시는 부하가 막 시작해 출렁이는 때를, 장애는 막 시작된 전환기를 뺀다). 두 구간 모두 60초 이상이어야 한다. F1은 `B` = 30 ~ 240초, `D` = 270 ~ 480초. F2는 `B` = 30 ~ 240초, `D` = 270 ~ 540초.

**값.** `O`의 공급사 `s`마다 두 구간에서:

| 값 | 식 |
| --- | --- |
| 수집 처리량 `r(s)` | `sum(increase(metasearchlayer_sync_calls_total{sid="s", outcome="ok"}[w]))` ÷ 구간 초. 수집 워커가 공급사에서 받아 온 호출 수다 |
| 결제 확인 지연 `q(s)` | `histogram_quantile(0.95, sum by (le) (increase(metasearchlayer_quote_seconds_bucket{sid="s"}[w])))` |
| 결제 확인 수 `n(s)` | `sum(increase(metasearchlayer_quote_seconds_count{sid="s"}[w]))` |

구간 조회는 08 문서 6.5의 `windows`와 같은 방식(`[초]`와 `offset`)으로 한다. 모두 `sum`이라 앱이 여러 대여도 같다.

**통과 조건.** `O`의 모든 공급사에서 둘 다 만족:

- 수집: `r_D ≥ 0.9 × r_B`. 부동소수점 오차 없이 `10 × calls_D × sec_B ≥ 9 × calls_B × sec_D`.
- 결제: `q_D ≤ 1.1 × q_B + 0.05초`.

**판정 불가.** 구간 하나라도 60초 미만, `calls_B = 0`, `n_B` 또는 `n_D`가 30 미만, Prometheus가 값을 주지 못함(빈 결과나 NaN).

공급사 `s`의 결제 확인 시리즈가 구간에서 비어도 `sid` 없이 센 `sum(increase(metasearchlayer_quote_seconds_count[w]))`에 값이 있으면 `n(s)`는 0이다(재어 본 0건. 결제 확인이 한 번도 없으면 시리즈가 생기지 않는다). 이때 `detail`은 "지표를 읽지 못함"이 아니라 건수 부족으로 적는다. 둘 다 판정 불가인 것은 같다.

**설정 오류(종료 코드 2).** `assert`에 I3가 있는데 장애 공급사가 없거나 `O`가 비었다.

`summary.json`의 `measures`에 더한다:

```json
{
  "i3": {
    "faulted": ["S1"], "baseline": { "fromSec": 30, "toSec": 240 }, "fault": { "fromSec": 270, "toSec": 480 },
    "others": { "S2": { "syncOkPerSec": { "baseline": 0.0, "fault": 0.0 },
                        "quoteP95Ms": { "baseline": 0, "fault": 0 }, "quotes": { "baseline": 0, "fault": 0 } } },
    "faultEvidence": { "S1": { "syncOkPerSec": { "baseline": 0.0, "fault": 0.0 }, "mockResponseP99Ms": { "baseline": 0, "fault": 0 } } }
  }
}
```

`faultEvidence`는 보고만 한다. `mockResponseP99Ms`는 `mocksupplier_response_seconds{sid}`(03 문서 7절)의 p99다. F1에서는 `outage`가 mock 지표에 잡히지 않아 비거나 낮게 나온다. 장애가 실제로 걸렸는지는 이 둘로 결과 문서에서 확인한다.

## 7. 테스트로 확인할 것

격벽 (`app.gateway`, 어댑터와 `BudgetClient`는 가짜. BH7만 스텁 HTTP 서버):

| # | 상황 | 기대 |
| --- | --- | --- |
| BH1 | `threads` 4. S1 어댑터는 30초 잠, S2는 50ms. S1 호출 8개를 동시에 건 상태에서 S2 호출 20개 | S2 호출이 모두 `Ok`이고 각각 50ms + 200ms 안. 실행기 거절 0 |
| BH2 | BH1에서 S1 실행기가 찬 뒤 S1 호출 하나 더 | 50ms 안에 `NoBudget`. `tryAcquire`와 어댑터 호출 0회. `gateway_calls_total{outcome="rejected"}` 1 |
| BH3 | 어댑터가 `timeout + grace-ms`보다 오래 걸림 | 부른 쪽은 `timeout + grace-ms + 100ms` 안에 `Failed(TIMEOUT)`. 어댑터가 끝날 때까지 `bulkhead_active`가 1 |
| BH4 | 실행기 안에서 `tryAcquire`가 false | `NoBudget`, `outcome="no_budget"`. 자리가 곧바로 비어 다음 호출이 실행기에 들어감 |
| BH5 | `BrowseMarker.during` 안에서 게이트웨이 호출 | `gateway_calls_on_browse_total` 1(표시는 부른 스레드에서 읽음) |
| BH6 | `threads-by-supplier.S2: 2` / `threads: 0` / `grace-ms: -1` | S2 실행기 스레드 2 / 기동 거부 / 기동 거부 |
| BH7 | `ProfileAdapterRegistry`로 방언 A 프로필 둘(S1, S2, 서로 다른 스텁 서버). S1 스텁은 30초 뒤 응답. 시한 5초의 S1 호출 16개를 동시에 건 상태에서 S2 호출 20개를 차례로 | S2 호출이 모두 `Ok`이고 각각 스텁 지연 + 200ms 안(연결 풀과 실행기 분리). S1 호출은 5.5초 + 100ms 안에 모두 `Failed(TIMEOUT)` |
| BH8 | `Ok`, `Throttled`, `Failed`, `NoBudget`, 거절 | `gateway_call_seconds` 기록은 앞의 셋만 |
| BH9 | 04 문서 6절의 G1 ~ G7 | 기대 그대로 통과(호출이 실행기 스레드에서 일어나는 것만 다름) |

담당과 여러 인스턴스 (`app.sync`, `app.budget`, Redis 통합):

| # | 상황 | 기대 |
| --- | --- | --- |
| RP1 | `UniformScheduler` 둘(인스턴스 ID가 다름)이 같은 Redis로 `runOnce` | 하나만 `true`. `scorer_held`는 한쪽 1, 다른 쪽 0 |
| RP2 | RP1에서 담당이 키를 잃고(키를 지움) 다른 쪽이 잡음 | 예전 담당의 `scorer_held` 0, 그 인스턴스의 `sync_targets`, `sync_observation_rate`{sid} 시리즈가 레지스트리에 없음 |
| RP12 | TTL 300ms, 계산 한 번이 1초 넘게 걸리는 담당. 계산 도중 다른 인스턴스가 `runOnce` | 다른 쪽은 `false`. 계산이 끝난 뒤에도 키가 담당의 것 |
| RP13 | RP12에서 계산 도중 키를 다른 인스턴스 ID로 바꿈 | 담당의 `runOnce`가 `false`, `scorer_held` 0, 바꾼 뒤의 조합은 `items`에 쓰지 않음 |
| RP3 | `LeasingBudgetClient` 셋(인스턴스 셋)이 같은 Redis에서 S1 설정으로 3분간 `BACKGROUND`를 쉬지 않고, `CHECKOUT`을 초당 1번 요청 | 시계에 맞춘 어느 1분 구간에서도 셋이 받은 합이 600 이하. 받은 합이 `burst + ratePerSec × 경과초` 이하. `@Tag("slow")` |
| RP4 | RP3을 S2 설정(초당 10, 1초 구간)으로 30초 | 어느 1초 구간에서도 합이 10 이하. `@Tag("slow")` |

`lab`과 배치 (`lab`의 단위 테스트. 가짜 `CommandRunner`, `PrometheusApi`):

| # | 상황 | 기대 |
| --- | --- | --- |
| RP5 | `replicas` 없음 / 3 / 0 / 1.5 | 1 / 3 / 종료 코드 2 / 종료 코드 2 |
| RP6 | `replicas` 3으로 `startStack` | 명령에 `--scale app=3`과 `app-lb`, 환경에 `APP_JAVA_OPTS=-Xmx1g`. `replicas` 1이면 `--scale app=1`이고 `APP_JAVA_OPTS` 없음 |
| RP7 | `up{job="app"}`이 2개뿐이고 `replicas` 3 | 건강해질 때까지 기다리고, 시한이 지나면 실패 |
| RP8 | 인스턴스 둘의 `store_memory_bytes` 시리즈(100MB, 120MB) | `storeMemoryMaxBytes` 120MB |
| RP9 | `scorerHolders.max` 2 / `replicasObserved` 2인데 `replicas` 3 | I2 판정 불가, `detail`에 이유 |
| RP10 | 주어진 `budget_granted_total`과 한도 | `budgetUtilization`이 손 계산과 일치 |
| RP11 | `docker compose -f deploy/compose.yaml config` | 오류 없음. `app`에 `ports` 없음, `app-lb`가 8080 |

I3 (`lab.audit`, 가짜 지표):

| # | 상황 | 기대 |
| --- | --- | --- |
| I3-1 | 5.3의 F1, F2 설정 | 장애 공급사 `[S1]`, `O = [S2]`. 구간이 6절의 예와 같음(초 단위) |
| I3-2 | `limitPermits`만 바꾸는 `faults`(L5) / `changeRateMultiplier`만 | 장애 공급사 없음 |
| I3-3 | `assert`에 I3, 장애 공급사 없음 / 공급사 모두 장애 | 종료 코드 2 |
| I3-4 | `B`: 210초에 S2 ok 호출 1,000, `D`: 210초에 900 / 899 | 통과 / 실패 |
| I3-5 | 수집은 통과, `q_B` 0.40초, `q_D` 0.49초 / 0.50초 | 통과 / 실패 |
| I3-6 | `n_D` 29 | 판정 불가 |
| I3-7 | `calls_B` 0 / 구간 하나가 59초 / Prometheus 결과가 빔 | 판정 불가 |
| I3-11 | S2의 결제 확인 시리즈만 비고 전체 결제 확인 수는 있음 | S2의 `quotes`가 0, 판정 불가, `detail`에 "0건"("읽지 못함"이 아님) |
| I3-8 | 인스턴스 둘의 시리즈가 나뉘어 옴 | 합으로 계산(I3-4와 같은 결과) |
| I3-9 | `D` 동안 S2 수집이 늘어남(`r_D = 1.5 × r_B`), 결제 지연이 줄어듦 | 통과(나빠지는 쪽만 본다) |
| I3-10 | `faultEvidence` | 장애 공급사의 `syncOkPerSec`, `mockResponseP99Ms`가 두 구간 값으로 채워짐. 판정에 쓰지 않음 |

## 8. 작업 묶음

PR 수를 줄이려고 묶음을 셋으로 한다(이 명세 PR은 따로). 같은 영역은 한 묶음이고, 묶음 하나의 예상 변경은 800줄 이하다. **각 묶음 PR의 첫 커밋으로 그 묶음이 바꾸는 다른 명세의 절을 고친다**(아래 "명세" 열). 명세와 구현이 한 PR에 들어간다.

순서: `3A ∥ 3B → 3C`. 3A와 3B는 경로가 겹치지 않아 동시에 돈다. 3C는 둘이 머지된 뒤다.

### WP 3A: 격벽과 담당 게이지 (`app`)

| | |
| --- | --- |
| 작업 | 3-7 격벽(3.5). 3-3a 담당 게이지와 여러 인스턴스 예산 시험(3.3, RP1 ~ RP4) |
| 명세 (첫 커밋) | 04 문서 5절(순서, 격벽, `NoBudget`의 뜻, "격벽은 하지 않는다" 문장 삭제)과 6절(BH 표를 가리킴), 7절. 07 문서 3절(담당 게이지, 담당을 놓치면 게이지 삭제, 긴 계산 로그)과 13절. 08 문서 2절(새 지표 셋과 `outcome="rejected"`) |
| 경로 | `app/src/main/kotlin/.../app/gateway/**`, `app/src/main/kotlin/.../app/sync/UniformScheduler.kt`, `app/src/test/kotlin/.../app/gateway/**`(새 파일), `app/src/test/kotlin/.../app/sync/UniformSchedulerTest.kt`(시험 추가만), `app/src/test/kotlin/.../app/budget/MultiInstanceBudgetTest.kt`(새 파일), `docs/specs/04-*`, `07-*`, `08-*`의 위 절 |
| 읽기만 | `app.adapter..`(BH7은 `ProfileAdapterRegistry`로 만든다), `app.budget` 본 코드 |
| 끝났다는 것 | BH1 ~ BH9, RP1 ~ RP4가 테스트로 있고 통과. `./gradlew build -PincludeSlow` 통과(예산 시험이 있으므로, 00 문서). 기존 테스트의 기대를 바꾸지 않음 |
| 예상 크기 | 본 코드 200줄, 시험 450줄 |

### WP 3B: 배치와 `lab` (`deploy`, `lab`, `scenarios`)

| | |
| --- | --- |
| 작업 | 3-1 Compose 레플리카, nginx, 인스턴스별 스크랩, `lab`의 `replicas`(3.1, 3.2, 3.4, 5.2의 측정값, `scenarios/l1-replicas.yaml`). 3-11 I3 판정(6절, `scenarios/f1-largest-outage.yaml`, `scenarios/f2-slow-death.yaml`) |
| 명세 (첫 커밋) | 08 문서 4절(`replicas` 필드, `assert`에 I3), 5절(2, 3, 8단계와 결과 디렉터리), 6절(I3, L1의 I2 판정 불가 조건), 7절(`summary.json`의 새 값), 9절(RP5 ~ RP11, I3-1 ~ I3-10을 가리킴) |
| 경로 | `deploy/compose.yaml`, `deploy/nginx/**`(새), `deploy/prometheus/prometheus.yml`, `lab/src/**`, `scenarios/l1-replicas.yaml`, `scenarios/f1-largest-outage.yaml`, `scenarios/f2-slow-death.yaml`, `docs/specs/08-*`의 위 절 |
| 끝났다는 것 | RP5 ~ RP11, I3-1 ~ I3-10이 테스트로 있고 통과. `./gradlew build` 통과. `docker compose -f deploy/compose.yaml config` 통과. 손으로 `--scale app=3`으로 띄워 Prometheus 대상 `app`이 셋 모두 `up`인 것을 PR 본문에 적음 |
| 예상 크기 | 본 코드 350줄, 배치와 시나리오 80줄, 시험 350줄 |

08 문서는 3A와 3B가 함께 고치지만 절이 다르다(3A는 2절만). 먼저 머지된 쪽 뒤에 다른 쪽이 `main`을 합친다.

### WP 3C: 실행과 결과 (오케스트레이터 또는 실행 묶음)

| | |
| --- | --- |
| 작업 | 3-3 L1 실행(`replicas` 1, 3). 3-12 F1, F2 실행. 3-22 3단계 결과 문서(핵심만) |
| 경로 | `docs/results/stage-3.md`, `docs/results/stage-3-runlog.md` |
| 끝났다는 것 | 각 실행의 `summary.json`과 판정을 결과 문서에 적음. I2(1대, 3대), I3(F1, F2)의 통과 또는 실패와 원인. 재지 않은 것(6대, L2 ~ L4, F3, Toxiproxy)을 "재지 않음"으로. 실패하면 고치기 전에 실패 결과를 먼저 남김(plan.md 진행 규칙) |

## 9. 설계와 다르게 정한 것

| 설계 | 이 문서 | 이유 |
| --- | --- | --- |
| F1 "가장 큰 공급사 30분 중단" (3.14) | 4분 중단(작은 실험) | 08 문서 4.3의 작게 자주. 장애 전후 각 2분 이상은 지킨다. 판정이 기준에 가까우면 큰 실험으로 키운다 |
| F2 "p99가 30초까지 서서히" | 1분마다 지연 배수 2.5, 5, 7.5, 10(p99 7.5 ~ 30초) | mock에 연속으로 올리는 기능이 없어 계단으로 흉내 낸다. 기존 `latencyMultiplier`만 쓴다 |
| I3 "변화 10% 이내" (1.3) | 나빠지는 쪽만 본다. 수집은 10% 넘게 줄면 실패, 결제 지연은 p95가 10% + 50ms 넘게 늘면 실패 | 다른 공급사의 수집이 늘거나 결제가 빨라지는 것은 장애가 번진 것이 아니다. 50ms는 S2 결제 확인 수십 건으로 잰 p95의 표본 잡음과 히스토그램 버킷 폭을 덮는 여유다. 10%만 두면 장애가 없어도 자주 실패한다 |
| I3의 비교 대상 (설계에 없음) | 같은 실행 안에서 장애 전 구간과 장애 구간 | 장애 없는 실행을 따로 돌려 견주면 실행마다 출렁임이 섞이고 실행 수가 두 배다. I1의 중단 판정(08 문서 6절)과 같은 방식이다 |
| 게이트웨이 격벽 (3.6, 별도 결과 없음) | 격벽 거절을 `NoBudget`으로 돌려주고 지표의 `outcome="rejected"`로 가름 | `GatewayResult`에 새 경우를 더하면 부르는 쪽 넷을 모두 고쳐야 한다. 부르는 쪽이 이미 `NoBudget`을 "부르지 않음"으로 바르게 다룬다(3.5) |
| 임대 키 `lease:{<sid>}:<instanceId>` (3.6) | 두지 않음(2단계와 같음) | 임대는 인스턴스 메모리에만 있고 토큰은 버킷에서 빠진 채 돌아오지 않아 합이 한도를 넘지 않는다(2.1) |
| L1 "앱 1, 3, 6대" (3.14) | 1대와 3대 | 우선 경로 P2. 6대는 후속 |

## 10. 열린 질문

| # | 질문 | 권하는 것 |
| --- | --- | --- |
| Q-1 | 로컬 Docker 8GB에 앱 셋이 들어가나. `-Xmx1g`가 2단계 바탕의 앱 힙으로 충분한지 재지 않았다 | 3B의 손 확인 때 `docker stats`로 본다. 모자라면 `replicas ≥ 2`일 때 mock의 `-Xmx3g`를 줄일지 오케스트레이터가 정한다 |
| Q-2 | 격벽의 기본 스레드 64가 맞나 | 기본은 `workers-max`와 같게 두고, F2에서 `bulkhead_active{sid="S1"}`가 64에 닿는지 본다 |
| Q-3 | 앱 3대에서 버려지는 임대 때문에 예산 이용률이 떨어지면 | L1의 `budgetUtilization`을 보고 후속에서 임대 크기를 인스턴스 수로 나눌지 정한다. 한도 준수와는 무관하다 |
