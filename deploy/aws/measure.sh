#!/usr/bin/env bash
# load 서버에서 k6를 돌리고(바탕 부하, 100배 버스트), app 서버의 Prometheus에서 N1 지표를 받아 저장한다.
# 결과: results/aws-<시각>/ (저장소 루트의 results/는 git이 무시한다). 판정은 사람이 08 문서 6.4로 한다.
source "$(dirname "$0")/common.sh"

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
OUT=${OUT_DIR:-$ROOT/results/aws-$(date -u +%Y%m%dT%H%M%SZ)}
LIST_RPS=${LIST_RPS:-1}                 # 첫 페이지 요청의 초당 도착 수(08 문서 3절)
BASE_DURATION=${BASE_DURATION:-5m}      # 바탕 부하 시간
BURST_SHAPE=${BURST_SHAPE:-burst:100:30:60}   # 100배, 30초 동안 올라가 60초 유지
BURST_DURATION=${BURST_DURATION:-4m}
[[ $LIST_RPS =~ ^[0-9.]+$ && $BASE_DURATION =~ ^[0-9]+[sm]$ && $BURST_DURATION =~ ^[0-9]+[sm]$ \
  && $BURST_SHAPE =~ ^burst:[0-9.]+:[0-9]+:[0-9]+$ ]] || die "LIST_RPS, 시간, 모양의 형식이 잘못됨"

one() { # <역할>: 하나만 있어야 한다. 여러 실행이 있으면 RUN_ID로 고른다.
  local ids; ids=$(find_instances "$1" "i-fake$1")
  [ "$(wc -w <<<"$ids")" -eq 1 ] || die "$1 서버가 하나가 아님($ids). RUN_ID를 주세요"
  echo "$ids"
}
APP_ID=$(one app)
LOAD_ID=$(one load)
APP_IP=$(aws_ 10.0.0.10 ec2 describe-instances --instance-ids "$APP_ID" --query 'Reservations[0].Instances[0].PrivateIpAddress' --output text)
mkdir -p "$OUT"
log "결과 폴더: $OUT"

# N1에 필요한 히스토그램 버킷(08 문서 2.2, 6.4)과 공급사 호출률. __W__는 단계의 길이.
QUERIES='list|sum by (le)(increase(metasearchlayer_list_seconds_bucket[__W__]))
list_nowait|sum by (le)(increase(metasearchlayer_list_nowait_seconds_bucket[__W__]))
detail|sum by (le,refetched)(increase(metasearchlayer_detail_seconds_bucket[__W__]))
partner|sum by (le)(increase(metasearchlayer_partner_seconds_bucket[__W__]))
calls_on_browse|sum by (endpoint)(increase(metasearchlayer_gateway_calls_on_browse_total[__W__]))
gateway_calls_rate|sum by (sid,class,outcome)(rate(metasearchlayer_gateway_calls_total[__W__]))
sync_calls_rate|sum by (sid,outcome)(rate(metasearchlayer_sync_calls_total[__W__]))
mock_requests_rate|sum by (sid,endpoint,outcome)(rate(mocksupplier_requests_total[__W__]))'

# SSM은 stdout을 앞 24,000자만 돌려준다. 잘렸거나 JSON이 아니면 실패로 끝낸다.
check_json() { # <파일>
  [ "$(wc -c < "$1")" -lt 23000 ] || die "SSM 출력이 24,000자 한도에 가까워 잘렸을 수 있음: $1"
  python3 -I -c 'import json,sys; json.load(open(sys.argv[1]))' "$1" || die "JSON이 아님(잘렸을 수 있음): $1"
}

