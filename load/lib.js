// browse.js가 쓰는 순수 함수들. k6와 node 양쪽에서 돈다.
// 조합 후보 목록은 lab의 StayUniverse(Kotlin)와 같은 알고리즘이어야 한다. 바꾸면 양쪽을 함께 바꾼다.

export const STAY_OCCUPANCIES = [[2, 0], [1, 0], [2, 1], [3, 0]];

// mulberry32. 32비트 정수 연산만 쓴다.
export function mulberry32(seed) {
  let a = seed >>> 0;
  return function () {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function isoDate(d) {
  return d.toISOString().slice(0, 10);
}

// 체크인 오늘 + 1 ~ 60일, 박수 1 ~ 3, 인원 STAY_OCCUPANCIES에서. 순서가 곧 인기 순위다(0이 가장 인기).
export function buildStayUniverse(seed, size, today) {
  const rand = mulberry32(seed);
  const base = Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate());
  const out = [];
  for (let i = 0; i < size; i++) {
    const offset = 1 + Math.floor(rand() * 60);
    const nights = 1 + Math.floor(rand() * 3);
    const occ = STAY_OCCUPANCIES[Math.floor(rand() * STAY_OCCUPANCIES.length)];
    out.push({ checkin: isoDate(new Date(base + offset * 86400000)), nights, adults: occ[0], children: occ[1] });
  }
  return out;
}

// 순위 i(0부터)의 가중치가 1/(i+1)^s인 누적 분포
export function zipfCdf(n, s) {
  const cdf = [];
  let sum = 0;
  for (let i = 0; i < n; i++) {
    sum += 1 / Math.pow(i + 1, s);
    cdf.push(sum);
  }
  return cdf.map((v) => v / sum);
}

export function pickIndex(cdf, u = Math.random()) {
  let lo = 0;
  let hi = cdf.length - 1;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (cdf[mid] < u) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

export function parseDurationSec(text) {
  const m = String(text).match(/^(\d+)(ms|s|m|h)$/);
  if (!m) throw new Error(`DURATION 형식이 아님: ${text}`);
  return parseInt(m[1], 10) * { ms: 0.001, s: 1, m: 60, h: 3600 }[m[2]];
}

// k6의 rate는 timeUnit당 정수 도착 수다. 도착률이 낮아도 반올림 오차가 5% 안이 되도록(rate >= 10)
// timeUnit(초)을 늘린다. 기본 100초.
export function rateUnitSec(minRps) {
  let unit = 100;
  while (minRps * unit < 10 && unit < 1e9) unit *= 10;
  return unit;
}

export function arrivalRate(rps, unit) {
  return Math.max(1, Math.round(rps * unit));
}

// 지역 ID의 표기. WP A의 SeedCatalog(`"rg%03d"`)와 01 문서 예시("rg017")에 맞춘다. 1000번 이상이면 자릿수가 늘어난다.
export function regionId(index, prefix = 'rg') {
  return `${prefix}${String(index).padStart(3, '0')}`;
}
