import test from 'node:test';
import assert from 'node:assert/strict';
import { HUD_QUERIES, firstValue, formatRate, formatMs, formatPercent, formatCount, supplierRows, hudModel } from '../public/hud-logic.js';
import { parseVector } from '../public/meter-logic.js';

const vec = (...results) => ({ status: 'success', data: { resultType: 'vector', result: results } });
const sample = (metric, v) => ({ metric, value: [1, v] });

test('질의 문자열이 정해진 지표와 구간을 쓴다', () => {
  assert.equal(HUD_QUERIES.requests, 'sum(rate(http_server_requests_seconds_count{uri=~"/api/.*"}[15s]))');
  assert.equal(HUD_QUERIES.supplierOk, 'sum by (sid)(rate(metasearchlayer_gateway_calls_total{outcome="ok"}[15s]))');
  assert.equal(HUD_QUERIES.listP95, 'histogram_quantile(0.95, sum by (le)(rate(metasearchlayer_list_seconds_bucket[30s])))');
  assert.ok(HUD_QUERIES.errorRate.includes('status=~"5.."'));
  assert.ok(HUD_QUERIES.onBrowse.includes('metasearchlayer_gateway_calls_on_browse_total'));
  assert.ok(HUD_QUERIES.supplierLimit.includes('metasearchlayer_budget_effective_permits'));
});

test('응답이 비었거나 NaN이면 값이 없다(null)', () => {
  assert.equal(firstValue(parseVector(vec(), null)), null);
  assert.equal(firstValue(parseVector(vec(sample({}, 'NaN')), null)), null);
  assert.equal(firstValue(null), null);
  assert.equal(firstValue(parseVector(vec(sample({}, '0.25')), null)), 0.25);
});

test('값이 없으면 모든 표시가 "—"다', () => {
  assert.equal(formatRate(null), '—');
  assert.equal(formatMs(null), '—');
  assert.equal(formatPercent(null), '—');
  assert.equal(formatCount(null), '—');
});

test('표시 형식: 초당 값, 밀리초, 퍼센트, 개수', () => {
  assert.equal(formatRate(4.404), '4.40');
  assert.equal(formatRate(12.34), '12.3');
  assert.equal(formatMs(0.2345), '235');
  assert.equal(formatPercent(0.0123), '1.2');
  assert.equal(formatPercent(0.0004), '0.04');
  assert.equal(formatPercent(0), '0.0');
  assert.equal(formatCount(2.4), '2');
});

test('공급사 여러 시리즈를 이름순으로 모으고 초당 한도(창당 한도 / 창 초)와 한도 대비 막대를 만든다', () => {
  const ok = parseVector(vec(sample({ sid: 'S2' }, '5'), sample({ sid: 'S1' }, '4.3')), 'sid');
  const limit = parseVector(vec(sample({ sid: 'S1' }, '600'), sample({ sid: 'S2' }, '10')), 'sid');
  const rows = supplierRows(ok, limit);
  assert.deepEqual(rows.map((r) => r.id), ['S1', 'S2']);
  assert.deepEqual(rows.map((r) => r.limit), [10, 10]);
  assert.deepEqual(rows.map((r) => r.limitText), ['10.0', '10.0']);
  assert.deepEqual(rows.map((r) => r.percent), [43, 50]);
});

test('실효 한도가 내려가면 초당 한도와 막대 비율에 그대로 반영되고, 막대는 100을 넘지 않는다', () => {
  const ok = parseVector(vec(sample({ sid: 'S1' }, '8')), 'sid');
  const lowered = parseVector(vec(sample({ sid: 'S1' }, '300')), 'sid');
  const row = supplierRows(ok, lowered)[0];
  assert.equal(row.limit, 5);
  assert.equal(row.percent, 100);
});

test('한도 질의가 비거나 창 길이를 모르는 공급사는 호출률만 보이고, 호출률이 없으면 값은 "—"다', () => {
  const ok = parseVector(vec(sample({ sid: 'S1' }, '3')), 'sid');
  assert.equal(supplierRows(ok, []).find((r) => r.id === 'S1').limit, null);
  const unknown = parseVector(vec(sample({ sid: 'S9' }, '3')), 'sid');
  assert.equal(supplierRows(unknown, unknown)[0].limit, null);
  const rows = supplierRows([], parseVector(vec(sample({ sid: 'S1' }, '600')), 'sid'));
  assert.equal(rows[0].text, '—');
  assert.equal(rows[0].percent, 0);
  assert.deepEqual(supplierRows(null, null), []);
});

test('모델: 0이면 초록(ok), 0이 아니면 빨강(ng), 읽지 못하면 na', () => {
  const p = (v) => parseVector(vec(sample({}, v)), null);
  const good = hudModel({ requests: p('3'), supplierOk: [], supplierLimit: [], listP95: p('0.1'), errorRate: p('0'), overLimit: p('0'), onBrowse: p('0') });
  assert.deepEqual([good.errorTone, good.overLimitTone, good.onBrowseTone], ['ok', 'ok', 'ok']);
  assert.equal(good.listP95, '100');
  const bad = hudModel({ requests: p('3'), supplierOk: [], supplierLimit: [], listP95: p('NaN'), errorRate: p('0.5'), overLimit: p('4'), onBrowse: p('1') });
  assert.deepEqual([bad.errorTone, bad.overLimitTone, bad.onBrowseTone], ['ng', 'ng', 'ng']);
  assert.equal(bad.listP95, '—');
  const none = hudModel({});
  assert.deepEqual([none.errorTone, none.overLimitTone, none.onBrowseTone], ['na', 'na', 'na']);
  assert.equal(none.requests, '—');
});
