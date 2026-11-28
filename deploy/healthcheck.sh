#!/usr/bin/env bash
# 이미지에 curl이 없어 bash의 /dev/tcp로 헬스 엔드포인트를 확인한다. 사용: healthcheck.sh <포트>
exec 3<>"/dev/tcp/localhost/$1" || exit 1
printf 'GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n' >&3
grep -q '"status":"UP"' <&3
