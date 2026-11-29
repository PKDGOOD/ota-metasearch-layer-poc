#!/bin/sh
# results/ 아래 실행 디렉터리를 훑어 results/index.json을 만든다(docs/demo-design.md 3.2).
# summary.json 또는 sweep.csv가 있는 디렉터리만 담고, 디렉터리마다 어느 파일이 있는지 files에 적는다.
# 화면은 디렉터리 이름이 아니라 이 목록으로 결과 종류를 정한다.
# 사용: demo/scripts/make-results-index.sh [결과 디렉터리, 기본 results]
set -eu
dir="${1:-results}"
[ -d "$dir" ] || { echo "결과 디렉터리가 없습니다: $dir" >&2; exit 1; }
tmp="$dir/index.json.tmp"
runs=""
files=""
for d in $(ls "$dir"); do
  [ -d "$dir/$d" ] || continue
  has=""
  for f in summary.json sweep.csv; do
    [ -f "$dir/$d/$f" ] || continue
    has="${has:+$has,}\"$f\""
  done
  [ -n "$has" ] || continue
  runs="${runs:+$runs,}\"$d\""
  files="${files:+$files,}\"$d\":[$has]"
done
printf '{"runs":[%s],"files":{%s}}\n' "$runs" "$files" > "$tmp"
mv "$tmp" "$dir/index.json"
cat "$dir/index.json"
