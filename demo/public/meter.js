// 호출 계기판(demo-design 4.4). 5초마다 /prom/을 읽고, 읽지 못하면 계기판을 숨긴다.
import { QUERIES, promUrl, parseVector, classBars, browseStatus, listWaitRows, formatRate } from './meter-logic.js';

const INTERVAL_MS = 5000;

async function query(fetchFn, q, labelKey) {
  const res = await fetchFn(promUrl(q));
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return parseVector(await res.json(), labelKey);
}

function html({ bars, browse, waits, rejected }) {
  const rows = bars.map((b) => `<div class="bar"><span>${b.label}</span><i style="width:${b.percent}%"></i><b>${formatRate(b.value)}/초</b></div>`).join('');
  const wait = waits.length ? waits.map((w) => `${w.outcome} ${w.count}`).join(' · ') : '아직 없음';
  return `<div class="meter"><h3 class="meter-title">호출 계기판</h3>
    <div class="zero ${browse.holds ? 'ok' : 'ng'}">탐색 중 호출 <b>${browse.total}</b> ${browse.holds ? '0 유지' : '0이 아님'}</div>
    <div>공급사 호출 (등급별, 1분 평균)</div>${rows}
    <div class="hint">예산 거절(공급사 호출 아님): ${formatRate(rejected)}/초</div>
    <div class="hint">리스트 대기 결과: ${wait}</div></div>`;
}

export function startMeter(root, { fetchFn = fetch.bind(globalThis), setTimer = setInterval, clearTimer = clearInterval } = {}) {
  let stopped = false;
  async function tick() {
    try {
      const [byClass, onBrowse, listWait, noBudget] = await Promise.all([
        query(fetchFn, QUERIES.byClass, 'class'),
        query(fetchFn, QUERIES.onBrowse, null),
        query(fetchFn, QUERIES.listWait, 'outcome'),
        query(fetchFn, QUERIES.noBudget, null),
      ]);
      if (stopped) return;
      root.hidden = false;
      root.innerHTML = html({ bars: classBars(byClass), browse: browseStatus(onBrowse), waits: listWaitRows(listWait), rejected: noBudget.reduce((a, p) => a + p.value, 0) });
    } catch {
      if (!stopped) { root.hidden = true; root.innerHTML = ''; }
    }
  }
  tick();
  const id = setTimer(tick, INTERVAL_MS);
  return () => { stopped = true; clearTimer(id); };
}
