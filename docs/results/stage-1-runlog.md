# 1단계 실험 실행 기록

실험을 돌린 순서대로 적는다. 실패한 실행도 고치기 전에 그대로 남긴다(work-packages.md "묶음 H"의 주의). 판정과 해석은 결과 문서(`stage-1.md`)에 쓴다.

## 1-42 relaxed

### 실행 1 (2026-11-29 08:40 KST, main `c1b006c` 이전 빌드)

- 결과: **실행 실패**(종료 코드 2). 부하 10분은 끝까지 돌았고, 수집 단계에서 `java.io.IOException: HTTP/1.1 header parser received no bytes`로 멈췄다.
- 부하: 리스트 요청 약 2,900건 모두 200, k6 기준 p95 115ms. 결제 확인 6건.
- 남은 산출물: `k6-summary.json`뿐. 판정은 나오지 않았다.
- 1분짜리 시험 실행(같은 설정에 준비 10초, 부하 1분)은 수집까지 끝까지 갔다. 실패는 길게 돌 때만 났다.

### 실행 2 (2026-11-29 08:51 KST, `--keep`으로 원인 확인)

- 결과: 실행 1과 같은 단계에서 같은 오류로 **실행 실패**.
- 원인: **mock-supplier의 힙 부족**. 실행 13분째부터 mock-supplier 로그에 `java.lang.OutOfMemoryError: Java heap space`가 이어졌고, 연결을 받는 스레드(`http-nio-8081-Acceptor`)도 같은 오류로 죽었다. 컨테이너는 살아 있었지만 healthcheck는 unhealthy였다. 연결은 받지만 응답을 못 보내는 상태라, 실험 실행기가 정답 API를 부를 때 "응답 바이트 없음" 오류가 났다.
- 왜 모자랐나: 03 문서 2절대로 mock은 단위(공급사, 옵션, 날짜)마다 변경 이력을 실행이 끝날 때까지 메모리에 둔다. 10분 동안 조회된 숙소·조합이 늘면서 이력도 늘었다. 힙 상한은 768MB였다.
- 그때의 상태:

| 항목 | 값 |
| --- | --- |
| mock-supplier 컨테이너 메모리 | 1.02GiB (힙 상한 768MB) |
| app 컨테이너 메모리 | 904MiB |
| Kafka 컨테이너 메모리 | 1.09GiB |
| Redis `used_memory` | 217MB, 키 16만 4천 개 (Q3 상한 512MB 안) |
| 리스트 요청 | 약 2,600건 모두 200, k6 기준 p95 97ms |

### 고친 것

