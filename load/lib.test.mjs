// node --test load/lib.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  arrivalRate, rateUnitSec, parseDurationSec, regionId,
  mulberry32, dwellMs, dwellDraw, nextRepoll, listedHeader, pickRoom, pickRefreshed, pickPartnerProperties, partnerRps,
  pickFilter, filterQuery, pageBucket, partnerStay,
} from './lib.js';

test('시간 파서는 ms, s, m, h를 받는다', () => {
  assert.equal(parseDurationSec('500ms'), 0.5);
  assert.equal(parseDurationSec('30s'), 30);
  assert.equal(parseDurationSec('2m'), 120);
  assert.equal(parseDurationSec('1h'), 3600);
  assert.throws(() => parseDurationSec('5d'));
});

test('0.01 RPS보다 낮은 도착률도 timeUnit을 늘려 보존한다', () => {
  for (const rps of [5, 1, 0.01, 0.004, 0.0005]) {
    const unit = rateUnitSec(rps);
    const rate = arrivalRate(rps, unit);
    assert.ok(Math.abs(rate / unit - rps) / rps < 0.05, `rps=${rps} 실제=${rate / unit}`);
  }
  assert.equal(rateUnitSec(5), 100);
  assert.equal(rateUnitSec(0.004), 10000);
});

test('지역 ID는 rg + 최소 3자리', () => {
  assert.equal(regionId(17), 'rg017');
  assert.equal(regionId(1234), 'rg1234');
});

const price = { supplierId: 'S1', totalMinor: 184000, currency: 'KRW', confirmedAtMs: 1795889123456 };
const detail = (suppliers) => ({ propertyId: 'p000123', suppliers });
const sup = (supplierId, rooms, available = true) => ({ supplierId, available, rooms });
const room = (roomTypeId, ...options) => ({
  roomTypeId,
  options: options.map(([optionId, totalMinor]) => ({ optionId, rateType: 'A', totalMinor })),
});

test('K1 머무는 시간 1만 번: 평균 2분의 5% 안, 최댓값은 평균의 10배 이하', () => {
  const rand = mulberry32(7);
  const mean = 120000;
  const xs = Array.from({ length: 10000 }, () => dwellMs(mean, 1e12, rand));
  const avg = xs.reduce((a, b) => a + b, 0) / xs.length;
  assert.ok(Math.abs(avg - mean) / mean < 0.05, `평균=${avg}`);
  assert.ok(Math.max(...xs) <= 10 * mean);
});

test('머무는 시간은 남은 실행 시간을 넘지 않는다', () => {
  const rand = mulberry32(1);
  for (let i = 0; i < 1000; i++) assert.ok(dwellMs(120000, 5000, rand) <= 5000);
  assert.equal(dwellMs(120000, 0), 0);
});

test('머무름이 남은 실행 시간 때문에 잘렸을 때만 truncated다', () => {
  const rand = () => 0.5; // 지수 분포의 중앙값 약 0.69 * 평균
  const mean = 120000;
  assert.equal(dwellDraw(mean, 1e12, rand).truncated, false);
  const cut = dwellDraw(mean, 5000, rand);
  assert.deepEqual(cut, { ms: 5000, truncated: true });
  assert.equal(dwellDraw(mean, 0, rand).truncated, true);
});

test('평균의 10배에서 잘린 것은 truncated가 아니다', () => {
  const d = dwellDraw(1000, 1e12, () => 1 - 1e-12);
  assert.equal(d.ms, 10000);
  assert.equal(d.truncated, false);
});

test('K2 X-Debug-Listed는 가격과 경과 시간으로 만든다', () => {
  assert.equal(listedHeader(price, 3250), 'S1|184000|1795889123456|3250');
  assert.equal(listedHeader(price, -5), 'S1|184000|1795889123456|0');
  assert.equal(listedHeader(price, 12.9), 'S1|184000|1795889123456|12');
});

test('K3 객실은 팔 수 있는 가장 싼 옵션, 같으면 supplierId, optionId 순', () => {
  const d = detail([
    sup('S2', [room('r1', ['o2', 100], ['o1', 100])]),
    sup('S1', [room('r2', ['o9', 100], ['o5', 300])]),
  ]);
  const got = pickRoom(d);
  assert.deepEqual([got.supplierId, got.optionId, got.roomTypeId, got.propertyId], ['S1', 'o9', 'r2', 'p000123']);
  assert.equal(pickRoom(detail([sup('S1', []), sup('S2', [room('r', ['o', 1])], false)])), null);
  assert.equal(pickRoom(detail([])), null);
});

