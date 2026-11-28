// node --test load/lib.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { arrivalRate, rateUnitSec, parseDurationSec, regionId } from './lib.js';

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
