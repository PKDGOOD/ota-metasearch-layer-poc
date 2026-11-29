import test from 'node:test';
import assert from 'node:assert/strict';
import { QUERIES, promUrl, parseVector, barPercents, classBars, browseStatus, listWaitRows } from '../public/meter-logic.js';
import { startMeter } from '../public/meter.js';

const vec = (rows) => ({ status: 'success', data: { resultType: 'vector', result: rows.map(([m, v]) => ({ metric: m, value: [1, String(v)] })) } });

test('질의는 08 문서 2절의 지표 이름을 쓴다', () => {
  assert.match(QUERIES.byClass, /metasearchlayer_gateway_calls_total.*by \(class\)/);
  assert.equal(QUERIES.onBrowse, 'sum(metasearchlayer_gateway_calls_on_browse_total)');
  assert.match(QUERIES.listWait, /metasearchlayer_list_wait_total.*by \(outcome\)/);
  assert.ok(promUrl('a b').startsWith('prom/api/v1/query?query=a%20b'));
});

test('공급사 호출률은 no_budget을 빼고, 예산 거절은 따로 질의한다', () => {
  assert.match(QUERIES.byClass, /outcome!="no_budget"/);
  assert.match(QUERIES.noBudget, /outcome="no_budget"/);
});

test('벡터 응답을 라벨과 값으로 읽고, 형식이 다르면 던진다', () => {
  assert.deepEqual(parseVector(vec([[{ class: 'DETAIL' }, 1.5]]), 'class'), [{ label: 'DETAIL', value: 1.5 }]);
  assert.deepEqual(parseVector(vec([[{}, 0]]), null), [{ label: '', value: 0 }]);
  assert.deepEqual(parseVector(vec([[{ class: 'X' }, 'NaN']]), 'class'), []);
  assert.throws(() => parseVector({ status: 'error' }, 'class'));
});

test('막대는 가장 큰 값을 100으로 두고, 모두 0이면 0이다', () => {
  assert.deepEqual(barPercents([5, 2.5, 0]), [100, 50, 0]);
  assert.deepEqual(barPercents([0, 0]), [0, 0]);
});

test('등급은 정해진 순서로 나오고 없는 등급은 0이다', () => {
  const bars = classBars([{ label: 'BACKGROUND', value: 4 }, { label: 'DETAIL', value: 1 }]);
  assert.deepEqual(bars.map((b) => b.label), ['LIST_WAIT', 'DETAIL', 'CHECKOUT', 'BACKGROUND']);
  assert.deepEqual(bars.map((b) => b.value), [0, 1, 0, 4]);
});

test('탐색 중 호출은 계열이 없으면 0 유지, 0보다 크면 위반', () => {
  assert.deepEqual(browseStatus([]), { total: 0, holds: true });
  assert.deepEqual(browseStatus([{ label: '', value: 0 }]), { total: 0, holds: true });
  assert.equal(browseStatus([{ label: '', value: 2 }]).holds, false);
});

test('리스트 대기 결과는 이름순으로 정수 개수를 낸다', () => {
  assert.deepEqual(listWaitRows([{ label: 'TIMED_OUT', value: 1 }, { label: 'FILLED', value: 3 }]),
    [{ outcome: 'FILLED', count: 3 }, { outcome: 'TIMED_OUT', count: 1 }]);
});

test('Prometheus가 응답하지 않으면 계기판을 숨긴다', async () => {
  const root = { hidden: false, innerHTML: 'x' };
  const stop = startMeter(root, {
    fetchFn: async () => ({ ok: false, status: 502 }),
    setTimer: () => 1, clearTimer: () => {},
  });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(root.hidden, true);
  assert.equal(root.innerHTML, '');
  stop();
});

test('Prometheus가 응답하면 계기판에 0 유지가 보인다', async () => {
  const root = { hidden: true, innerHTML: '' };
  const fetchFn = async (url) => ({
    ok: true,
    json: async () => (url.includes('on_browse') ? vec([]) : vec([[{ class: 'DETAIL', outcome: 'FILLED' }, 1]])),
  });
  const stop = startMeter(root, { fetchFn, setTimer: () => 1, clearTimer: () => {} });
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(root.hidden, false);
  assert.match(root.innerHTML, /0 유지/);
  stop();
});
