import test from 'node:test';
import assert from 'node:assert/strict';
import { createChangeTracker, createPoller, listedDiff, refetchBadge, flattenOptions, selectionParams, secondsUntil } from '../public/detail-logic.js';
import { stubDetail } from '../dev/stub-server.mjs';

const T0 = 30000 * 2; // 같은 30초 구간 안
const T1 = 30000 * 3; // 다음 구간(금액이 7,000원 다르다)

test('refetch 값마다 배지가 나온다: NOT_NEEDED는 저장값, REFRESHED는 방금 확인, 나머지는 원인 이름이 붙는다', () => {
  assert.equal(refetchBadge('NOT_NEEDED').text, '저장값 · NOT_NEEDED');
  assert.equal(refetchBadge('REFRESHED').tone, 'fresh');
  for (const c of ['TIMED_OUT', 'NO_BUDGET', 'THROTTLED', 'FAILED', 'CLIENT_CAP']) {
    const b = refetchBadge(c);
    assert.equal(b.label, '저장값(재조회 못 함)');
    assert.equal(b.cause, c);
    assert.equal(b.tone, 'degraded');
  }
});

test('스텁 응답의 금액이 바뀌면 바뀐 옵션이 강조되고 이전 금액이 흔적으로 남는다', () => {
  const t = createChangeTracker();
  const first = t.update(stubDetail({ propertyId: 'p1', now: T0 }));
  assert.equal(first.changed.size, 0);
  const same = t.update(stubDetail({ propertyId: 'p1', now: T0 + 5000 }));
  assert.equal(same.changed.size, 0);
  const next = t.update(stubDetail({ propertyId: 'p1', now: T1 }));
  const options = flattenOptions(stubDetail({ propertyId: 'p1', now: T0 }));
  assert.equal(next.changed.size, options.length);
  const o = options[0];
  assert.equal(next.traces.get(o.key), o.totalMinor);
});

test('바뀌지 않은 응답이 이어져도 이전 금액 흔적은 남는다', () => {
  const t = createChangeTracker();
  t.update(stubDetail({ propertyId: 'p1', now: T0 }));
  t.update(stubDetail({ propertyId: 'p1', now: T1 }));
  const after = t.update(stubDetail({ propertyId: 'p1', now: T1 + 1000 }));
  assert.equal(after.changed.size, 0);
  assert.ok(after.traces.size > 0);
});

test('리스트 가격이 상세의 같은 공급사 최저가와 다를 때만 차이를 돌려준다', () => {
  const d = stubDetail({ propertyId: 'p1', now: T0 }); // S1 최저 = 184000 - 26000 = 158000
  assert.deepEqual(listedDiff('S1:150000', d), { supplierId: 'S1', listed: 150000, detail: 158000 });
  assert.equal(listedDiff('S1:158000', d), null);
  assert.equal(listedDiff(undefined, d), null);
  assert.equal(listedDiff('S9:1', d), null);
  assert.equal(listedDiff('엉터리', d), null);
});

test('선택한 옵션이 결제 진입 파라미터가 된다', () => {
  const d = stubDetail({ propertyId: 'p1', now: T0 });
  const o = flattenOptions(d)[0];
  const p = selectionParams({ propertyId: 'p1', checkin: '2027-01-10', nights: '2', adults: '2' }, o, 'stub p1');
  assert.equal(p.supplierId, 'S1');
  assert.equal(p.displayedTotalMinor, o.totalMinor);
  assert.equal(p.children, 0);
});

test('secondsUntil은 올림하고 0 아래로 내려가지 않는다', () => {
  assert.equal(secondsUntil(10500, 10000), 1);
  assert.equal(secondsUntil(9000, 10000), 0);
});

function fakeTimers() {
  const t = { pending: null };
  t.setTimer = (fn, ms) => { t.pending = { fn, ms }; return 1; };
  t.clearTimer = () => { t.pending = null; };
  t.fire = async () => { const p = t.pending; t.pending = null; p.fn(); await new Promise((r) => setImmediate(r)); };
  return t;
}

test('poller: 시작하면 한 번 부르고 30초 뒤에 다시 부른다', async () => {
  const t = fakeTimers();
  let calls = 0;
  const p = createPoller({ fetchOnce: async () => { calls++; }, setTimer: t.setTimer, clearTimer: t.clearTimer });
  await p.start(true);
  assert.equal(calls, 1);
  assert.equal(t.pending.ms, 30000);
  await t.fire();
  assert.equal(calls, 2);
  p.dispose();
});

test('poller: 화면이 가려지면 멈추고, 다시 보이면 바로 한 번 부른다', async () => {
  const t = fakeTimers();
  let calls = 0;
  const p = createPoller({ fetchOnce: async () => { calls++; }, setTimer: t.setTimer, clearTimer: t.clearTimer });
  await p.start(true);
  await p.setVisible(false);
  assert.equal(t.pending, null);
  assert.equal(calls, 1);
  await p.setVisible(true);
  assert.equal(calls, 2);
  assert.ok(t.pending);
  p.dispose();
});

test('poller: 가려진 채 시작하면 한 번만 부르고 예약하지 않는다', async () => {
  const t = fakeTimers();
  let calls = 0;
  const p = createPoller({ fetchOnce: async () => { calls++; }, setTimer: t.setTimer, clearTimer: t.clearTimer });
  await p.start(false);
  assert.equal(calls, 1);
  assert.equal(t.pending, null);
});

test('poller: 오류가 나도 다음 호출을 예약하고, dispose 뒤에는 부르지 않는다', async () => {
  const t = fakeTimers();
  let calls = 0;
  const p = createPoller({ fetchOnce: async () => { calls++; throw new Error('503'); }, setTimer: t.setTimer, clearTimer: t.clearTimer });
  await p.start(true);
  assert.ok(t.pending);
  p.dispose();
  assert.equal(t.pending, null);
  await p.setVisible(false);
  await p.setVisible(true);
  assert.equal(calls, 1);
});

test('poller: 요청이 끝나기 전에 다시 보이게 돼도 겹쳐 부르지 않는다', async () => {
  const t = fakeTimers();
  let calls = 0;
  let release;
  const gate = new Promise((r) => { release = r; });
  const p = createPoller({ fetchOnce: async () => { calls++; await gate; }, setTimer: t.setTimer, clearTimer: t.clearTimer });
  const started = p.start(true);
  await p.setVisible(false);
  await p.setVisible(true);
  assert.equal(calls, 1);
  release();
  await started;
});
