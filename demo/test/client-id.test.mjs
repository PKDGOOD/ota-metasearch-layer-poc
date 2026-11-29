import test from 'node:test';
import assert from 'node:assert/strict';
import { randomHex, newClientId } from '../public/api.js';

test('randomUUID가 없는 환경(비보안 HTTP)에서는 getRandomValues로 ID를 만든다', () => {
  const cryptoObj = { getRandomValues: (a) => { a.fill(171); return a; } };
  assert.equal(randomHex(cryptoObj), 'ab'.repeat(16));
  assert.match(newClientId(() => randomHex(cryptoObj)), /^demo-[0-9a-f]{32}$/);
});

test('randomUUID가 있으면 그것을 쓰고, crypto가 아예 없어도 ID를 만든다', () => {
  assert.equal(randomHex({ randomUUID: () => 'u-1' }), 'u-1');
  assert.match(randomHex(null), /^[0-9a-f]{32}$/);
});
