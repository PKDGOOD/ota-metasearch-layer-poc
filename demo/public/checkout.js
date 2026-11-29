import { buildQuery } from './api.js';
import { fakeName, photoUri } from './fake-logic.js';
import { formatPrice } from './list-logic.js';
import { flattenOptions, selectionParams } from './detail-logic.js';
import { suppliersHtml } from './detail.js';
import { checkedText, describeQuote, quotePayload, retryRemainingMs, validityText } from './checkout-logic.js';

const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

// 결제 진입 화면. 들어오면 곧바로 quote를 부른다. 결제 입력과 확정은 없다(demo-design 2.4).
// quote는 POST라서 api.get을 쓰지 못하고, 같은 X-Client-Id로 직접 부른다. 503 UNVERIFIED도 본문을 읽는다.
export function renderCheckout(root, { api, params }) {
  let sel = { ...params };
  let attempts = 0;
  let generation = 0;
  let last = null; // { resp, elapsedMs, receivedAt }
  let closed = false;

  root.innerHTML = `
    <p><a href="javascript:history.back()">&larr; 상세로</a></p>
    <div class="summary" id="summary"></div>
    <div class="result" id="result"><p class="hint">가격 확인 중</p></div>
    <div id="refreshed"></div>`;
  const $ = (id) => root.querySelector(id);

  function renderSummary() {
    $('#summary').innerHTML = `<img class="summary-photo" alt="" src="${photoUri(sel.propertyId || '')}">
      <div><div class="pname">${esc(sel.propertyId ? fakeName(sel.propertyId) : (sel.name || ''))} <small>${esc(sel.propertyId || '')}</small></div>
      <div>${esc(sel.supplierId)} · ${esc(sel.roomTypeId)} · 요금 ${esc(sel.rateType)}</div>
      <div>표시 금액 <b class="pprice">${esc(formatPrice(sel.displayedTotalMinor, sel.currency || 'KRW'))}</b></div>
      <div class="hint">이 화면에서 가격 확인(quote)을 ${Number(attempts)}번 불렀습니다</div></div>`;
  }

  async function quote() {
    const mine = ++generation;
    attempts++;
    last = null;
    renderSummary();
    $('#result').innerHTML = '<p class="hint"><span class="spinner"></span> 가격 확인 중</p>';
    $('#refreshed').innerHTML = '';
    const started = performance.now();
    let resp;
    try {
      const res = await fetch('/api/checkout/quote', {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Client-Id': api.clientId }, body: JSON.stringify(quotePayload(sel)),
      });
      const body = await res.json().catch(() => null);
      if (body && body.result) resp = body;
      else throw new Error(`HTTP ${res.status}${body && body.error ? ` ${body.error}` : ''}`);
    } catch (e) {
      if (mine !== generation || closed) return;
      $('#result').innerHTML = `<p class="error">오류: ${esc(e.message)}</p><button type="button" id="retry">다시 시도</button>`;
      $('#retry').addEventListener('click', quote);
      return;
    }
    if (mine !== generation || closed) return;
    last = { resp, elapsedMs: Math.round(performance.now() - started), receivedAt: Date.now() };
    renderResult();
    renderRefreshed();
  }

  function renderResult() {
    const { resp, elapsedMs } = last;
    const d = describeQuote(resp, sel.displayedTotalMinor, sel.currency || 'KRW');
    const times = resp.checkedAtMs ? `<div id="times"></div>` : '';
    const retry = resp.result === 'UNVERIFIED' ? '<button type="button" id="retry" disabled>다시 시도</button> <span id="retryin"></span>' : '';
    $('#result').innerHTML = `<div class="quote quote-${d.tone}"><strong>${esc(d.title)}</strong> <span class="hint">응답 ${Number(elapsedMs)}ms</span>
      ${d.lines.map((l) => `<div>${esc(l)}</div>`).join('')}${times}${retry}</div>`;
    const btn = $('#retry');
    if (btn) btn.addEventListener('click', quote);
    tick();
  }

  // CHANGED와 SOLD_OUT은 refreshed로 객실 목록을 한 번에 새로 그리고 다시 고르게 한다.
  function renderRefreshed() {
    const { resp } = last;
    if (!resp.refreshed) { $('#refreshed').innerHTML = ''; return; }
    $('#refreshed').innerHTML = `<h3>새로 고친 객실 (refreshed)</h3>${suppliersHtml(resp.refreshed, { selectable: 'again' })}`;
  }

  $('#refreshed').addEventListener('click', (e) => {
    const key = e.target.dataset && e.target.dataset.select;
    if (!key || !last || !last.resp.refreshed) return;
    const option = flattenOptions(last.resp.refreshed).find((o) => o.key === key);
    if (!option) return;
    sel = selectionParams(sel, option, sel.name);
    history.replaceState(null, '', `#/checkout?${buildQuery(sel)}`);
    quote();
  });

  function tick() {
    if (!last) return;
    const now = Date.now();
    const { resp, receivedAt } = last;
    const times = $('#times');
    if (times) times.textContent = `${checkedText(resp.checkedAtMs, now)} · ${validityText(resp.validUntilMs, now)}`;
    const btn = $('#retry');
    const label = $('#retryin');
    if (btn && label && resp.result === 'UNVERIFIED') {
      const wait = retryRemainingMs(receivedAt, resp.retryAfterMs, now);
      btn.disabled = wait > 0;
      label.textContent = wait > 0 ? `${Math.ceil(wait / 1000)}초 뒤에 켜집니다` : '';
    }
  }
  const timer = setInterval(tick, 500);

  quote();
  return () => { closed = true; generation++; clearInterval(timer); };
}
