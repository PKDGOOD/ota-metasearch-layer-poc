import test from 'node:test';
import assert from 'node:assert/strict';
import { createApi, loadClientId, buildQuery, ApiError } from '../public/api.js';
import { parseHash } from '../public/router.js';
import { validateSearch, defaultCheckin } from '../public/search.js';

const fakeStorage = (initial = {}) => {
  const m = new Map(Object.entries(initial));
  return { getItem: (k) => m.get(k) ?? null, setItem: (k, v) => m.set(k, v) };
};

test('클라이언트 ID는 처음에 만들어 저장하고 다음에는 같은 값을 쓴다', () => {
  const storage = fakeStorage();
  const first = loadClientId(storage, () => 'demo-a');
  const second = loadClientId(storage, () => 'demo-b');
  assert.equal(first, 'demo-a');
  assert.equal(second, 'demo-a');
});

test('저장소가 던져도 클라이언트 ID를 만들어 돌려준다', () => {
  const broken = { getItem() { throw new Error('blocked'); }, setItem() { throw new Error('blocked'); } };
  assert.equal(loadClientId(broken, () => 'demo-x'), 'demo-x');
});

test('API 호출 도우미는 X-Client-Id만 보내고 X-Debug-*는 보내지 않으며 경과 시간을 잰다', async () => {
  let seen;
  const clock = [100, 350];
  const api = createApi({
    clientId: 'demo-1',
    nowMs: () => clock.shift(),
    fetchFn: async (url, init) => { seen = { url, init }; return { ok: true, status: 200, json: async () => ({ regions: [] }) }; },
  });
  const { data, elapsedMs } = await api.get('/api/regions', { a: 1, empty: '' });
  assert.deepEqual(data, { regions: [] });
  assert.equal(elapsedMs, 250);
  assert.equal(seen.url, '/api/regions?a=1');
  assert.deepEqual(Object.keys(seen.init.headers), ['X-Client-Id']);
});

test('2xx가 아니면 상태와 경과 시간을 담은 ApiError를 던진다', async () => {
  const clock = [0, 40];
  const api = createApi({
    clientId: 'c', nowMs: () => clock.shift(),
    fetchFn: async () => ({ ok: false, status: 404, json: async () => ({ code: 'UNKNOWN_REGION' }) }),
  });
  await assert.rejects(api.get('/api/properties'), (e) => e instanceof ApiError && e.status === 404 && e.elapsedMs === 40);
});

test('buildQuery는 빈 값을 뺀다', () => {
  assert.equal(buildQuery({ region: 'rg001', cursor: null, stars: '', nights: 2 }), 'region=rg001&nights=2');
});

test('해시 주소를 화면 이름, 인자, 파라미터로 나눈다', () => {
  assert.deepEqual(parseHash(''), { name: 'home', args: [], params: {} });
  assert.deepEqual(parseHash('#/list?region=rg001&nights=2'), { name: 'list', args: [], params: { region: 'rg001', nights: '2' } });
  assert.deepEqual(parseHash('#/property/p000123?checkin=2027-01-10'), { name: 'property', args: ['p000123'], params: { checkin: '2027-01-10' } });
});

test('체크인 기본값은 오늘 + 30일이다', () => {
  assert.equal(defaultCheckin(new Date(2026, 10, 29)), '2026-12-29');
});

test('검색 입력은 체크인이 오늘 이후 180일 이내일 때만 통과한다', () => {
  const today = new Date(2026, 10, 29);
  const ok = { region: 'rg001', checkin: '2026-12-29', nights: '2', adults: '2', children: '0' };
  assert.equal(validateSearch(ok, today), null);
  assert.equal(validateSearch({ ...ok, checkin: '2026-11-29' }, today), '체크인은 오늘 이후 180일 이내여야 합니다');
  assert.equal(validateSearch({ ...ok, checkin: '2026-11-30' }, today), null);
  assert.equal(validateSearch({ ...ok, checkin: '2027-05-28' }, today), null);
  assert.notEqual(validateSearch({ ...ok, checkin: '2027-05-29' }, today), null);
  assert.notEqual(validateSearch({ ...ok, nights: '8' }, today), null);
  assert.notEqual(validateSearch({ ...ok, region: '' }, today), null);
  assert.notEqual(validateSearch({ ...ok, checkin: '2026-02-30' }, today), null);
});
