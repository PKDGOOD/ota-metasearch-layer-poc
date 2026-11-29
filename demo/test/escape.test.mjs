import test from 'node:test';
import assert from 'node:assert/strict';
import { formatPrice, safeCurrency } from '../public/list-logic.js';
import { suppliersHtml } from '../public/detail.js';
import { flattenOptions } from '../public/detail-logic.js';
import { stubDetail, stubQuote } from '../dev/stub-server.mjs';

const EVIL = '"><img src=x onerror=alert(1)>';

test('통화는 3자리 대문자만 받고 그 밖의 값은 ???로 바꾼다', () => {
  assert.equal(safeCurrency('USD'), 'USD');
  for (const bad of [EVIL, 'usd', 'KRWW', '', undefined, null]) assert.equal(safeCurrency(bad), '???');
  assert.equal(formatPrice(1000, EVIL), '1,000 ???');
  assert.equal(formatPrice(1000, 'KRW'), '1,000원');
});

test('상세 블록은 악의적인 통화, 옵션 이름, 공급사 이름, refetch를 이스케이프한다', () => {
  const detail = { suppliers: [{ supplierId: EVIL, available: true, confirmedAtMs: '1"><b>', refetch: EVIL, rooms: [
    { roomTypeId: EVIL, options: [{ optionId: EVIL, rateType: EVIL, totalMinor: 1000, currency: EVIL, confirmedAtMs: 1 }] }] }] };
  const html = suppliersHtml(detail, { traces: new Map([[`${EVIL}|${EVIL}|${EVIL}|${EVIL}`, 900]]) });
  assert.ok(!html.includes('<img'));
  assert.ok(!html.includes('<b>'));
  assert.ok(html.includes('&lt;img'));
});

test('SOLD_OUT의 refreshed에는 방금 품절된 옵션이 없고 처음 상세에는 있다', () => {
  const now = 65000;
  const detail = stubDetail({ propertyId: 'p1', now });
  const o = flattenOptions(detail).find((x) => x.supplierId === 'S1' && x.rateType === 'B');
  assert.ok(o);
  const r = stubQuote({ propertyId: 'p1', supplierId: 'S1', optionId: o.optionId, displayedTotalMinor: o.totalMinor }, now);
  assert.equal(r.body.result, 'SOLD_OUT');
  const after = flattenOptions(r.body.refreshed);
  assert.ok(!after.some((x) => x.key === o.key));
  assert.ok(after.some((x) => x.supplierId === 'S2' && x.optionId === o.optionId));
});