- mock-supplier의 힙 상한을 3GB로 올렸다(`deploy/compose.yaml`). Docker 메모리 8GB 안에서 다른 서비스와 합쳐 6GB 남짓이다.
- 4단계의 측정 규모(숙소 20만)에서는 힙만 늘려서는 부족할 것이다. 이력을 더 작게 저장하는 방법(원시 배열, 오래된 이력 요약)을 그때 다룬다.
- 같은 때 빠져 있던 저장소 메모리 지표(`metasearchlayer_store_memory_bytes`, PR #30)를 구현했고, 실행 실패 때 실패 단계와 스택을 남기게 했다(PR #31).

### 실행 3 (2026-11-29 09:12 KST, `8372e73`: mock 힙 3GB)

- 결과: 수집과 판정까지 끝났다(종료 코드 1: 판정 불가 있음). 다만 **app과 mock-supplier가 예전 이미지로 돌아 판정에 쓰지 않는다.**
- 원인: `lab run`은 `docker compose up -d`만 하고 이미지를 다시 빌드하지 않았다. 08:21에 스택을 확인하며 빌드한 이미지(PR #26 시점)가 쓰였고, 그 이미지에는 PR #27(`ListSample.firstPage`, 커버리지 표본 비율 0.01)과 #30(저장소 메모리 지표)이 없었다. Q3의 "저장소 메모리 지표가 없음"과 커버리지 표본 9건(예전 비율 0.002로 맞는 수)이 그 흔적이다. mock의 힙 설정은 Compose 파일에서 읽어 새 값(3GB)이 적용됐다.
- 참고로 나온 값(예전 이미지 기준):

| 판정 | 결과 |
| --- | --- |
| I1 | 통과 (탐색 스레드의 게이트웨이 호출 0건) |
| I2 | 통과 (1분 구간 최대 439 ≤ 600) |
| I4 | 통과 (결제 확인 19건 모두 공급사 기록과 일치) |
| Q1 | 판정 불가 (커버리지 표본 9건) |
| Q2 | 통과 |
| Q3 | 판정 불가 (지표 없음) |

| 측정값 | 값 |
| --- | --- |
| `listInclusionTop80` | 1.0 |
| `listInclusionRate` | 0.75 |
| `emptyListWithBookable` | 0 |
| `realtimeMatchRate` | 0.995 |
| `supplierCallsPerSec` | 6.6 |
| `pricesPerCall` | 178 |
| `listP95Ms` | 65 |
| `quoteP95Ms` | 2,541 |
| mock-supplier 메모리 | 3.27GiB (힙 상한 3GB에 거의 닿음) |

- 고친 것: `lab run`이 `docker compose up -d --build`로 이미지를 늘 다시 빌드한다.
- 남은 걱정: mock의 메모리가 힙 상한에 거의 닿았다. 수요가 더 큰 스윕(1-43)에서는 다시 모자랄 수 있다.

### 실행 4 (2026-11-29 09:27 KST, `c40ce71`: 이미지 새로 빌드) — 판정에 쓰는 실행

- 결과: **판정 실패**(종료 코드 1). Q1 하나가 실패했다. 실행 자체는 끝까지 갔다.
- 결과 디렉터리: `results/relaxed-20261129-092735/` (원본은 저장소에 넣지 않는다)
- 환경: macOS, CPU 10, Docker 메모리 8GB, lab JDK 25.0.1. mock-supplier 힙 3GB, app 힙 768MB.

| 판정 | 결과 | 내용 |
| --- | --- | --- |
| I1 | 통과 | 탐색 스레드의 게이트웨이 호출 0건 |
| I2 | 통과 | S1 1분 구간 최대 437 ≤ 600 |
| I4 | 통과 | 결제 확인 10건 중 공급사 기록이 없는 것 0건 |
| **Q1** | **실패** | `listInclusionTop80` 1.0(0.95 이상), `emptyListWithBookable` 17(0이어야 함) |
| Q2 | 통과 | NO_BUDGET으로 확인 못 한 결제 0건 |
| Q3 | 통과 | 저장소 메모리 최댓값 485MB ≤ 512MB |

| 측정값 | 값 |
| --- | --- |
| `listInclusionRate` | 0.870 |
| `listInclusionTop80` | 1.0 |
| `emptyListWithBookable` | 17 |
| `realtimeMatchRate` | 0.997 |
| `theoreticalFreshness` | 0.99999 |
| `supplierCallsPerSec` | 6.70 |
| `pricesPerCall` | 182 |
| `listP95Ms` | 66 |
| `quoteP95Ms` | 944 |
| `legacyCallsPerSec`(계산선) | 3.06 |
| `demandToBudgetActual` | 0.31 |
| 표본 | ListSample 65, CoverageSnapshot 30, Quote 10 |
| k6 | 요청 3,070건, 실패 0, p95 74ms |
| 컨테이너 메모리(끝날 때) | mock 3.26GiB, app 953MiB, Kafka 1.15GiB, Redis 527MiB |

- Q1 실패의 원인: 처음 조회되는 (지역, 조합)은 저장소가 비어 있어, 팔 수 있는 숙소가 있는데도 첫 페이지가 빈 리스트가 된다(차가운 시작). 가설 기록(`docs/hypotheses.md`)에서 예상한 실패이고, 2단계 2-12(처음 보는 조합의 리스트 대기)가 다루는 문제다.
- `theoreticalFreshness`가 거의 1인 것은 계산 입력을 의심해야 한다. mock의 `/admin/truth/changes`가 조회된 단위만 세서 변경 빈도 Δ가 작게 잡히는 것으로 보인다. 결과 문서에서 따로 다룬다.
- 메모리: 수요 대 예산 비율 0.31에서 Redis 485MB, mock 3.26GiB다. 1-43 스윕의 높은 비율에서는 이 규모(숙소 2만)로는 8GB 안에 들어가지 않는다. 스윕은 규모를 줄여 돌리고 결과에 명시한다.

## 1-43 B1 수요 대 예산 스윕

- 실행: `lab sweep scenarios/b1-sweep.yaml --param traffic.demandToBudget --values 0.5,1,2,5,10` (코드 `b7bd0f9`, 시나리오 파일은 아직 커밋 전이던 `scenarios/b1-sweep.yaml`. 같은 내용이 `626ec00`(부모 `b7bd0f9`, 이 파일 하나만 더함, #38)으로 들어갔다. 재현은 `626ec00`에서. `SYNC_WORKERS=16`, 2026-11-29 10:54 ~ 12:01 KST)
- 결과 디렉터리: `results/b1-sweep-sweep-20261129-105423/`(`sweep.csv`, `sweep.svg`), 지점마다 `results/b1-sweep-2026112*/`
- 규모: 숙소 5천, 지역 10, 조합 후보 50, 부하 10분. 1-42 실행 4의 메모리(Redis 485MB, mock 3.26GiB)로 보아 1-42 규모로는 높은 비율이 8GB에 들어가지 않아 줄였다.
- 결과: 다섯 지점 모두 **판정 실패**(종료 코드 1). 실패한 판정은 모두 Q1 하나이고 원인은 `emptyListWithBookable`(3, 10, 15, 13, 26)이다. I1, I2, I4, Q2, Q3은 모든 지점에서 통과했다. `listInclusionTop80`은 모든 지점에서 0.958 이상이다.
- 지점별 값은 결과 문서(`stage-1.md`)의 표에 있다. k6 요청 실패는 모든 지점에서 0이다.

## 1-44 A2 묶음 채우기 끔

- 실행: `results/a2-packing-off-20261129-094351/` (`9d22185`, relaxed와 같고 `sync.packing: false`)
- 결과: 판정 불가(종료 코드 1). Q1은 커버리지 표본 16건으로 판정 불가, 나머지(I1, I2, I4, Q2, Q3) 통과.
- 켬(1-42 실행 4)과 비교:

| 측정값 | 켬 | 끔 |
| --- | --- | --- |
| `pricesPerCall` | 182 | 1.0 |
| `listInclusionRate` | 0.870 | 0.0 |
| `listInclusionTop80` | 1.0 | 0.0 |
| `emptyListWithBookable` | 17 | 32 |
| `supplierCallsPerSec` | 6.70 | 6.74 |
| `listP95Ms` | 66 | 234 |

- 끄면 호출 한 번에 숙소 하나라 같은 호출 수로 얻는 가격이 1/182가 되고, 10분 안에 리스트에 실릴 만큼 채워지지 않는다.

## 1-45 T1 10초 만에 100배

- 실행: `results/t1-burst-20261129-095647/` (`be7df2f`, 숙소 5천·지역 10·조합 후보 50, 5분 유지)
- 결과: 종료 코드 0. 시나리오가 판정하는 I1, I2, I4는 통과. **G1은 판정 불가**(아래).

| 측정값 | 값 |
| --- | --- |
| `legacyCallsPerSec`(계산선) | 134.3 |
| `demandToBudgetActual` | 13.4 |
| `supplierCallsPerSec` | 7.13 |
| S1 1분 구간 최대 | 476 ≤ 600 |
| 결제 확인 | 241건, 모두 공급사 기록과 일치. `NO_BUDGET` 0 |
| `listP95Ms` | 9.9 |
| `listInclusionTop80` | 0.958 |
| `emptyListWithBookable` | 69 |
| 저장소 메모리 최댓값 | 279MB |

- **G1은 판정 불가로 둔다.** 설계의 T1 기준은 "버스트 전후 공급사 호출 변화 5% 이내"인데, 실험 실행기가 지표를 실행 구간 전체로만 모아 버스트 직전과 버스트 유지 구간의 호출률을 따로 비교하지 못했다. 계산선이 초당 134건을 요구하는 동안 실제 호출이 초당 7건 안팎으로 한도 안에 머문 것은 I2(한도 준수)의 근거일 뿐, 호출이 버스트 때 늘었더라도 분당 600건 아래면 같은 결과가 나오므로 G1의 근거로는 약하다(Codex 리뷰 지적). 실험 실행기가 두 구간의 호출률을 따로 재게 한 뒤 다시 잰다.

### 재실행 (2026-11-29 12:02 KST, `c4b29b8`: G1 판정 추가 뒤의 1단계 코드, `SYNC_WORKERS=16`) — 판정에 쓰는 실행

- 결과 디렉터리: `results/t1-burst-20261129-120252/`. 2단계 코드가 섞이지 않도록 #40 머지 시점의 커밋에서 따로 돌렸다.
- 결과: **통과**(종료 코드 0).

| 판정 | 결과 | 내용 |
| --- | --- | --- |
| I1 | 통과 | 탐색 스레드의 게이트웨이 호출 0건 |
| I2 | 통과 | S1 1분 구간 최대 588 ≤ 600 |
| I4 | 통과 | `MATCH`·`CHANGED` 375건 중 공급사 기록이 없는 것 0건 |
| **G1** | **통과** | 공급사 호출 평상시 9.92/s, 버스트 유지 중 9.43/s (변화 4.9%, 5% 이내) |

| 측정값 | 값 |
| --- | --- |
| `legacyCallsPerSec`(계산선) | 153.9 |
| `demandToBudgetActual` | 15.4 |
| `listInclusionTop80` | 0.924 (T1은 Q1을 판정하지 않음) |
| `emptyListWithBookable` | 37 |
| `realtimeMatchRate` | 0.996 |
| `pricesPerCall` | 81.6 |
| `listP95Ms` | 426 |
| `quoteP95Ms` | 1,746 |
| `selectionFailureRate` | 0.008 |
| 결제 확인 | 379건: `MATCH` 374, `CHANGED` 1, `SOLD_OUT` 2, `UNVERIFIED` 2(`SUPPLIER_FAILED` 1, `TIMEOUT` 1). `NO_BUDGET` 0 |
| 저장소 메모리 최댓값 | 267MB |

- 버스트 중 호출이 조금 줄었고(늘지 않음), 리스트 p95가 첫 실행(워커 4개, 9.9ms)보다 크게 올랐다. 로컬 한 대에서 워커 16개의 수집과 버스트 리스트가 CPU를 나눠 쓴 결과로 본다. 해석은 결과 문서에 있다.

## 1-46 T2 공급사 중단

- 실행: `results/t2-outage-20261129-101030/` (`be7df2f`, 부하 5분째 ~ 9분째 중단, 규모 축소)
- 결과: **통과**(종료 코드 0). I1(중단 중 리스트 p95 비교 포함), I2, I4 통과.

| 측정값 | 값 |
| --- | --- |
| 리스트 p95 중단 전 4분 | 26.4ms |
| 리스트 p95 중단 중 4분 | 27.2ms (허용 29.0ms) |
| 결제 확인 | 12건: `MATCH` 11, `UNVERIFIED`(`SUPPLIER_FAILED`) 1. 중단 중 저장값으로 답한 것 없음 |
| `realtimeMatchRate` | 0.999 |
| `supplierCallsPerSec` | 4.39 (중단 구간 포함 평균) |

## 1-47 L6 분당 고정 구간의 경계

### 실행 1 (`be7df2f`, 수집 워커 4개)

- 실행: `results/l6-window-20261129-102539/`. 결과: I2 통과(1분 구간 최대 414 ≤ 600).
- 그러나 수집이 예산(분당 약 590건)을 다 쓰지 못하고 분당 390건 안팎에서 멈춰, 경계를 압박하지 못했다. 병목은 예산이 아니라 **수집 워커 수**였다. 워커 4개가 공급사 응답(중앙값 400ms, 셀당 요금 유형 2번 호출)을 기다리느라 초당 6.5건 안팎이 한계다. 1-42에서 공급사 호출이 예상보다 낮았던(6.7) 이유도 같다.

### 실행 2 (`8764b52`, `SYNC_WORKERS=16`)

- 실행: `results/l6-window-20261129-103941/`. 결과: **통과**.

| 측정값 | 값 |
| --- | --- |
| `supplierCallsPerSec` | 9.82 (계산상 최대 9.83) |
| S1 1분 구간 최대 | **590 ≤ 600** |
| `pricesPerCall` | 153 |
| `listInclusionTop80` | 0.969 (워커 4개일 때 0.924) |
| 저장소 메모리 최댓값 | 681MB |

- 수집이 예산을 꽉 채워 쓰는 상태에서도 시계에 맞춘 어느 1분 구간에서도 한도를 넘지 않았다. 구간 경계에서 BACKGROUND 임대를 자르는 처리(PR #21)가 실제 경계 압박에서 동작한다.
