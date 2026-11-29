// 노출 점검의 순수 로직. 정답(공급사 중 하나라도 팔 수 있는 숙소 집합)과 리스트에 가격이 붙어 나온 숙소 집합을 견준다.
// DOM과 fetch를 모른다. 정답 응답은 { propertyIds: [...] } 모양이다(mock 공급사 /admin/truth/bookable).

export const TRUTH_PATH = '/truth/bookable';
export const MAX_PAGES = 1000;

// 정답 질의 주소. 파라미터 이름은 mock 쪽 이름(checkIn)이다.
export function truthUrl({ region, checkin, nights, adults, children }) {
  const q = new URLSearchParams({ region, checkIn: checkin, nights, adults, children: children ?? 0 });
  return `${TRUTH_PATH}?${q}`;
}

// 응답 본문 -> Set. 모양이 다르면 던진다.
export function parseTruth(body) {
  if (!body || !Array.isArray(body.propertyIds)) throw new Error('정답 응답 형식이 아닙니다');
  return new Set(body.propertyIds);
}

// 커서가 없을 때까지 페이지를 넘겨 가격이 붙은 숙소 ID를 모은다. fetchPage(cursor) -> { items, nextCursor }.
// 같은 커서가 다시 나오거나 MAX_PAGES를 넘으면 멈추고 truncated로 알린다.
// isCancelled()가 참이면 다음 페이지를 요청하지 않고 cancelled로 끝낸다(화면을 떠난 뒤 숨은 요청이 측정에 섞이지 않게).
export async function collectListed(fetchPage, { onProgress = () => {}, maxPages = MAX_PAGES, isCancelled = () => false } = {}) {
  const listed = new Set();
  const seen = new Set();
  let cursor = null;
  let pages = 0;
  for (;;) {
    if (isCancelled()) return { listed, pages, truncated: false, cancelled: true };
    const data = await fetchPage(cursor);
    pages++;
    for (const item of data.items || []) if (item && item.price) listed.add(item.propertyId);
    onProgress({ pages, listed: listed.size });
    const next = data.nextCursor;
    if (next === null || next === undefined) return { listed, pages, truncated: false, cancelled: false };
    if (seen.has(next) || pages >= maxPages) return { listed, pages, truncated: true, cancelled: false };
    seen.add(next);
    cursor = next;
  }
}

// 노출률 = 겹친 수 / 정답 수. 정답이 비면 분모가 0이라 null이다.
export function computeCoverage(truth, listed) {
  const hit = [...truth].filter((id) => listed.has(id));
  const missed = [...truth].filter((id) => !listed.has(id));
  const extra = [...listed].filter((id) => !truth.has(id));
  return {
    truth: truth.size,
    listed: listed.size,
    hit: hit.length,
    missed,
    extra,
    ratio: truth.size === 0 ? null : hit.length / truth.size,
  };
}

export function ratioText(ratio) {
  return ratio === null || ratio === undefined ? '—' : `${(ratio * 100).toFixed(1)}%`;
}

// 상세 응답에 판매 가능한 요금이 하나라도 있는가.
export function hasSellable(detail) {
  return Boolean(detail && Array.isArray(detail.suppliers) && detail.suppliers.some(
    (s) => s.available !== false && Array.isArray(s.rooms) && s.rooms.some((r) => r.options && r.options.length > 0)));
}

// 상세 화면의 정답 대조. truth가 없으면(질의 전, 지역 모름) null.
export function detailCheck(truth, propertyId, detail) {
  if (!truth || !detail) return null;
  const inTruth = truth.has(propertyId);
  const sellable = hasSellable(detail);
  const match = inTruth === sellable;
  let reason = null;
  if (!match) reason = inTruth ? '낡은 저장값이거나 아직 수집 전일 수 있음' : '그사이 품절됐거나 낡은 저장값일 수 있음';
  return { inTruth, sellable, match, reason };
}
