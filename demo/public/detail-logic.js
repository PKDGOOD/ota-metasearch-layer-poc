// 상세 화면의 로직. DOM과 fetch를 모르는 순수 함수와 상태 기계라서 node로 시험한다(demo/test/detail-logic.test.mjs).

export const REPOLL_MS = 30000;

// 09 문서 3절의 refetch 값 -> 배지. NOT_NEEDED와 REFRESHED가 아니면 재조회를 못 한 것이다.
const BADGES = {
  NOT_NEEDED: { label: '저장값', tone: 'stored' },
  REFRESHED: { label: '방금 확인', tone: 'fresh' },
};
export function refetchBadge(refetch) {
  const known = BADGES[refetch] || { label: '저장값(재조회 못 함)', tone: 'degraded' };
  return { ...known, cause: refetch, text: `${known.label} · ${refetch}` };
}

export const optionKey = (supplierId, roomTypeId, optionId, rateType) => `${supplierId}|${roomTypeId}|${optionId}|${rateType}`;

// 상세 응답의 옵션을 펼친다. 그리기와 비교가 같은 목록을 쓴다.
export function flattenOptions(detail) {
  const out = [];
  for (const s of detail.suppliers || []) {
    for (const r of s.rooms || []) {
      for (const o of r.options || []) {
        out.push({ key: optionKey(s.supplierId, r.roomTypeId, o.optionId, o.rateType), supplierId: s.supplierId, roomTypeId: r.roomTypeId, ...o });
      }
    }
  }
  return out;
}

// 응답을 받을 때마다 update를 부른다. 금액이 바뀐 옵션(changed)과 바뀌기 전 금액 흔적(traces)을 돌려준다.
// 흔적은 같은 옵션이 또 바뀌면 직전 값으로 갈아 끼운다. 처음 받은 응답은 바뀐 것이 없다.
export function createChangeTracker() {
  let last = null;
  const traces = new Map();
  return {
    update(detail) {
      const now = new Map(flattenOptions(detail).map((o) => [o.key, o.totalMinor]));
      const changed = new Set();
      if (last) {
        for (const [key, total] of now) {
          if (last.has(key) && last.get(key) !== total) { changed.add(key); traces.set(key, last.get(key)); }
        }
      }
      last = now;
      return { changed, traces: new Map(traces) };
    },
  };
}

// 리스트에서 넘어온 가격(listed: 'S1:184000')과 상세의 같은 공급사 최저가를 비교한다. 같거나 비교할 수 없으면 null.
export function parseListed(listed) {
  const m = /^([^:]+):(\d+)$/.exec(listed || '');
  return m ? { supplierId: m[1], totalMinor: Number(m[2]) } : null;
}
export function listedDiff(listed, detail) {
  const l = parseListed(listed);
  if (!l) return null;
  const prices = flattenOptions(detail).filter((o) => o.supplierId === l.supplierId).map((o) => o.totalMinor);
  if (!prices.length) return null;
  const cheapest = Math.min(...prices);
  return cheapest === l.totalMinor ? null : { supplierId: l.supplierId, listed: l.totalMinor, detail: cheapest };
}

export function secondsUntil(targetMs, nowMs) {
  return Math.max(0, Math.ceil((targetMs - nowMs) / 1000));
}

// 보이는 동안 intervalMs마다 fetchOnce를 부른다. 시작하면 한 번 부르고, 가려지면 멈추며, 다시 보이면 바로 한 번 부른다(demo-design 2.3).
// 요청이 끝난 뒤에 다음 호출을 예약하므로 겹치지 않는다. 오류가 나도 예약은 이어진다.
export function createPoller({ fetchOnce, intervalMs = REPOLL_MS, setTimer = setTimeout, clearTimer = clearTimeout, now = Date.now, onSchedule = () => {} }) {
  let visible = true;
  let timer = null;
  let inflight = false;
  let disposed = false;

  function cancel() {
    if (timer !== null) { clearTimer(timer); timer = null; }
    onSchedule(null);
  }

  async function run() {
    if (disposed || inflight) return;
    cancel();
    inflight = true;
    try { await fetchOnce(); } catch { /* 오류 표시는 fetchOnce가 한다 */ }
    inflight = false;
    if (disposed || !visible) return;
    onSchedule(now() + intervalMs);
    timer = setTimer(() => { timer = null; run(); }, intervalMs);
  }

  return {
    start(isVisible = true) { visible = isVisible; return run(); },
    setVisible(v) {
      if (v === visible) return Promise.resolve();
      visible = v;
      if (!v) { cancel(); return Promise.resolve(); }
      return run();
    },
    dispose() { disposed = true; cancel(); },
  };
}

// 상세에서 옵션을 고르면 이 값들을 #/checkout 주소에 싣는다. name과 currency는 화면 표시용이라 quote에는 보내지 않는다.
export function selectionParams(stay, option, name = '') {
  return {
    supplierId: option.supplierId, propertyId: stay.propertyId, roomTypeId: option.roomTypeId, optionId: option.optionId, rateType: option.rateType,
    checkin: stay.checkin, nights: stay.nights, adults: stay.adults, children: stay.children || 0,
    displayedTotalMinor: option.totalMinor, currency: option.currency, name,
  };
}
