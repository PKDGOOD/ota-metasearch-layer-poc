// 실험 결과 화면의 순수 로직(demo-design 3절). DOM과 fetch를 모른다.

// 카드에 보일 핵심 지표(3.1). 1단계와 2단계의 키 집합이 달라 없는 키는 건너뛴다.
export const CARD_METRICS = [
  ['realtimeMatchRate', '실시간 일치율', 'rate'],
  ['listInclusionRate', '리스트 포함률', 'rate'],
  ['selectionFailureRate', '선택 실패율', 'rate'],
  ['supplierCallsPerSec', '공급사 호출/초', 'perSupplier'],
  ['legacyCallsPerSec', '기존 방식 호출/초', 'number'],
  ['listP95Ms', '리스트 p95(ms)', 'ms'],
  ['quoteP95Ms', '결제 확인 p95(ms)', 'ms'],
];

// index.json의 files[dir]에 적힌 파일로 결과 종류를 정한다. 디렉터리 이름은 보지 않는다.
export function runKinds(files, name) {
  const has = (files && files[name]) || [];
  return { summary: has.includes('summary.json'), sweep: has.includes('sweep.csv') };
}

// 값이 null이거나 없으면 "-".
export function formatValue(value, kind) {
  if (value === null || value === undefined) return '-';
  if (kind === 'perSupplier') {
    if (typeof value !== 'object') return '-';
    const parts = Object.entries(value).map(([sid, v]) => `${sid} ${formatValue(v, 'number')}`);
    return parts.length ? parts.join(', ') : '-';
  }
  if (typeof value !== 'number' || !Number.isFinite(value)) return '-';
  if (kind === 'rate') return `${(value * 100).toFixed(1)}%`;
  if (kind === 'ms') return String(Math.round(value));
  return value.toFixed(2);
}

export function passLabel(pass) {
  if (pass === true) return '통과';
  if (pass === false) return '실패';
  return '판정 불가';
}

// summary.json -> 카드 모델. 없는 지표는 건너뛴다.
export function summaryCard(dirName, summary) {
  const measures = (summary && summary.measures) || {};
  const metrics = CARD_METRICS
    .filter(([key]) => key in measures)
    .map(([key, label, kind]) => ({ key, label, text: formatValue(measures[key], kind) }));
  const verdicts = Object.entries((summary && summary.verdicts) || {})
    .map(([id, v]) => ({ id, pass: passLabel(v && v.pass), detail: (v && v.detail) || '' }));
  return {
    dirName,
    name: summary && summary.name ? summary.name : dirName,
    durationSec: summary && typeof summary.durationSec === 'number' ? Math.round(summary.durationSec) : null,
    pass: passLabel(summary ? summary.pass : null),
    metrics,
    verdicts,
  };
}

// 따옴표 없는 단순 CSV. lab이 쓰는 sweep.csv는 쉼표를 값에 담지 않는다.
export function parseCsv(text) {
  const lines = String(text).split(/\r?\n/).filter((l) => l.length > 0);
  if (lines.length === 0) return { header: [], rows: [] };
  const header = lines[0].split(',');
  const rows = lines.slice(1).map((l) => l.split(','));
  return { header, rows };
}

// 숫자처럼 보이는 칸은 짧게, 빈칸은 "-".
export function formatCell(cell) {
  if (cell === '' || cell === undefined) return '-';
  const n = Number(cell);
  if (cell !== '' && Number.isFinite(n) && /[.]/.test(cell)) return String(Number(n.toPrecision(4)));
  return cell;
}

// results/ 쪽이 비었거나 읽지 못하면 sample-results를 쓴다.
export async function chooseSource(fetchJson) {
  for (const [base, isSample] of [['results', false], ['sample-results', true]]) {
    try {
      const index = await fetchJson(`${base}/index.json`);
      if (index && Array.isArray(index.runs) && index.runs.length > 0) return { base, isSample, runs: index.runs, files: index.files || {} };
    } catch { /* 다음 후보 */ }
  }
  return null;
}
