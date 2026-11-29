import { buildQuery } from './api.js';
import { detailCheck, parseTruth, truthUrl } from './coverage-logic.js';
import { fakeName, fakeProperty, photoUri } from './fake-logic.js';
import { ageText, formatPrice } from './list-logic.js';
import { createChangeTracker, createPoller, flattenOptions, listedDiff, optionKey, refetchBadge, secondsUntil, selectionParams } from './detail-logic.js';

const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

// 공급사별 블록. 상세와 결제 진입의 refreshed가 같이 쓴다. changed는 방금 바뀐 옵션 키, traces는 바뀌기 전 금액.
export function suppliersHtml(detail, { changed = new Set(), traces = new Map(), selectable = true, now = Date.now() } = {}) {
  if (!detail.suppliers || detail.suppliers.length === 0) return '<p class="hint">저장된 가격이 없습니다</p>';
  return detail.suppliers.map((s) => {
    const badge = refetchBadge(s.refetch);
    const rooms = s.available === false || s.rooms.length === 0
      ? '<p class="hint">품절</p>'
      : s.rooms.map((r) => `<div class="room"><div>${esc(r.roomTypeId)}</div>${r.options.map((o) => {
        const key = optionKey(s.supplierId, r.roomTypeId, o.optionId, o.rateType);
        const trace = traces.has(key) ? `<span class="trace">(이전 ${formatPrice(traces.get(key), o.currency)})</span>` : '';
        return `<div class="option${changed.has(key) ? ' changed' : ''}">
          <span>요금 ${esc(o.rateType)} <small>${esc(o.optionId)}</small></span>
          <span class="amount">${formatPrice(o.totalMinor, o.currency)} ${trace}</span>
          ${selectable ? `<button type="button" data-select="${esc(key)}">${selectable === 'again' ? '다시 선택' : '선택'}</button>` : ''}
        </div>`;
      }).join('')}</div>`).join('');
    return `<section class="supplier">
      <div class="supplier-head"><strong>${esc(s.supplierId)}</strong>
        <span class="badge badge-${badge.tone}">${esc(badge.text)}</span>
        <span class="confirmed" data-confirmed="${Number(s.confirmedAtMs)}">확인 ${ageText(now, Number(s.confirmedAtMs))}</span></div>
      ${rooms}</section>`;
  }).join('');
}

