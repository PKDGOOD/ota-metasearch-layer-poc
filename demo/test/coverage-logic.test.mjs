import test from 'node:test';
import assert from 'node:assert/strict';
import { truthUrl, parseTruth, collectListed, computeCoverage, ratioText, hasSellable, detailCheck } from '../public/coverage-logic.js';
import { hudModel } from '../public/hud-logic.js';

const item = (id, priced = true) => ({ propertyId: id, price: priced ? { supplierId: 'S1', totalMinor: 1 } : null });

test('정답 질의 주소는 mock 쪽 파라미터 이름(checkIn)을 쓰고 어린이 기본값은 0이다', () => {
  assert.equal(truthUrl({ region: 'rg001', checkin: '2027-01-10', nights: '2', adults: '2' }),
    '/truth/bookable?region=rg001&checkIn=2027-01-10&nights=2&adults=2&children=0');
});

test('정답 응답은 propertyIds 배열만 받는다', () => {
  assert.deepEqual([...parseTruth({ propertyIds: ['a', 'b'] })], ['a', 'b']);
  assert.throws(() => parseTruth({ ids: [] }));
  assert.throws(() => parseTruth(null));
});

test('겹침 계산: 노출률, 놓친 숙소, 정답에 없는데 노출된 숙소', () => {
  const c = computeCoverage(new Set(['a', 'b', 'c', 'd']), new Set(['a', 'b', 'x']));
  assert.equal(c.truth, 4);
  assert.equal(c.listed, 3);
  assert.equal(c.hit, 2);
  assert.deepEqual(c.missed, ['c', 'd']);
  assert.deepEqual(c.extra, ['x']);
  assert.equal(c.ratio, 0.5);
  assert.equal(ratioText(c.ratio), '50.0%');
});

test('정답이 비면 분모가 0이라 노출률은 "—"다', () => {
  const c = computeCoverage(new Set(), new Set(['x']));
  assert.equal(c.ratio, null);
  assert.equal(ratioText(c.ratio), '—');
  assert.deepEqual(c.extra, ['x']);
});

test('리스트는 커서가 없을 때까지 넘기고 가격 없는 항목은 뺀다', async () => {
  const pages = { null: { items: [item('a'), item('b', false)], nextCursor: 'c1' }, c1: { items: [item('c')], nextCursor: 'c2' }, c2: { items: [item('d')], nextCursor: null } };
  const progress = [];
  const { listed, pages: n, truncated } = await collectListed(async (cur) => pages[cur], { onProgress: (p) => progress.push(p.pages) });
  assert.deepEqual([...listed].sort(), ['a', 'c', 'd']);
  assert.equal(n, 3);
  assert.equal(truncated, false);
  assert.deepEqual(progress, [1, 2, 3]);
});

test('빈 첫 페이지와 같은 커서 반복, 쪽 수 제한에서 멈춘다', async () => {
  const empty = await collectListed(async () => ({ items: [], nextCursor: undefined }));
  assert.equal(empty.listed.size, 0);
  assert.equal(empty.truncated, false);
  const loop = await collectListed(async () => ({ items: [item('a')], nextCursor: 'same' }));
  assert.equal(loop.truncated, true);
  assert.equal(loop.pages, 2);
  let k = 0;
  const capped = await collectListed(async () => ({ items: [], nextCursor: `c${k++}` }), { maxPages: 5 });
  assert.equal(capped.pages, 5);
  assert.equal(capped.truncated, true);
});

test('상세 정답 대조: 일치와 두 가지 불일치, 정답이 없으면 null', () => {
  const sellable = { suppliers: [{ supplierId: 'S1', available: true, rooms: [{ options: [{}] }] }] };
  const soldOut = { suppliers: [{ supplierId: 'S1', available: false, rooms: [] }] };
  assert.equal(hasSellable(sellable), true);
  assert.equal(hasSellable(soldOut), false);
  assert.equal(hasSellable({}), false);
  assert.equal(detailCheck(new Set(['p']), 'p', sellable).match, true);
  assert.equal(detailCheck(new Set(), 'p', soldOut).match, true);
  const stale = detailCheck(new Set(['p']), 'p', soldOut);
  assert.equal(stale.match, false);
  assert.ok(stale.reason.includes('낡은'));
  const gone = detailCheck(new Set(), 'p', sellable);
  assert.equal(gone.match, false);
  assert.ok(gone.reason.includes('품절'));
  assert.equal(detailCheck(null, 'p', sellable), null);
});

test('HUD는 점검 전에는 노출률을 "—", 점검 뒤에는 퍼센트로 보인다', () => {
  assert.equal(hudModel({}).coverage, '—');
  assert.equal(hudModel({}, { ratio: 0.9321 }).coverage, '93.2%');
  assert.equal(hudModel({}, { ratio: null }).coverage, '—');
});

test('취소되면 다음 페이지를 요청하지 않고 cancelled로 끝낸다', async () => {
  let calls = 0;
  let cancel = false;
  const fetchPage = async (cursor) => { calls++; cancel = true; return { items: [{ propertyId: 'p1', price: {} }], nextCursor: `c${calls}` }; };
  const r = await collectListed(fetchPage, { isCancelled: () => cancel });
  assert.equal(calls, 1);
  assert.equal(r.cancelled, true);
  assert.equal(r.pages, 1);
});

test('시작 전에 이미 취소됐으면 한 페이지도 요청하지 않는다', async () => {
  let calls = 0;
  const r = await collectListed(async () => { calls++; return { items: [], nextCursor: null }; }, { isCancelled: () => true });
  assert.equal(calls, 0);
  assert.equal(r.cancelled, true);
});
