#!/usr/bin/env bash
# 두 앱 공통 진입점.
# 1) SUPPLIERS(쉼표로 나눈 공급사 ID, 예: S1,S2)에 든 프로필만 /tmp/suppliers에 복사해 쓴다.
#    프로필 파일 이름은 `<공급사 ID>.yaml`이다. 비어 있으면 마운트된 프로필을 모두 쓴다.
# 2) 값이 빈 환경 변수는 지워서 앱의 기본값이 쓰이게 한다(예: DATA_REGIONS 미지정).
set -euo pipefail

SRC=${PROFILES_SRC:-/etc/suppliers}
DST=/tmp/suppliers
mkdir -p "$DST"
if [ -n "${SUPPLIERS:-}" ]; then
  IFS=',' read -ra ids <<< "$SUPPLIERS"
  for id in "${ids[@]}"; do
    [ -f "$SRC/$id.yaml" ] || { echo "[entrypoint] 공급사 프로필이 없음: $SRC/$id.yaml" >&2; exit 1; }
    cp "$SRC/$id.yaml" "$DST/"
  done
else
  cp "$SRC"/*.yaml "$DST/"
fi
export METASEARCHLAYER_CONFIG_SUPPLIERS_DIR=$DST METASEARCHLAYER_MOCKSUPPLIER_SUPPLIERS_DIR=$DST

for v in $(compgen -e | grep -E '^(METASEARCHLAYER_|SPRING_)'); do
  [ -n "${!v}" ] || unset "$v"
done

# shellcheck disable=SC2086
exec java $JAVA_OPTS -jar /opt/app.jar
