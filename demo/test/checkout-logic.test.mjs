import test from 'node:test';
import assert from 'node:assert/strict';
import { describeQuote, quotePayload, validityText, retryRemainingMs } from '../public/checkout-logic.js';
import { flattenOptions, selectionParams } from '../public/detail-logic.js';
import { stubDetail, stubQuote } from '../dev/stub-server.mjs';

const NOW = 30000 * 2 + 5000;
const stay = { propertyId: 'p1', checkin: '2027-01-10', nights: '2', adults: '2', children: '0' };
const detail = stubDetail({ propertyId: 'p1', now: NOW });
const byRate = (rate) => flattenOptions(detail).find((o) => o.supplierId === 'S1' && o.rateType === rate);
const quoteFor = (opt, displayed = opt.totalMinor) => {
  const params = { ...selectionParams(stay, opt), displayedTotalMinor: displayed };
  return stubQuote(quotePayload(params), NOW);
};

test('quote 본문은 상세 값에서 만들고 숫자 필드는 숫자다. 화면 전용 필드는 보내지 않는다', () => {
  const o = byRate('A');
  const body = quotePayload(selectionParams(stay, o, '이름'));
  assert.equal(body.displayedTotalMinor, o.totalMinor);
  assert.equal(typeof body.nights, 'number');
  assert.equal(body.name, undefined);
  assert.equal(body.currency, undefined);
});

test('MATCH: 초록, 표시 금액과 같음, 범위 밖 안내', () => {
  const r = quoteFor(byRate('A'));
  assert.equal(r.status, 200);
  const d = describeQuote(r.body, byRate('A').totalMinor);
  assert.equal(d.tone, 'green');
  assert.match(d.lines.join(' '), /같음/);
  assert.match(d.lines.join(' '), /범위 밖/);
  assert.equal(r.body.refreshed, null);
});

test('CHANGED: 노랑, 표시 금액에서 공급사 금액으로, refreshed가 따라온다', () => {
  const o = byRate('A');
  const r = quoteFor(o, o.totalMinor - 7000);
  const d = describeQuote(r.body, o.totalMinor - 7000);
  assert.equal(d.tone, 'yellow');
  assert.match(d.lines[0], /표시 .*-> 공급사/);
  assert.ok(r.body.refreshed.suppliers.length > 0);
});

test('SOLD_OUT: 빨강, 방금 품절, refreshed가 따라온다', () => {
  const r = quoteFor(byRate('B'));
  const d = describeQuote(r.body, 1);
  assert.equal(d.tone, 'red');
  assert.equal(d.lines[0], '방금 품절');
  assert.ok(r.body.refreshed);
});

test('UNVERIFIED: 회색, 이유 표시, refreshed 없음, 503', () => {
  const r = quoteFor(byRate('C'));
  assert.equal(r.status, 503);
  const d = describeQuote(r.body, 1);
  assert.equal(d.tone, 'gray');
  assert.match(d.lines[0], /SUPPLIER_THROTTLED/);
  assert.equal(r.body.refreshed, undefined);
});

test('CHANGED 뒤 refreshed에서 다시 고르면 같은 화면에서 MATCH가 된다', () => {
  const o = byRate('A');
  const first = quoteFor(o, o.totalMinor - 7000);
  const again = flattenOptions(first.body.refreshed).find((x) => x.key === o.key);
  assert.equal(quoteFor(again).body.result, 'MATCH');
});

test('유효 시간: 남은 초, 지남, 없음(null)', () => {
  assert.equal(validityText(61000, 20000), '유효 시간 41초 남음');
  assert.equal(validityText(20000, 20000), '유효 시간 지남');
  assert.equal(validityText(null, 20000), '유효 시간 없음');
});

test('다시 시도는 retryAfterMs가 지나야 켜진다', () => {
  assert.equal(retryRemainingMs(1000, 3000, 2000), 2000);
  assert.equal(retryRemainingMs(1000, 3000, 4000), 0);
  assert.equal(retryRemainingMs(1000, undefined, 1000), 0);
});
