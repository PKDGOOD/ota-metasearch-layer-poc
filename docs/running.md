# 직접 띄워 보기


## 처음 받았을 때

비밀 값이 커밋되지 않도록 gitleaks pre-commit 훅을 켭니다. gitleaks가 설치되어 있어야 합니다.

```sh
git config core.hooksPath .githooks
```

## 실행 방법

Docker가 있으면 Compose로 인프라와 두 앱을 한 번에 띄울 수 있습니다. 처음 빌드는 몇 분 걸립니다.

```sh
docker compose -f deploy/compose.yaml up -d --build
curl localhost:8080/actuator/health   # app
curl localhost:8081/actuator/health   # mock-supplier
docker compose -f deploy/compose.yaml down -v
```

환경 변수로 시드와 규모를 바꿀 수 있습니다. 두 앱이 같은 값을 받아야 같은 카탈로그가 만들어집니다.

| 환경 변수 | app | mock-supplier |
| --- | --- | --- |
| `SEED`, `DATA_PROPERTIES`, `DATA_REGIONS`, `DATA_DAYS`, `DATA_LOS_RULE_RATIO` | `metasearchlayer.config.{seed,properties,regions,days,los-rule-ratio}` | `metasearchlayer.mocksupplier.{seed,properties,regions,days,los-rule-ratio}` |
| `SUPPLIERS` (예: `S1,S2`) | `deploy/suppliers/<ID>.yaml`만 사용 | 같음 |
| `SYNC_POLICY`, `SYNC_PACKING` | `metasearchlayer.sync.{policy,packing}` | - |
| `SYNC_WORKERS` | `metasearchlayer.sync.workers` | 비우면 기본값 4. 실행하는 셸에서 넘깁니다 |

값을 주지 않으면 기본값을 씁니다. 컨테이너 힙 크기는 `JAVA_OPTS`(기본 `-Xms256m -Xmx768m`)로 바꿉니다.
