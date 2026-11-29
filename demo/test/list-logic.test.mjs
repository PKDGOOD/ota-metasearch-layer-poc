import test from 'node:test';
import assert from 'node:assert/strict';
import { createListLoader, filterParams, ageText, formatPrice, firstPageNote, EMPTY_NOTICE } from '../public/list-logic.js';
import { stubProperties } from '../dev/stub-server.mjs';

const stubFetch = (total, calls = []) => async (cursor, filters) => {
  calls.push({ cursor, filters });
  const p = filterParams(filters);
  const data = stubProperties({
    total, cursor,
    stars: (p.stars || '').split(',').filter(Boolean).map(Number),
    minReview: p.minReview === undefined ? null : Number(p.minReview),
  });
  return { data, elapsedMs: 12 };
};

test('스크롤 3번(첫 페이지 + 3번 더)에 같은 숙소가 두 번 나오지 않고 순서가 이어진다', async () => {
  const loader = createListLoader({ fetchPage: stubFetch(100) });
  await loader.reset({});
  await loader.loadMore();
  await loader.loadMore();
  await loader.loadMore();
  const ids = loader.state.items.map((i) => i.propertyId);
  assert.equal(ids.length, 80);
  assert.equal(new Set(ids).size, ids.length);
  assert.deepEqual(ids, Array.from({ length: 80 }, (_, i) => `p${String(i).padStart(6, '0')}`));
  assert.equal(loader.state.done, false);
});

test('nextCursor가 null이면 끝이고 더 부르지 않는다', async () => {
  const calls = [];
  const loader = createListLoader({ fetchPage: stubFetch(30, calls) });
  await loader.reset({});
  await loader.loadMore();
  assert.equal(loader.state.done, true);
  assert.equal(loader.state.items.length, 30);
  await loader.loadMore();
  assert.equal(calls.length, 2);
});

test('진행 중에는 다음 페이지를 겹쳐 부르지 않는다', async () => {
  const calls = [];
  const loader = createListLoader({ fetchPage: stubFetch(100, calls) });
  await loader.reset({});
  await Promise.all([loader.loadMore(), loader.loadMore(), loader.loadMore()]);
  assert.equal(calls.length, 2);
  assert.equal(new Set(loader.state.items.map((i) => i.propertyId)).size, 40);
});

test('필터를 바꾸면 커서 없이 처음부터 다시 부르고 옛 목록을 비운다', async () => {
  const calls = [];
  const loader = createListLoader({ fetchPage: stubFetch(100, calls) });
  await loader.reset({});
  await loader.loadMore();
  await loader.reset({ stars: [5] });
  assert.equal(calls.at(-1).cursor, null);
  assert.deepEqual(filterParams(calls.at(-1).filters), { stars: '5' });
  assert.ok(loader.state.items.length > 0);
  assert.ok(loader.state.items.every((i) => i.starRating === 5));
});

test('필터를 바꾸기 전에 보낸 요청의 응답은 버린다', async () => {
  let release;
  const slow = new Promise((r) => { release = r; });
  const fetchPage = async (cursor, filters) => {
    if (!filters.stars) { await slow; }
    return stubFetch(100)(cursor, filters);
  };
  const loader = createListLoader({ fetchPage });
  const first = loader.reset({});
  await loader.reset({ stars: [2] });
  release();
  await first;
  assert.ok(loader.state.items.every((i) => i.starRating === 2));
});

test('첫 페이지 응답 시간만 기록하고 다음 페이지가 덮어쓰지 않는다', async () => {
  const times = [412, 30];
  const loader = createListLoader({
    fetchPage: async (cursor, filters) => ({ ...(await stubFetch(100)(cursor, filters)), elapsedMs: times.shift() }),
  });
  await loader.reset({});
  await loader.loadMore();
  assert.equal(loader.state.firstPageMs, 412);
});

test('items가 비고 nextCursor가 null이면 끝난 빈 리스트다', async () => {
  const loader = createListLoader({ fetchPage: stubFetch(0) });
  await loader.reset({});
  assert.equal(loader.state.items.length, 0);
  assert.equal(loader.state.done, true);
  assert.equal(loader.state.error, null);
  assert.ok(!/품절|실패|시간 초과/.test(EMPTY_NOTICE));
});

test('요청이 실패하면 오류를 남기고 같은 커서로 다시 시도할 수 있다', async () => {
  let fail = true;
  const calls = [];
  const loader = createListLoader({
    fetchPage: async (cursor, f) => { if (cursor !== null && fail) { calls.push(cursor); throw new Error('boom'); } return stubFetch(100)(cursor, f); },
  });
  await loader.reset({});
  await loader.loadMore();
  assert.equal(loader.state.error.message, 'boom');
  assert.equal(loader.state.items.length, 20);
  fail = false;
  await loader.loadMore();
  assert.equal(loader.state.error, null);
  assert.equal(loader.state.items.length, 40);
});

test('필터 파라미터는 빈 것을 빼고 쉼표로 잇는다', () => {
  assert.deepEqual(filterParams({}), {});
  assert.deepEqual(filterParams({ stars: [5, 4, 4], minReview: '4', subRegion: ['a', 'b'] }), { stars: '4,5', minReview: '4', subRegion: 'a,b' });
  assert.deepEqual(filterParams({ minReview: 0 }), { minReview: 0 });
});

test('확인 시각은 초, 분, 시간 단위의 "n 전"이고 미래 값은 0초로 본다', () => {
  assert.equal(ageText(10_000, 0), '10초 전');
  assert.equal(ageText(180_000, 0), '3분 전');
  assert.equal(ageText(7_300_000, 0), '2시간 전');
  assert.equal(ageText(0, 5000), '0초 전');
});

test('가격과 첫 페이지 표시', () => {
  assert.equal(formatPrice(184000, 'KRW'), '184,000원');
  assert.equal(formatPrice(1500, 'USD'), '1,500 USD');
  assert.equal(firstPageNote(412), '첫 페이지 412ms · 대기 없음(추정)');
  assert.equal(firstPageNote(1200), '첫 페이지 1200ms · 대기 있음(추정)');
});
