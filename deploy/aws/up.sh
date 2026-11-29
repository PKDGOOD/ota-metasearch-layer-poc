#!/usr/bin/env bash
# 서버 둘(app, load)을 띄운다. 사용법과 환경 변수는 README.md. DRY_RUN=1이면 aws를 부르지 않는다.
source "$(dirname "$0")/common.sh"

HERE=$(cd "$(dirname "$0")" && pwd)
INSTANCE_PROFILE=${INSTANCE_PROFILE:-}          # SSM 접속용 인스턴스 프로파일 이름(미리 만들어 둔 것)
APP_TYPE=${APP_TYPE:-m6i.xlarge}                # 4 vCPU 16GiB
LOAD_TYPE=${LOAD_TYPE:-c6i.large}               # 2 vCPU 4GiB
TTL_MINUTES=${TTL_MINUTES:-240}                 # 이 시간 뒤 서버가 스스로 꺼지고 삭제된다
REPO_URL=${REPO_URL:-$(git -C "$HERE" remote get-url origin 2>/dev/null || true)}
COMMIT=${COMMIT:-$(git -C "$HERE" rev-parse origin/main 2>/dev/null || true)}
K6_VERSION=${K6_VERSION:-$(k6 version 2>/dev/null | sed -n 's/^k6 v\([0-9.]*\).*/\1/p')}
ALLOW_CIDR=${ALLOW_CIDR:-}                      # 비우면 이 머신의 공인 IP /32
RUN_ID=${RUN_ID:-$(date -u +%Y%m%d-%H%M%S)}

if [ -z "$INSTANCE_PROFILE" ]; then
  [ "$DRY_RUN" = 1 ] || die "INSTANCE_PROFILE이 필요합니다(README 참고)"
  INSTANCE_PROFILE=dry-run-profile
