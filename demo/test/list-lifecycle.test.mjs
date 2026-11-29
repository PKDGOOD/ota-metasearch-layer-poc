import test from 'node:test';
import assert from 'node:assert/strict';
import { createListLoader } from '../public/list-logic.js';
import { stubProperties } from '../dev/stub-server.mjs';

const page = (total) => async (cursor) => ({ data: stubProperties({ total, cursor }), elapsedMs: 5 });

test('오류가 난 뒤에는 loadMore가 자동으로 다시 부르지 않고 retry로만 다시 부른다', async () => {
  let fail = true;
  const calls = [];
  const loader = createListLoader({
    fetchPage: async (cursor, f) => { calls.push(cursor); if (cursor !== null && fail) throw new Error('503'); return page(100)(cursor, f); },
  });
  await loader.reset({});
  await loader.loadMore();
  await loader.loadMore();
  await loader.loadMore();
  assert.equal(calls.length, 2);
  assert.ok(loader.state.error);
  fail = false;
  await loader.retry();
  assert.equal(loader.state.error, null);
  assert.equal(loader.state.items.length, 40);
});

test('첫 페이지가 실패해도 retry는 커서 없이 다시 부른다', async () => {
  let fail = true;
  const loader = createListLoader({
    fetchPage: async (cursor, f) => { if (fail) throw new Error('net'); return page(30)(cursor, f); },
  });
  await loader.reset({});
  assert.ok(loader.state.error);
  fail = false;
  await loader.retry();
  assert.equal(loader.state.items.length, 20);
});

test('dispose 뒤에는 진행 중이던 요청의 응답이 상태와 onChange에 닿지 않는다', async () => {
  let release;
  const gate = new Promise((r) => { release = r; });
  let changes = 0;
  const loader = createListLoader({
    fetchPage: async (c, f) => { await gate; return page(100)(c, f); },
    onChange: () => { changes++; },
  });
  const pending = loader.reset({});
  const before = changes;
  loader.dispose();
  release();
  await pending;
  assert.equal(changes, before);
  assert.equal(loader.state.items.length, 0);
});
