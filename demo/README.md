# 데모 화면

실제 앱을 눈으로 보는 정적 화면이다(`docs/demo-design.md`). 빌드 도구와 npm 의존성이 없다. 홈, 리스트, 상세, 결제 진입, 실험 결과 보기, 호출 계기판으로 이뤄진다.

## 실행 순서

실험 결과를 화면에 올리려면 결과를 먼저 만들고 데모를 띄운다. `lab run`이 끝에 같은 Compose 스택을 `down -v`로 내리므로(`--keep`이면 안 내림), 데모를 띄운 뒤에 돌리면 데모도 내려간다.

```sh
# 1) 결과 만들기 (선택, 시간이 걸린다). 결과가 results/ 에 쌓인다. JDK 25가 필요하다(JAVA_HOME을 JDK 25로)
./gradlew :lab:installDist
lab/build/install/lab/bin/lab run scenarios/relaxed.yaml

# 2) 결과 목록 갱신 (선택). results/index.json을 만든다
demo/scripts/make-results-index.sh

# 3) 스택과 데모 띄우기 (처음에는 이미지 빌드로 몇 분 걸린다)
docker compose -f deploy/compose.yaml --profile demo up -d --build

# 4) 브라우저로 열기
open http://localhost:8088

# 5) 내리기
docker compose -f deploy/compose.yaml --profile demo down -v
```

1)과 2)를 건너뛰면 실험 결과 화면은 저장소에 담긴 예시 결과(`demo/sample-results/`, 1단계 결과)를 보인다. 예시 결과를 바꾸려면 `results/`의 `summary.json`, `sweep.csv`, `sweep.svg`만 복사하고(원본 JSONL은 넣지 않는다) `demo/scripts/make-results-index.sh demo/sample-results`를 다시 돈다.

시드와 데이터 규모는 환경 변수(`SEED`, `DATA_PROPERTIES`, `DATA_REGIONS`, `DATA_DAYS`)로 정한다. 3)을 실행하는 셸에서 넘기면 `app`과 `mock-supplier`가 같은 값을 읽는다. 지역 수는 홈의 지역 선택에 영향을 준다.

화면에서 호출 계기판은 Prometheus가 응답하지 않으면 숨는다. 나머지는 그대로 동작한다.

## 첫 장면 순서

저장소가 비어 있는 상태에서 시작한다.

1. 홈에서 지역과 날짜를 처음 고른다. 첫 응답이 느리고 가격 확인이 방금이다(리스트 대기가 채우는 모습). 계기판에서 `LIST_WAIT`만 오른다.
2. 같은 조합을 다시 열고 스크롤한다. 빠르고 "확인 n초 전"이 커진다. `LIST_WAIT`은 더 오르지 않는다.
3. 숙소를 눌러 상세로 들어간다. `DETAIL`이 오른다.
4. 결제 확인까지 간다. `CHECKOUT`이 오른다.
5. 계기판의 "탐색 중 호출"(`metasearchlayer_gateway_calls_on_browse_total`)은 내내 0이다. `BACKGROUND`(수집 엔진)는 화면 조작과 무관하게 계속 오른다.
6. "실험 결과"에서 실행별 카드, 판정표, 스윕 표와 그래프를 본다.

## 시험

```sh
node --test "demo/test/*.test.mjs"
```

설정만 확인하려면 `docker compose -f deploy/compose.yaml --profile demo config -q`.
