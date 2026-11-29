#!/bin/sh
# results/ 아래 실행 디렉터리를 훑어 results/index.json을 만든다(docs/demo-design.md 3.2).
# summary.json 또는 sweep.csv가 있는 디렉터리만 담는다.
# 사용: demo/scripts/make-results-index.sh [결과 디렉터리, 기본 results]
set -eu
dir="${1:-results}"
[ -d "$dir" ] || { echo "결과 디렉터리가 없습니다: $dir" >&2; exit 1; }
tmp="$dir/index.json.tmp"
{
  printf '{"runs":['
  first=1
  for d in $(ls "$dir"); do
    [ -d "$dir/$d" ] || continue
    [ -f "$dir/$d/summary.json" ] || [ -f "$dir/$d/sweep.csv" ] || continue
    [ "$first" = 1 ] || printf ','
    printf '"%s"' "$d"
    first=0
  done
  printf ']}\n'
} > "$tmp"
mv "$tmp" "$dir/index.json"
cat "$dir/index.json"