fi
[[ $TTL_MINUTES =~ ^[0-9]+$ ]] && [ "$TTL_MINUTES" -ge 30 ] && [ "$TTL_MINUTES" -le 480 ] || die "TTL_MINUTES는 30 ~ 480"
REPO_URL=${REPO_URL/#git@github.com:/https://github.com/}
[[ $REPO_URL =~ ^https://[A-Za-z0-9./_-]+$ ]] || die "REPO_URL은 공개 저장소의 https 주소여야 합니다: '$REPO_URL'"
[[ $COMMIT =~ ^[0-9a-f]{40}$ ]] || die "COMMIT은 푸시된 커밋의 40자리 SHA여야 합니다: '$COMMIT'"
[[ $K6_VERSION =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "K6_VERSION을 정해 주세요(예: 1.0.0)"
if [ -z "$ALLOW_CIDR" ]; then
  if [ "$DRY_RUN" = 1 ]; then
    ALLOW_CIDR=203.0.113.10/32   # 문서용 예시 주소
  else
    ALLOW_CIDR="$(curl -fsS https://checkip.amazonaws.com | tr -d '[:space:]')/32"
  fi
fi
[[ $ALLOW_CIDR =~ ^[0-9.]+/[0-9]+$ ]] || die "ALLOW_CIDR 형식 오류: $ALLOW_CIDR"
[ "${ALLOW_CIDR#*/}" -ge 24 ] || die "ALLOW_CIDR는 /24 이상(좁은 범위)이어야 합니다. 0.0.0.0/0 금지: $ALLOW_CIDR"

TAGS="{Key=project,Value=$PROJECT_TAG},{Key=run-id,Value=$RUN_ID},{Key=ttl,Value=$TTL_MINUTES}"
tmp=$(mktemp -d)
cleanup() { rc=$?; rm -rf "$tmp"; [ $rc -eq 0 ] || log "실패했습니다. 만든 것이 남았을 수 있으니 ./down.sh로 지우세요"; }
trap cleanup EXIT

user_data() { # <역할>. 끼워 넣는 값은 위에서 형식을 검사했다.
  cat <<UD
#!/bin/bash
set -euxo pipefail
exec > >(tee -a /var/log/mvp-init.log) 2>&1
trap 'touch /var/lib/mvp-failed' ERR
shutdown -h +$TTL_MINUTES "ttl $TTL_MINUTES min"
export DEBIAN_FRONTEND=noninteractive
apt-get update -y
apt-get install -y git curl docker.io docker-compose-v2
git clone $REPO_URL /opt/app
git -C /opt/app checkout --detach $COMMIT
cd /opt/app
UD
  if [ "$1" = app ]; then
    echo "DATA_PROPERTIES=$DATA_PROPERTIES DATA_REGIONS=$DATA_REGIONS SEED=$SEED docker compose -f deploy/compose.yaml --profile demo up -d --build --wait"
  else
    echo "curl -fsSL https://github.com/grafana/k6/releases/download/v$K6_VERSION/k6-v$K6_VERSION-linux-amd64.tar.gz | tar -xz -C /usr/local/bin --strip-components=1 --wildcards '*/k6'"
    echo 'k6 version'
  fi
  echo 'touch /var/lib/mvp-ready'
}

launch() { # <역할> <타입> <user-data 파일>
  aws_ "i-fake$1" ec2 run-instances --count 1 --image-id "$AMI" --instance-type "$2" --subnet-id "$SUBNET" \
    --security-group-ids "$SG_ID" --iam-instance-profile "Name=$INSTANCE_PROFILE" --associate-public-ip-address \
    --instance-initiated-shutdown-behavior terminate --metadata-options HttpTokens=required,HttpEndpoint=enabled \
    --block-device-mappings 'DeviceName=/dev/sda1,Ebs={VolumeSize=40,VolumeType=gp3,DeleteOnTermination=true}' \
    --user-data "file://$3" \
    --tag-specifications "ResourceType=instance,Tags=[$TAGS,{Key=role,Value=$1},{Key=Name,Value=metasearch-layer-$1}]" "ResourceType=volume,Tags=[$TAGS,{Key=role,Value=$1},{Key=Name,Value=metasearch-layer-$1}]" \
    --query 'Instances[0].InstanceId' --output text
}

wait_ready() { # <인스턴스>: SSM 연결과 user-data 완료를 기다린다(최대 약 40분)
  local i st=""
  for i in $(seq 1 40); do
    st=$(aws_ Online ssm describe-instance-information --filters "Key=InstanceIds,Values=$1" \
      --query 'InstanceInformationList[0].PingStatus' --output text 2>/dev/null || true)
    if [ "$st" = Online ]; then break; fi
    nap 10
  done
  [ "$st" = Online ] || die "SSM에 연결되지 않음: $1 (인스턴스 프로파일 권한을 확인)"
  for i in $(seq 1 80); do
    st=$(ssm_run "$1" 'if [ -f /var/lib/mvp-failed ]; then echo failed; elif [ -f /var/lib/mvp-ready ]; then echo ready; else echo wait; fi' ready 60)
    if [ "$st" = ready ]; then return 0; fi
    [ "$st" != failed ] || die "user-data 실패: $1 (SSM으로 /var/log/mvp-init.log 확인)"
    nap 30
  done
  die "user-data가 40분 안에 끝나지 않음: $1"
}

if [ -n "${SUBNET_ID:-}" ]; then
  # 보안 그룹은 서브넷이 속한 VPC에 만든다
  SUBNET=$SUBNET_ID
  VPC=$(aws_ vpc-fake ec2 describe-subnets --subnet-ids "$SUBNET" --query 'Subnets[0].VpcId' --output text)
else
  VPC=$(aws_ vpc-fake ec2 describe-vpcs --filters Name=isDefault,Values=true --query 'Vpcs[0].VpcId' --output text)
  SUBNET=$(aws_ subnet-fake ec2 describe-subnets --filters "Name=vpc-id,Values=$VPC" Name=default-for-az,Values=true \
    --query 'Subnets[0].SubnetId' --output text)
fi
[ "$VPC" != None ] && [ "$SUBNET" != None ] || die "기본 VPC나 서브넷이 없습니다. SUBNET_ID를 주세요"
AMI=$(aws_ ami-fake ssm get-parameter --name /aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id \
  --query Parameter.Value --output text)

SG_ID=$(aws_ sg-fake ec2 create-security-group --group-name "metasearch-layer-$RUN_ID" --description "metasearch-layer mvp $RUN_ID" \
  --vpc-id "$VPC" --tag-specifications "ResourceType=security-group,Tags=[$TAGS,{Key=Name,Value=metasearch-layer-sg}]" --query GroupId --output text)
# 들어오는 규칙: 실행하는 사람의 IP의 8080, 8088과 같은 보안 그룹끼리의 통신뿐. SSH 포트는 없다.
aws_ "" ec2 authorize-security-group-ingress --group-id "$SG_ID" --ip-permissions \
  "IpProtocol=tcp,FromPort=8080,ToPort=8080,IpRanges=[{CidrIp=$ALLOW_CIDR}]" \
  "IpProtocol=tcp,FromPort=8088,ToPort=8088,IpRanges=[{CidrIp=$ALLOW_CIDR}]" \
  "IpProtocol=-1,UserIdGroupPairs=[{GroupId=$SG_ID}]" >/dev/null
open=$(aws_ "$ALLOW_CIDR" ec2 describe-security-groups --group-ids "$SG_ID" \
  --query 'SecurityGroups[0].IpPermissions[].IpRanges[].CidrIp' --output text | tr '\t' '\n' | sort -u)
[ "$open" = "$ALLOW_CIDR" ] || die "보안 그룹의 공개 범위가 예상과 다릅니다: $open"

user_data app > "$tmp/app.sh"
user_data load > "$tmp/load.sh"
APP_ID=$(launch app "$APP_TYPE" "$tmp/app.sh")
LOAD_ID=$(launch load "$LOAD_TYPE" "$tmp/load.sh")
log "run-id=$RUN_ID app=$APP_ID load=$LOAD_ID, ${TTL_MINUTES}분 뒤 자동 종료"
aws_ "" ec2 wait instance-running --instance-ids "$APP_ID" "$LOAD_ID"
wait_ready "$APP_ID"
wait_ready "$LOAD_ID"

APP_IP=$(aws_ 203.0.113.20 ec2 describe-instances --instance-ids "$APP_ID" --query 'Reservations[0].Instances[0].PublicIpAddress' --output text)
echo "RUN_ID=$RUN_ID"
echo "데모: http://$APP_IP:8088/   앱: http://$APP_IP:8080/ (접속 허용: $ALLOW_CIDR)"
echo "다음: RUN_ID=$RUN_ID ./measure.sh"
