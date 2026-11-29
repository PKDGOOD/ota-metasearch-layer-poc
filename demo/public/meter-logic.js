// 호출 계기판의 순수 로직(demo-design 4.4). 지표 이름과 라벨은 08 문서 2절의 것이다.

export const QUERIES = {
  // no_budget은 게이트웨이가 어댑터를 부르지 않은 시도라 공급사 호출률에서 뺀다. 따로 보인다.
  byClass: 'sum(rate(metasearchlayer_gateway_calls_total{outcome!="no_budget"}[1m])) by (class)',
  noBudget: 'sum(rate(metasearchlayer_gateway_calls_total{outcome="no_budget"}[1m]))',
  onBrowse: 'sum(metasearchlayer_gateway_calls_on_browse_total)',
  listWait: 'sum(metasearchlayer_list_wait_total) by (outcome)',
};

export const CLASS_ORDER = ['LIST_WAIT', 'DETAIL', 'CHECKOUT', 'BACKGROUND'];

export function promUrl(query) {
  return `prom/api/v1/query?query=${encodeURIComponent(query)}`;
}

// Prometheus 즉시 질의 응답 -> [{ label, value }]. 라벨이 없는 단일 값은 label이 ''다.
export function parseVector(resp, labelKey) {
  if (!resp || resp.status !== 'success' || !resp.data || !Array.isArray(resp.data.result)) {
    throw new Error('Prometheus 응답 형식이 아닙니다');
  }
  return resp.data.result.map((r) => ({
    label: labelKey ? (r.metric && r.metric[labelKey]) || '' : '',
    value: Number(r.value && r.value[1]),
  })).filter((p) => Number.isFinite(p.value));
}

// 막대 길이(0~100). 가장 큰 값을 100으로 둔다. 모두 0이면 0.
export function barPercents(values) {
  const max = Math.max(0, ...values);
  return values.map((v) => (max > 0 ? Math.round((v / max) * 100) : 0));
}

// 등급 순서대로 막대 모델. 값이 없는 등급은 0으로 둔다.
export function classBars(points) {
  const byClass = new Map(points.map((p) => [p.label, p.value]));
  const labels = [...CLASS_ORDER, ...[...byClass.keys()].filter((k) => !CLASS_ORDER.includes(k))];
  const values = labels.map((l) => byClass.get(l) ?? 0);
  const pct = barPercents(values);
  return labels.map((label, i) => ({ label, value: values[i], percent: pct[i] }));
}

// 탐색 중 호출 수. 계열이 아직 없으면(처음 호출 전) 0으로 본다. 0이 아니면 위반이다.
export function browseStatus(points) {
  const total = points.reduce((s, p) => s + p.value, 0);
  return { total, holds: total === 0 };
}

export function listWaitRows(points) {
  return points.map((p) => ({ outcome: p.label, count: Math.round(p.value) }))
    .sort((a, b) => a.outcome.localeCompare(b.outcome));
}

export function formatRate(v) {
  return v.toFixed(v >= 10 ? 1 : 2);
}