// 상세 화면. 들어오면 한 번 부르고, 보이는 동안 30초마다 다시 불러 값을 조용히 바꾼다(FR-9).
export function renderDetail(root, { api, propertyId, params }) {
  const stay = { propertyId, checkin: params.checkin, nights: params.nights, adults: params.adults, children: params.children || 0 };
  const query = buildQuery({ checkin: stay.checkin, nights: stay.nights, adults: stay.adults, children: stay.children });
  const tracker = createChangeTracker();
  let detail = null;
  let nextAt = null;
  let elapsedMs = null;
  let error = null;
  let closed = false;

  root.innerHTML = `
    <p><a href="javascript:history.back()">&larr; 뒤로</a></p>
    <div class="detail">
      <div class="detail-photo"><img alt="" src="${photoUri(propertyId)}"></div>
      <div class="detail-side">
        <p class="chips"><span class="chip">${esc(fakeProperty(propertyId).type)}</span></p>
        <div class="detail-head"><h2 id="title">${esc(fakeName(propertyId))} <small>${esc(propertyId)}</small></h2></div>
        <p class="status" id="meta"></p>
        <p class="status" id="note"></p>
        <p class="status truth" id="truth"></p>
        <div id="suppliers"><p class="hint">불러오는 중</p></div>
      </div>
    </div>`;
  const $ = (id) => root.querySelector(id);

  function renderMeta() {
    const parts = [];
    if (elapsedMs !== null) parts.push(`응답 ${elapsedMs}ms`);
    if (nextAt !== null) parts.push(`다음 갱신 ${secondsUntil(nextAt, Date.now())}초 후`);
    $('#meta').textContent = parts.join(' · ');
  }

  function renderNote() {
    const diff = detail ? listedDiff(params.listed, detail) : null;
    const parts = [];
    if (diff) parts.push(`리스트 ${formatPrice(diff.listed, 'KRW')} -> 상세 ${formatPrice(diff.detail, 'KRW')} (${esc(diff.supplierId)})`);
    if (error) parts.push(`<span class="error">오류: ${esc(error.message)}. 이전 값을 그대로 보입니다</span>`);
    $('#note').innerHTML = parts.join(' · ');
  }

  // 정답 대조. 지역을 알 때만, 상세를 다시 받을 때마다 정답도 다시 받아 그 시각끼리 견준다.
  let truth = null;
  let truthAt = null;
  function renderTruth() {
    const el = $('#truth');
    const c = detailCheck(truth, propertyId, detail);
    if (!c) { el.textContent = ''; return; }
    const at = truthAt ? ` <small>${esc(truthAt.toLocaleTimeString())} 기준</small>` : '';
    el.innerHTML = (c.match
      ? `정답 대조 ✓ 정답 ${c.inTruth ? '있음' : '없음'} · 화면 판매 가능 요금 ${c.sellable ? '있음' : '없음'}`
      : `정답 대조 ✗ 정답 ${c.inTruth ? '있음' : '없음'} · 화면 판매 가능 요금 ${c.sellable ? '있음' : '없음'} <small>(${esc(c.reason)})</small>`) + at;
  }
  async function fetchTruth() {
    if (!params.region) return;
    try {
      const r = await fetch(truthUrl({ ...stay, region: params.region }));
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      truth = parseTruth(await r.json());
      truthAt = new Date();
    } catch { truth = null; truthAt = null; /* 정답을 못 받으면 줄을 비워 둔다 */ }
  }

  async function fetchOnce() {
    try {
      const [res] = await Promise.all([
        api.get(`/api/properties/${encodeURIComponent(propertyId)}`, { checkin: stay.checkin, nights: stay.nights, adults: stay.adults, children: stay.children }),
        fetchTruth(),
      ]);
      if (closed) return;
      error = null;
      elapsedMs = res.elapsedMs;
      detail = res.data;
      const { changed, traces } = tracker.update(detail);
      $('#title').innerHTML = `${esc(fakeName(propertyId))} <small>${esc(propertyId)}</small><span class="chips"><span class="chip">★${esc(detail.starRating)}</span><span class="chip">평점 ${esc(detail.reviewScore)}</span></span>`;
      $('#suppliers').innerHTML = suppliersHtml(detail, { changed, traces });
      renderTruth();
    } catch (e) {
      if (closed) return;
      error = e;
      elapsedMs = e.elapsedMs ?? elapsedMs;
    }
    renderMeta();
    renderNote();
  }

  $('#suppliers').addEventListener('click', (e) => {
    const key = e.target.dataset && e.target.dataset.select;
    if (!key || !detail) return;
    const option = flattenOptions(detail).find((o) => o.key === key);
    if (option) location.hash = `#/checkout?${buildQuery(selectionParams(stay, option, fakeName(propertyId)))}`;
  });

  const poller = createPoller({ fetchOnce, onSchedule: (at) => { nextAt = at; if (!closed) renderMeta(); } });
  const onVisibility = () => poller.setVisible(document.visibilityState !== 'hidden');
  document.addEventListener('visibilitychange', onVisibility);
  poller.start(document.visibilityState !== 'hidden');

  const timer = setInterval(() => {
    const now = Date.now();
    for (const el of root.querySelectorAll('[data-confirmed]')) el.textContent = `확인 ${ageText(now, Number(el.dataset.confirmed))}`;
    renderMeta();
  }, 1000);

  return () => { closed = true; poller.dispose(); document.removeEventListener('visibilitychange', onVisibility); clearInterval(timer); };
}