query_prometheus() { # <단계 이름> <창 초> <끝 시각(epoch 초)>. 질의마다 따로 받되 모두 같은 시각(time)으로 평가한다.
  local name q
  while IFS='|' read -r name q; do
    ssm_run "$APP_ID" "curl -fsS --data-urlencode 'query=${q//__W__/$2s}' --data-urlencode 'time=$3' http://localhost:9090/api/v1/query" \
      '{"status":"success","data":{"result":[]}}' 120 > "$OUT/$1-$name.json"
    check_json "$OUT/$1-$name.json"
    grep -q '"status":"success"' "$OUT/$1-$name.json" || die "Prometheus 질의 실패: $1-$name"
  done <<<"$QUERIES"
}

run_phase() { # <단계 이름> <SHAPE> <DURATION>
  local start end k6env script
  k6env="-e BASE_URL=http://$APP_IP:8080 -e SEED=$SEED -e PROPERTIES=$DATA_PROPERTIES -e REGIONS=$DATA_REGIONS -e LIST_RPS=$LIST_RPS -e SHAPE=$2 -e DURATION=$3"
  k6env+=" -e DETAIL_RATIO=0.3 -e PARTNER_RATIO=0.1 -e DWELL_MEAN=30s"
  # 이전 요약을 지우고 시작하므로 이번에 새로 쓴 요약이 없으면 test -s에서 실패한다. 임계값 실패(종료 코드)는 .tail에 남는다.
  script=$(cat <<EOF
cd /opt/app
rm -f /tmp/k6-$1.json
rc=0
k6 run --quiet --summary-export /tmp/k6-$1.json $k6env load/browse.js >/tmp/k6-$1.log 2>&1 || rc=\$?
{ tail -c 3000 /tmp/k6-$1.log; echo "k6 exit=\$rc"; } > /tmp/k6-$1.tail
test -s /tmp/k6-$1.json
python3 -c 'import json,sys; print(json.dumps(json.load(open(sys.argv[1])), separators=(",",":")))' /tmp/k6-$1.json
EOF
)
  log "단계 $1 시작: SHAPE=$2 DURATION=$3"
  # 시각은 Prometheus가 있는 app 서버의 시계로 잰다(로컬 시계와 어긋날 수 있다)
  start=$(ssm_run "$APP_ID" 'date +%s' "$(date +%s)" 60)
  ssm_run "$LOAD_ID" "$script" '{}' 2400 > "$OUT/k6-$1.json"
  check_json "$OUT/k6-$1.json"
  ssm_run "$LOAD_ID" "cat /tmp/k6-$1.tail" "" 60 > "$OUT/k6-$1.log"
  nap 10   # 마지막 수집(5초 간격)을 기다린다
  end=$(ssm_run "$APP_ID" 'date +%s' "$(date +%s)" 60)
  query_prometheus "$1" $((end - start)) "$end"
}

ssm_run "$LOAD_ID" "ping -c 5 -q $APP_IP | tail -2" "rtt min/avg/max/mdev = 0.1/0.2/0.3/0.0 ms" 60 > "$OUT/ping.txt"
{
  printf '{\n  "runId": "%s",\n  "region": "%s",\n  "listRps": %s,\n  "baseDuration": "%s",\n  "burstShape": "%s",\n' \
    "${RUN_ID:-unset}" "$REGION" "$LIST_RPS" "$BASE_DURATION" "$BURST_SHAPE"
  printf '  "appInstanceType": "%s",\n  "note": "서버 크기는 up.sh의 APP_TYPE, LOAD_TYPE. 서버 간 지연은 ping.txt"\n}\n' \
    "$(aws_ m6i.xlarge ec2 describe-instances --instance-ids "$APP_ID" --query 'Reservations[0].Instances[0].InstanceType' --output text)"
} > "$OUT/environment.json"
ssm_run "$APP_ID" 'git -C /opt/app rev-parse HEAD' 0000000000000000000000000000000000000000 60 > "$OUT/commit.txt"

run_phase baseline constant "$BASE_DURATION"
run_phase burst "$BURST_SHAPE" "$BURST_DURATION"
log "끝. 결과: $OUT. 데모가 살아 있는 동안 스크린샷을 찍고 ./down.sh로 지우세요"
