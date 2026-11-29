# OTA 내부 메타서치 계층 PoC

가격과 재고를 여러 공급사 API에서 받아 파는 예약 서비스를 가정하고, 공급사마다 다른 연동 방식과 호출 한도 아래에서 남이 가진 실시간 값을 얼마나 실시간에 가깝게 보여 줄 수 있는지 프로토타입으로 직접 돌려 보는 저장소다. 조회할 때 공급사를 부르는 대신, 한도 안에서 미리 수집한 관측값을 저장해 두고 리스트는 저장소에서, 결제 확인은 공급사에서 답한다. 등장하는 공급사와 수치는 모두 가상의 값이다.

## 문서

- [1차 보고서](docs/report.md): 지금까지 보인 것과 못 보인 것, 결과 요약
- [설계](docs/design.md): 문제, 목표, 구조
- [실행 계획](docs/plan.md): 단계와 작업 번호
- [구현 명세](docs/specs/): 0단계와 1단계의 계약과 규칙
- [작업 묶음](docs/specs/work-packages.md): 동시에 진행하는 작업의 나눔과 경로
- [작업 규칙](CLAUDE.md): 브랜치, 커밋, PR 절차

## 처음 받았을 때

비밀 값이 커밋되지 않도록 gitleaks pre-commit 훅을 켠다. gitleaks가 설치돼 있어야 한다.

```sh
git config core.hooksPath .githooks
```

## 실행 방법

Docker가 있으면 Compose로 인프라와 두 앱을 한 번에 띄운다. 이미지는 저장소 루트를 컨텍스트로 빌드한다(처음에는 몇 분 걸린다).

```sh
docker compose -f deploy/compose.yaml up -d --build
curl localhost:8080/actuator/health   # app
curl localhost:8081/actuator/health   # mock-supplier
docker compose -f deploy/compose.yaml down -v
```

`lab run`이 넘기는 환경 변수로 시드와 규모를 바꾼다. 두 앱이 같은 값을 받아야 같은 카탈로그가 나온다.

| 환경 변수 | app | mock-supplier |
| --- | --- | --- |
| `SEED`, `DATA_PROPERTIES`, `DATA_REGIONS`, `DATA_DAYS`, `DATA_LOS_RULE_RATIO` | `metasearchlayer.config.{seed,properties,regions,days,los-rule-ratio}` | `metasearchlayer.mocksupplier.{seed,properties,regions,days,los-rule-ratio}` |
| `SUPPLIERS` (예: `S1,S2`) | `deploy/suppliers/<ID>.yaml`만 쓴다 | 같음 |
| `SYNC_POLICY`, `SYNC_PACKING` | `metasearchlayer.sync.{policy,packing}` | - |
| `SYNC_WORKERS` | `metasearchlayer.sync.workers` | 비우면 기본값 4. 시나리오 필드가 아니라 실행하는 셸에서 넘긴다 |

값을 주지 않으면 앱의 기본값이 쓰인다. 컨테이너 안의 힙은 `JAVA_OPTS`(기본 `-Xms256m -Xmx768m`)로 바꾼다.