test('K4 refreshed는 같은 객실의 가장 싼 옵션, 없으면 전체에서 가장 싼 옵션', () => {
  const d = detail([sup('S1', [room('r1', ['a', 500], ['b', 400]), room('r2', ['c', 100])])]);
  assert.equal(pickRefreshed(d, 'r1').optionId, 'b');
  assert.equal(pickRefreshed(d, 'r9').optionId, 'c');
  assert.equal(pickRefreshed(detail([sup('S1', [])]), 'r1'), null);
});

test('K5 서버 간 조회의 숙소는 20개, 중복 없음, [0, PROPERTIES)의 p + 6자리', () => {
  const rand = mulberry32(3);
  for (const total of [20, 21, 5000]) {
    for (let i = 0; i < 200; i++) {
      const ids = pickPartnerProperties(total, 20, rand);
      assert.equal(ids.length, 20);
      assert.equal(new Set(ids).size, 20);
      for (const id of ids) {
        assert.match(id, /^p\d{6}$/);
        assert.ok(parseInt(id.slice(1), 10) < total);
      }
    }
  }
});

test('K6 필터 1만 번: stars는 1 ~ 5의 비지 않은 부분집합, minReview는 네 값 중 하나, subRegion은 그 지역', () => {
  const rand = mulberry32(11);
  const seen = { stars: 0, minReview: 0, subRegion: 0 };
  for (let i = 0; i < 10000; i++) {
    const f = pickFilter('rg017', 3, rand);
    assert.ok(Object.keys(f).length >= 1);
    if (f.stars) {
      seen.stars++;
      assert.ok(f.stars.length >= 1 && new Set(f.stars).size === f.stars.length);
      assert.ok(f.stars.every((s) => Number.isInteger(s) && s >= 1 && s <= 5));
    }
    if (f.minReview !== undefined) {
      seen.minReview++;
      assert.ok([3.0, 3.5, 4.0, 4.5].includes(f.minReview));
    }
    if (f.subRegion) {
      seen.subRegion++;
      assert.match(f.subRegion, /^rg017-s0[1-3]$/);
    }
  }
  assert.ok(seen.stars > 4000 && seen.minReview > 4000 && seen.subRegion > 4000, JSON.stringify(seen));
});

test('필터 질의문은 06 문서 1.1의 형식', () => {
  assert.equal(filterQuery({ stars: [4, 5], minReview: 4, subRegion: 'rg017-s02' }), '&stars=4,5&minReview=4.0&subRegion=rg017-s02');
  assert.equal(filterQuery(null), '');
});

test('K7 PARTNER_RATIO 0.8, LIST_RPS 2, SCROLL_MEAN 3이면 partner 도착 수는 24', () => {
  assert.ok(Math.abs(partnerRps(2, 3, 0.8) - 24) < 1e-9);
  assert.equal(partnerRps(2, 3, 0), 0);
});

test('page 태그 구간', () => {
  assert.deepEqual([1, 2, 10, 11, 40].map(pageBucket), ['1', '2-10', '2-10', '11+', '11+']);
});

test('서버 간 조회의 조합은 내일 ~ 180일 뒤, 박수 1 ~ 7', () => {
  const rand = mulberry32(5);
  const today = new Date(Date.UTC(2026, 10, 29));
  for (let i = 0; i < 500; i++) {
    const s = partnerStay(today, rand);
    const days = (Date.parse(s.checkin) - Date.UTC(2026, 10, 29)) / 86400000;
    assert.ok(days >= 1 && days <= 180);
    assert.ok(s.nights >= 1 && s.nights <= 7);
  }
});

test('재호출 걸음: 남은 시간이 충분하면 REPOLL 쉬고 다시 부른다', () => {
  assert.deepEqual(nextRepoll(100000, 0, 30000), { sleepMs: 30000, poll: true });
});

test('재호출 걸음: 남은 시간이 REPOLL보다 짧으면 남은 만큼 쉬고 끝낸다', () => {
  assert.deepEqual(nextRepoll(100000, 80000, 30000), { sleepMs: 20000, poll: false });
});

test('재호출 걸음: 느린 응답으로 마감을 넘기면 쉬지도 다시 부르지도 않는다', () => {
  assert.deepEqual(nextRepoll(100000, 100000, 30000), { sleepMs: 0, poll: false });
  assert.deepEqual(nextRepoll(100000, 130000, 30000), { sleepMs: 0, poll: false });
});

test('재호출 걸음: 응답이 느려도 머무름 전체는 마감을 넘지 않는다', () => {
  const total = 100000, repoll = 30000, responseMs = 20000;
  let now = 0, polls = 0;
  for (;;) {
    const step = nextRepoll(total, now, repoll);
    now += step.sleepMs;
    if (!step.poll) break;
    polls++;
    now += responseMs;
  }
  assert.ok(now <= total + responseMs);
  assert.equal(polls, 2);
});
