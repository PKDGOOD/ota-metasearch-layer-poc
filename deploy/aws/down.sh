#!/usr/bin/env bash
# project 태그가 붙은 인스턴스와 보안 그룹을 지우고 남은 것이 없는지 확인한다(verify-clean).
# RUN_ID를 주면 그 실행만 지운다. 태그가 없는 리소스는 건드리지 않는다.
source "$(dirname "$0")/common.sh"

filter=("Name=tag:project,Values=$PROJECT_TAG")
if [ -n "${RUN_ID:-}" ]; then filter+=("Name=tag:run-id,Values=$RUN_ID"); fi

ids=$(find_instances "" "i-fakeapp i-fakeload")
if [ -n "$ids" ] && [ "$ids" != None ]; then
  log "인스턴스 종료: $ids"
  # shellcheck disable=SC2086
  aws_ "" ec2 terminate-instances --instance-ids $ids --query 'TerminatingInstances[].InstanceId' --output text
  # shellcheck disable=SC2086
  aws_ "" ec2 wait instance-terminated --instance-ids $ids
fi

sgs=$(aws_ "sg-fake" ec2 describe-security-groups --filters "${filter[@]}" --query 'SecurityGroups[].GroupId' --output text)
for sg in $sgs; do
  # 인스턴스가 사라진 직후에는 네트워크 인터페이스 해제가 늦어 실패할 수 있어 재시도한다
  for i in 1 2 3 4 5 6 7 8 9 10; do
    if aws_ "" ec2 delete-security-group --group-id "$sg"; then break; fi
    [ "$i" -lt 10 ] || die "보안 그룹을 지우지 못함: $sg"
    nap 10
  done
done

# verify-clean: 태그가 붙은 것이 하나도 남지 않아야 한다
left_i=$(find_instances "" "")
left_sg=$(aws_ "" ec2 describe-security-groups --filters "${filter[@]}" --query 'SecurityGroups[].GroupId' --output text)
left_vol=$(aws_ "" ec2 describe-volumes --filters "${filter[@]}" --query 'Volumes[].VolumeId' --output text)
if [ -n "$left_i$left_sg$left_vol" ]; then
  die "남은 리소스: 인스턴스[$left_i] 보안그룹[$left_sg] 볼륨[$left_vol]"
fi
log "verify-clean 통과: 남은 리소스 없음"
