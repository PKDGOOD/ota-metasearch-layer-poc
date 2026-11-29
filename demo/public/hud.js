// 화면 오른쪽 아래에 떠 있는 실시간 성능 창. 계기판처럼 /prom/ 질의만 쓰고, 읽지 못한 값은 "—"로 둔다.
import { promUrl, parseVector } from './meter-logic.js';
import { getLastCoverage } from './coverage-state.js';
import { HUD_QUERIES, HUD_INTERVAL_MS, hudModel } from './hud-logic.js';

const LABEL_KEYS = { supplierOk: 'sid', supplierLimit: 'sid', requestsByUri: 'uri' };
const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

async function read(fetchFn, name) {
  const res = await fetchFn(promUrl(HUD_QUERIES[name]));
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return parseVector(await res.json(), LABEL_KEYS[name] || null);
}

function bodyHtml(m) {
  const rows = m.suppliers.length
    ? m.suppliers.map((s) => `<div class="hud-sup"><span>${esc(s.id)}</span><i style="width:${(s.percent * 0.6).toFixed(0)}px"></i><b>${esc(s.text)}/초</b>${s.limitText === null ? '' : `<small>한도 ${esc(s.limitText)}/초</small>`}</div>`).join('')
    : '<div class="hud-sup"><span>—</span></div>';
  return `<div class="hud-row"><span>손님 요청</span><b>${esc(m.requests)}/초</b></div>
    <div class="hud-row"><span>기존 구조라면</span><b class="hud-${m.legacy.tone}">${esc(m.legacy.text)}/초</b></div>
    <div class="hud-row hud-sub"><span>한도 합 ${esc(m.legacy.limitText)}/초의</span><b class="hud-${m.legacy.tone}">${esc(m.legacy.timesText)}</b></div>
    <div class="hud-label">실제 공급사 호출 (성공)</div>${rows}
    <div class="hud-row"><span>노출률(최근 점검)</span><b>${esc(m.coverage)}</b></div>
    <div class="hud-row"><span>리스트 p95</span><b>${esc(m.listP95)} ms</b></div>
    <div class="hud-row"><span>오류율 (5xx)</span><b class="hud-${m.errorTone}">${esc(m.errorRate)}%</b></div>
    <div class="hud-row"><span>한도 초과 거절</span><b class="hud-${m.overLimitTone}">${esc(m.overLimit)}</b></div>
    <div class="hud-row"><span>탐색 중 공급사 호출</span><b class="hud-${m.onBrowseTone}">${esc(m.onBrowse)}</b></div>`;
}

export function startHud(root, { fetchFn = fetch.bind(globalThis), setTimer = setInterval, clearTimer = clearInterval } = {}) {
  let stopped = false;
  let collapsed = false;
  root.innerHTML = `<div class="hud-head"><b>LIVE</b><button type="button" id="hud-toggle" aria-expanded="true">접기</button></div><div class="hud-body" id="hud-body"></div>`;
  const body = root.querySelector('#hud-body');
  const toggle = root.querySelector('#hud-toggle');
  toggle.addEventListener('click', () => {
    collapsed = !collapsed;
    body.hidden = collapsed;
    toggle.textContent = collapsed ? '펴기' : '접기';
    toggle.setAttribute('aria-expanded', String(!collapsed));
  });

  async function tick() {
    const names = Object.keys(HUD_QUERIES);
    const settled = await Promise.allSettled(names.map((n) => read(fetchFn, n)));
    if (stopped) return;
    const points = Object.fromEntries(names.map((n, i) => [n, settled[i].status === 'fulfilled' ? settled[i].value : null]));
    body.innerHTML = bodyHtml(hudModel(points, getLastCoverage()));
  }
  tick();
  const id = setTimer(tick, HUD_INTERVAL_MS);
  return () => { stopped = true; clearTimer(id); };
}
