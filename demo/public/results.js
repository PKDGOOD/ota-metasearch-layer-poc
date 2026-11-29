// 실험 결과 화면(demo-design 3절). results/index.json의 실행 목록을 읽어 카드, 표, 그래프로 보인다.
import { runKinds, summaryCard, parseCsv, formatCell, chooseSource } from './results-logic.js';

const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

async function fetchJson(url) {
  const res = await fetch(url);
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

function cardHtml(card) {
  const metrics = card.metrics.map((m) => `<li><span>${esc(m.label)}</span><b>${esc(m.text)}</b></li>`).join('');
  const verdicts = card.verdicts
    .map((v) => `<tr><td>${esc(v.id)}</td><td class="v-${v.pass === '통과' ? 'ok' : v.pass === '실패' ? 'ng' : 'na'}">${esc(v.pass)}</td><td>${esc(v.detail)}</td></tr>`)
    .join('');
  const duration = card.durationSec === null ? '' : ` · ${card.durationSec}초`;
  return `<section class="run"><h3>${esc(card.name)} <small>${esc(card.dirName)}${duration}</small>
    <span class="badge">${esc(card.pass)}</span></h3>
    <ul class="metrics">${metrics}</ul>
    <table><thead><tr><th>판정</th><th>결과</th><th>내용</th></tr></thead><tbody>${verdicts}</tbody></table></section>`;
}

function sweepHtml(base, dirName, csvText) {
  const { header, rows } = parseCsv(csvText);
  const head = header.map((h) => `<th>${esc(h)}</th>`).join('');
  const body = rows.map((r) => `<tr>${r.map((c) => `<td>${esc(formatCell(c))}</td>`).join('')}</tr>`).join('');
  return `<section class="run"><h3>${esc(dirName)}</h3>
    <img class="plot" alt="스윕 그래프" src="${esc(base)}/${esc(dirName)}/sweep.svg">
    <div class="scroll"><table><thead><tr>${head}</tr></thead><tbody>${body}</tbody></table></div></section>`;
}

async function loadRun(base, name, files) {
  const kinds = runKinds(files, name);
  let out = '';
  if (kinds.summary) out += cardHtml(summaryCard(name, await fetchJson(`${base}/${name}/summary.json`)));
  if (kinds.sweep) {
    const res = await fetch(`${base}/${name}/sweep.csv`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    out += sweepHtml(base, name, await res.text());
  }
  return out;
}

export function renderResults(root) {
  let closed = false;
  root.innerHTML = '<h2>실험 결과</h2><p class="hint">불러오는 중</p>';
  (async () => {
    const source = await chooseSource(fetchJson);
    if (closed) return;
    if (!source) {
      root.innerHTML = '<h2>실험 결과</h2><p class="hint">아직 결과가 없습니다. <code>lab run</code>으로 만들 수 있습니다.</p>';
      return;
    }
    const note = source.isSample ? '<p class="hint">저장소에 담긴 예시 결과(1단계)입니다. <code>results/</code>가 비어 있을 때 보입니다.</p>' : '';
    const parts = await Promise.all(source.runs.map((n) => loadRun(source.base, n, source.files).catch(() => `<p class="error">${esc(n)}을 읽지 못했습니다.</p>`)));
    if (closed) return;
    root.innerHTML = `<h2>실험 결과</h2>${note}${parts.join('')}`;
  })();
  return () => { closed = true; };
}
