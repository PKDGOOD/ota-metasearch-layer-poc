// 실시간 성능 창(HUD)의 순수 로직. 질의와 응답 해석만 있고 DOM과 fetch는 모른다.
// 지표 이름과 라벨은 08 문서 2절의 것이다. 응답 형식 해석은 meter-logic.js의 parseVector를 쓴다.

import { LIMIT_WINDOW_MS } from './hud-limits.js';
import { ratioText } from './coverage-logic.js';
import { legacyCallsPerSec } from './hud-legacy.js';

export const HUD_QUERIES = {
  requests: 'sum(rate(http_server_requests_seconds_count{uri=~"/api/.*"}[15s]))',
  // 계산선(기존 구조라면 필요했을 호출)을 구하려고 경로별 요청 수를 따로 읽는다.
  requestsByUri: 'sum by (uri)(rate(http_server_requests_seconds_count{uri=~"/api/.*"}[15s]))',
  supplierOk: 'sum by (sid)(rate(metasearchlayer_gateway_calls_total{outcome="ok"}[15s]))',
  // 한도는 공급사별 실효 한도(창당 permits)다. 초당으로 바꾸는 창 길이는 hud-limits.js에 있다.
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

// 공급사별 호출률과 초당 한도. 초당 한도 = 실효 한도(창당) / 창(초). 창 길이를 모르는 공급사는 한도 없이 호출률만 보인다.
// 막대는 한도 대비 비율(최대 100)이고, 한도를 모르면 0이다.
export function supplierRows(okPoints, limitPoints, windowsMs = LIMIT_WINDOW_MS) {
  const rate = new Map((okPoints || []).map((p) => [p.label, p.value]));
  const permits = new Map((limitPoints || []).map((p) => [p.label, p.value]));
  const ids = [...new Set([...rate.keys(), ...permits.keys()])].filter(Boolean).sort();
  return ids.map((id) => {
    const value = rate.get(id) ?? null;
    const windowSec = windowsMs[id] ? windowsMs[id] / 1000 : null;
    const limit = permits.has(id) && windowSec ? permits.get(id) / windowSec : null;
    return {
      id,
      value,
      text: formatRate(value),
      limit,
      limitText: limit === null ? null : formatRate(limit),
      percent: value !== null && limit ? Math.min(100, Math.round((value / limit) * 100)) : 0,
    };
  });
}

// 모델: points는 질의 이름 -> parseVector 결과(또는 읽지 못했으면 null).
// 기존 구조라면 필요했을 호출과 한도 합의 비교. 한도 합은 초당 한도를 아는 공급사만 더한다.
export function legacyRow(byUriPoints, suppliers) {
  const byUri = byUriPoints ? new Map(byUriPoints.map((p) => [p.label, p.value])) : null;
  const legacy = legacyCallsPerSec(byUri);
  const limits = suppliers.map((s) => s.limit).filter((v) => v !== null);
  const limitSum = limits.length ? limits.reduce((a, b) => a + b, 0) : null;
  const times = legacy !== null && limitSum ? legacy / limitSum : null;
  return {
    text: formatRate(legacy),
    limitText: formatRate(limitSum),
    timesText: times === null ? DASH : `${times >= 10 ? times.toFixed(0) : times.toFixed(1)}배`,
    tone: times === null ? 'na' : times > 1 ? 'ng' : 'ok',
  };
}

export function hudModel(points, coverage = null) {
  const num = (name) => firstValue(points[name]);
  const suppliers = supplierRows(points.supplierOk, points.supplierLimit);
  const overLimit = num('overLimit');
  const onBrowse = num('onBrowse');
  const errorRate = num('errorRate');
  return {
    requests: formatRate(num('requests')),
    coverage: coverage ? ratioText(coverage.ratio) : '—',
    suppliers,
    legacy: legacyRow(points.requestsByUri, suppliers),
    listP95: formatMs(num('listP95')),
    errorRate: formatPercent(errorRate),
    errorTone: errorRate === null ? 'na' : errorRate === 0 ? 'ok' : 'ng',
    overLimit: formatCount(overLimit),
    overLimitTone: overLimit === null ? 'na' : overLimit === 0 ? 'ok' : 'ng',
    onBrowse: formatCount(onBrowse),
    onBrowseTone: onBrowse === null ? 'na' : onBrowse === 0 ? 'ok' : 'ng',
  };
}
