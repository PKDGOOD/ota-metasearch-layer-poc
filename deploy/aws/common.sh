#!/usr/bin/env bash
# up.sh, measure.sh, down.sh 공통. source해서 쓴다. 설계: docs/deploy-design.md 13절.
set -euo pipefail

PROJECT_TAG=ota-metasearch-poc
DRY_RUN=${DRY_RUN:-0}
REGION=${AWS_REGION:-${AWS_DEFAULT_REGION:-}}
if [ -z "$REGION" ] && [ "$DRY_RUN" = 1 ]; then REGION=dry-run-region; fi
[ -n "$REGION" ] || { echo "AWS_REGION을 정해 주세요" >&2; exit 2; }

log() { echo "[$(basename "$0")] $*" >&2; }
die() { log "오류: $*"; exit 1; }

# aws_ <DRY_RUN일 때 돌려줄 가짜 출력> <aws 인자...>
# DRY_RUN=1이면 aws를 부르지 않고 명령만 출력한다.
aws_() {
  local fake=$1; shift
  if [ "$DRY_RUN" = 1 ]; then
    echo "+ aws --region $REGION $*" >&2
    if [ -n "$fake" ]; then printf '%s\n' "$fake"; fi
  else
    command aws --region "$REGION" "$@"
  fi
}

nap() { if [ "$DRY_RUN" != 1 ]; then sleep "$1"; fi; }

# find_instances <역할|""> <가짜 출력>: 이 프로젝트 태그가 붙은 살아 있는 인스턴스 ID. RUN_ID가 있으면 그 실행만.
find_instances() {
  local f=("Name=tag:project,Values=$PROJECT_TAG" "Name=instance-state-name,Values=pending,running,stopping,stopped,shutting-down")
  if [ -n "$1" ]; then f+=("Name=tag:role,Values=$1"); fi
  if [ -n "${RUN_ID:-}" ]; then f+=("Name=tag:run-id,Values=$RUN_ID"); fi
  aws_ "$2" ec2 describe-instances --filters "${f[@]}" --query 'Reservations[].Instances[].InstanceId' --output text
}

# ssm_run <인스턴스> <스크립트> <가짜 stdout> [제한 초]: 스크립트를 SSM으로 돌리고 stdout을 출력한다.
ssm_run() {
  local id=$1 script=$2 fake=$3 limit=${4:-900} b64 params cid st waited=0
  b64=$(printf 'set -euo pipefail\n%s' "$script" | base64 | tr -d '\n')
  params=$(printf '{"commands":["echo %s | base64 -d | bash"],"executionTimeout":["%s"]}' "$b64" "$limit")
  cid=$(aws_ cmd-0000 ssm send-command --instance-ids "$id" --document-name AWS-RunShellScript \
    --parameters "$params" --query Command.CommandId --output text)
  while :; do
    st=$(aws_ Success ssm get-command-invocation --command-id "$cid" --instance-id "$id" \
      --query Status --output text 2>/dev/null || echo Pending)
    case $st in
      Success) break ;;
      Pending|InProgress|Delayed) ;;
      *) die "SSM 명령 실패($st): $cid" ;;
    esac
    waited=$((waited + 5))
    [ "$waited" -le $((limit + 60)) ] || die "SSM 명령 시간 초과: $cid"
    nap 5
  done
  aws_ "$fake" ssm get-command-invocation --command-id "$cid" --instance-id "$id" \
    --query StandardOutputContent --output text
}

# 앱(compose의 DATA_*, SEED)과 k6(PROPERTIES, REGIONS, SEED)가 같은 데이터를 보도록 한 곳에서 정한다.
# 나머지 k6 변수의 기본값은 lab 시나리오의 기본값과 같다(Scenario.kt, load/browse.js).
DATA_PROPERTIES=5000
DATA_REGIONS=10
SEED=20261129
