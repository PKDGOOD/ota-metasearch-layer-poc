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
