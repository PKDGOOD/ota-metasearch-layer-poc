// 실시간 성능 창(HUD)의 순수 로직. 질의와 응답 해석만 있고 DOM과 fetch는 모른다.
// 지표 이름과 라벨은 08 문서 2절의 것이다. 응답 형식 해석은 meter-logic.js의 parseVector를 쓴다.

export const HUD_QUERIES = {
  requests: 'sum(rate(http_server_requests_seconds_count{uri=~"/api/.*"}[15s]))',
  supplierOk: 'sum by (sid)(rate(metasearchlayer_gateway_calls_total{outcome="ok"}[15s]))',
  // 한도는 공급사별 실효 한도(permits)다. 창 길이(perMs)는 지표에 없어 "창당"으로만 보인다.
  supplierLimit: 'max by (sid)(metasearchlayer_budget_effective_permits)',
  listP95: 'histogram_quantile(0.95, sum by (le)(rate(metasearchlayer_list_seconds_bucket[30s])))',
  // 5xx가 한 번도 없으면 분자 계열이 없어서 0으로 채운다. 요청이 없으면 분모가 0이라 NaN이고 화면은 "—"로 둔다.
  errorRate: '(sum(rate(http_server_requests_seconds_count{uri=~"/api/.*",status=~"5.."}[15s])) or vector(0)) / sum(rate(http_server_requests_seconds_count{uri=~"/api/.*"}[15s]))',
  // 공급사(mock)가 한도 초과로 거절하거나 차단한 요청의 누적. 계열이 없으면 0이다.
  overLimit: 'sum(mocksupplier_requests_total{outcome=~"rate_limited|blocked"}) or vector(0)',
  onBrowse: 'sum(metasearchlayer_gateway_calls_on_browse_total) or vector(0)',
};

export const HUD_INTERVAL_MS = 2000;

// [{ label, value }] 중 첫 값. 없거나 숫자가 아니면 null.
export function firstValue(points) {
  const v = points && points[0] ? points[0].value : null;
  return Number.isFinite(v) ? v : null;
}

const DASH = '—';
const fixed = (v, digits) => (v === null ? DASH : v.toFixed(digits));

export const formatRate = (v) => (v === null ? DASH : fixed(v, v >= 10 ? 1 : 2));
export const formatMs = (seconds) => (seconds === null ? DASH : String(Math.round(seconds * 1000)));
export const formatPercent = (ratio) => (ratio === null ? DASH : fixed(ratio * 100, ratio > 0 && ratio < 0.001 ? 2 : 1));
export const formatCount = (v) => (v === null ? DASH : String(Math.round(v)));

// 공급사별 호출률과 한도. 둘 중 하나만 있어도 그 공급사를 보이고, 막대는 한도가 아니라 공급사 사이의 최대 호출률 기준이다.
export function supplierRows(okPoints, limitPoints) {
  const rate = new Map((okPoints || []).map((p) => [p.label, p.value]));
  const limit = new Map((limitPoints || []).map((p) => [p.label, p.value]));
  const ids = [...new Set([...rate.keys(), ...limit.keys()])].filter(Boolean).sort();
  const max = Math.max(0, ...ids.map((id) => rate.get(id) ?? 0));
  return ids.map((id) => {
    const value = rate.get(id) ?? null;
    return {
      id,
      value,
      text: formatRate(value),
      limit: limit.has(id) ? Math.round(limit.get(id)) : null,
      percent: value !== null && max > 0 ? Math.round((value / max) * 100) : 0,
    };
  });
}

// 모델: points는 질의 이름 -> parseVector 결과(또는 읽지 못했으면 null).
export function hudModel(points) {
  const num = (name) => firstValue(points[name]);
  const overLimit = num('overLimit');
  const onBrowse = num('onBrowse');
  const errorRate = num('errorRate');
  return {
    requests: formatRate(num('requests')),
    suppliers: supplierRows(points.supplierOk, points.supplierLimit),
    listP95: formatMs(num('listP95')),
    errorRate: formatPercent(errorRate),
    errorTone: errorRate === null ? 'na' : errorRate === 0 ? 'ok' : 'ng',
    overLimit: formatCount(overLimit),
    overLimitTone: overLimit === null ? 'na' : overLimit === 0 ? 'ok' : 'ng',
    onBrowse: formatCount(onBrowse),
    onBrowseTone: onBrowse === null ? 'na' : onBrowse === 0 ? 'ok' : 'ng',
  };
}
