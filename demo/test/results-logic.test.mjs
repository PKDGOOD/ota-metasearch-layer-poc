import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { summaryCard, formatValue, passLabel, parseCsv, formatCell, chooseSource, runKinds } from '../public/results-logic.js';

const sample = (p) => readFileSync(new URL(`../sample-results/${p}`, import.meta.url), 'utf8');

test('summary.json 카드는 있는 지표만 보이고 null은 "-"로 적는다', () => {
  const card = summaryCard('x-1', {
    name: 'x', durationSec: 60.4, pass: true,
    measures: { realtimeMatchRate: 0.9969, listP95Ms: null, supplierCallsPerSec: { S1: 6.7 } },
    verdicts: { I1: { pass: true, detail: 'ok' } },
  });
  assert.deepEqual(card.metrics.map((m) => [m.key, m.text]), [
    ['realtimeMatchRate', '99.7%'], ['supplierCallsPerSec', 'S1 6.70'], ['listP95Ms', '-'],
  ]);
  assert.equal(card.pass, '통과');
  assert.equal(card.durationSec, 60);
  assert.deepEqual(card.verdicts, [{ id: 'I1', pass: '통과', detail: 'ok' }]);
});

test('pass가 null이면 판정 불가, false면 실패', () => {
  assert.equal(passLabel(null), '판정 불가');
  assert.equal(passLabel(false), '실패');
  assert.equal(summaryCard('d', { pass: null, measures: {}, verdicts: { U1: { pass: null, detail: '표본 부족' } } }).verdicts[0].pass, '판정 불가');
});

test('값이 없거나 숫자가 아니면 "-"', () => {
  assert.equal(formatValue(undefined, 'rate'), '-');
  assert.equal(formatValue('x', 'number'), '-');
  assert.equal(formatValue({}, 'perSupplier'), '-');
  assert.equal(formatValue(65.55, 'ms'), '66');
});

test('1단계 예시 summary.json이 카드로 바뀐다', () => {
  const card = summaryCard('relaxed', JSON.parse(sample('relaxed-20261129-092735/summary.json')));
  assert.equal(card.name, 'relaxed');
  assert.ok(card.metrics.length >= 6);
  assert.ok(card.verdicts.some((v) => v.id === 'I1' && v.pass === '통과'));
});

test('sweep.csv를 표로 읽고 빈칸은 "-"로 적는다', () => {
  const { header, rows } = parseCsv(sample('b1-sweep-sweep-20261129-105423/sweep.csv'));
  assert.equal(header[0], 'traffic.demandToBudget');
  assert.equal(rows.length, 5);
  assert.equal(rows[0].length, header.length);
  assert.equal(formatCell(''), '-');
  assert.equal(formatCell('0.9677169966030221'), '0.9677');
  assert.equal(formatCell('false'), 'false');
});

test('빈 CSV는 빈 표', () => {
  assert.deepEqual(parseCsv(''), { header: [], rows: [] });
});

test('결과 종류는 디렉터리 이름이 아니라 들어 있는 파일로 정한다', () => {
  const files = { 'b1-sweep-20260101': ['summary.json'], 'plain-1': ['sweep.csv'], both: ['summary.json', 'sweep.csv'] };
  assert.deepEqual(runKinds(files, 'b1-sweep-20260101'), { summary: true, sweep: false });
  assert.deepEqual(runKinds(files, 'plain-1'), { summary: false, sweep: true });
  assert.deepEqual(runKinds(files, 'both'), { summary: true, sweep: true });
  assert.deepEqual(runKinds(undefined, 'x'), { summary: false, sweep: false });
});

test('results가 비면 sample-results를 쓰고 둘 다 없으면 null', async () => {
  const fake = (table) => async (url) => { if (!(url in table)) throw new Error('404'); return table[url]; };
  assert.deepEqual(await chooseSource(fake({ 'results/index.json': { runs: ['a'] } })), { base: 'results', isSample: false, runs: ['a'], files: {} });
  assert.deepEqual(
    await chooseSource(fake({ 'results/index.json': { runs: [] }, 'sample-results/index.json': { runs: ['s'] } })),
    { base: 'sample-results', isSample: true, runs: ['s'], files: {} },
  );
  assert.equal(await chooseSource(fake({})), null);
});

test('예시 결과의 index.json이 실제 디렉터리를 가리킨다', () => {
  const { runs, files } = JSON.parse(sample('index.json'));
  assert.equal(runs.length, 3);
  for (const r of runs) for (const f of files[r]) assert.ok(sample(`${r}/${f}`).length > 0);
});
