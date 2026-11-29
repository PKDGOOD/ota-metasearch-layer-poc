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

// ---- 2단계(08 문서 3.1) ----

export const PARTNER_PROPERTY_COUNT = 20;
export const STARS_ALL = [1, 2, 3, 4, 5];
export const MIN_REVIEW_VALUES = [3.0, 3.5, 4.0, 4.5];

// 평균이 meanMs인 지수 분포. 평균의 10배와 남은 시간 중 작은 값에서 자른다. (밀리초)
// truncated는 남은 실행 시간 때문에 잘렸다는 뜻이다(평균의 10배에서 잘린 것은 아니다). 잘린 머무름은 결제 확인으로 이어지지 않는다.
export function dwellDraw(meanMs, remainingMs, rand = Math.random) {
  const raw = -meanMs * Math.log(1 - rand());
  const natural = Math.min(raw, 10 * meanMs);
  return { ms: Math.max(0, Math.floor(Math.min(natural, remainingMs))), truncated: natural > remainingMs };
}

export function dwellMs(meanMs, remainingMs, rand = Math.random) {
  return dwellDraw(meanMs, remainingMs, rand).ms;
}

// 머무름의 다음 걸음. 마감(벽시계)까지 남은 시간으로 정한다: 0 이하면 쉬지도 다시 부르지도 않고,
// repollMs보다 짧으면 남은 만큼 쉬고 끝나며, 아니면 repollMs 쉬고 다시 부른다. 응답 시간은 남은 시간에서 빠진다.
export function nextRepoll(deadlineMs, nowMs, repollMs) {
  const left = deadlineMs - nowMs;
  if (left <= 0) return { sleepMs: 0, poll: false };
  if (left < repollMs) return { sleepMs: left, poll: false };
  return { sleepMs: repollMs, poll: true };
}

// X-Debug-Listed: <supplierId>|<totalMinor>|<confirmedAtMs>|<경과 ms>. 앞의 셋은 리스트 응답의 price 그대로.
export function listedHeader(price, elapsedMs) {
  return `${price.supplierId}|${price.totalMinor}|${price.confirmedAtMs}|${Math.max(0, Math.floor(elapsedMs))}`;
}

// 상세 응답(06 문서 4절)에서 팔 수 있는 옵션을 모두 편다.
export function sellableOptions(detail) {
  const out = [];
  if (!detail) return out;
  for (const s of detail.suppliers || []) {
    if (s.available === false) continue;
    for (const room of s.rooms || []) {
      for (const o of room.options || []) {
        out.push({
          supplierId: s.supplierId, propertyId: detail.propertyId, roomTypeId: room.roomTypeId,
          optionId: o.optionId, rateType: o.rateType, totalMinor: o.totalMinor,
        });
      }
    }
  }
  return out;
}

function cmp(a, b) {
  return a < b ? -1 : a > b ? 1 : 0;
}

function cheaper(a, b) {
  return a.totalMinor - b.totalMinor || cmp(a.supplierId, b.supplierId) || cmp(a.optionId, b.optionId);
}

// 팔 수 있는 옵션 중 가장 싼 것. 같으면 supplierId, optionId 순. 없으면 null.
export function pickRoom(detail) {
  const all = sellableOptions(detail);
  return all.length === 0 ? null : all.sort(cheaper)[0];
}

// refreshed에서 같은 roomTypeId의 가장 싼 옵션, 없으면 전체에서 가장 싼 옵션. 팔 수 있는 옵션이 없으면 null.
export function pickRefreshed(refreshed, roomTypeId) {
  const all = sellableOptions(refreshed);
  if (all.length === 0) return null;
  const same = all.filter((o) => o.roomTypeId === roomTypeId);
  return (same.length > 0 ? same : all).sort(cheaper)[0];
}

// [0, total)에서 중복 없이 count개(total이 더 작으면 total개)를 고르게 뽑아 `p` + 6자리로.
export function pickPartnerProperties(total, count = PARTNER_PROPERTY_COUNT, rand = Math.random) {
  const n = Math.min(count, total);
  const swapped = new Map();
  const out = [];
  for (let i = 0; i < n; i++) {
    const j = i + Math.floor(rand() * (total - i));
    const vj = swapped.has(j) ? swapped.get(j) : j;
    const vi = swapped.has(i) ? swapped.get(i) : i;
    swapped.set(j, vi);
    out.push(`p${String(vj).padStart(6, '0')}`);
  }
  return out;
}

// 서버 간 조회의 임의 조합(설계 T3): 체크인 내일 ~ 180일 뒤, 박수 1 ~ 7, 인원 고르게
export function partnerStay(today, rand = Math.random) {
  const base = Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate());
  const occ = STAY_OCCUPANCIES[Math.floor(rand() * STAY_OCCUPANCIES.length)];
  return {
    checkin: isoDate(new Date(base + (1 + Math.floor(rand() * 180)) * 86400000)),
    nights: 1 + Math.floor(rand() * 7),
    adults: occ[0],
    children: occ[1],
  };
}

// partner 시나리오의 초당 도착 수: 리스트 요청 수 × 비율 ÷ (1 − 비율)
export function partnerRps(listRps, scrollMean, ratio) {
  return ratio > 0 ? (listRps * scrollMean * ratio) / (1 - ratio) : 0;
}

// 필터 하나: stars, minReview, subRegion 중 하나 이상(고르게)을 고른다. subRegion은 해당 지역의 하위 지역
// `<regionId>-sNN` 하나이고 1 ~ subRegionMax에서 뽑는다(01 문서: 모든 지역에 `-s01`은 있다).
export function pickFilter(region, subRegionMax = 1, rand = Math.random) {
  const filter = {};
  const mask = 1 + Math.floor(rand() * 7);
  if (mask & 1) {
    const starsMask = 1 + Math.floor(rand() * 31);
    filter.stars = STARS_ALL.filter((_, i) => starsMask & (1 << i));
  }
  if (mask & 2) filter.minReview = MIN_REVIEW_VALUES[Math.floor(rand() * MIN_REVIEW_VALUES.length)];
  if (mask & 4) filter.subRegion = `${region}-s${String(1 + Math.floor(rand() * subRegionMax)).padStart(2, '0')}`;
  return filter;
}

export function filterQuery(filter) {
  let q = '';
  if (filter && filter.stars) q += `&stars=${filter.stars.join(',')}`;
  if (filter && filter.minReview !== undefined) q += `&minReview=${filter.minReview.toFixed(1)}`;
  if (filter && filter.subRegion) q += `&subRegion=${filter.subRegion}`;
  return q;
}

// 리스트 요청의 page 태그. page는 1부터.
export function pageBucket(page) {
  return page === 1 ? '1' : page <= 10 ? '2-10' : '11+';
}
