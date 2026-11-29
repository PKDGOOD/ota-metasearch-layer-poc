import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { LEGACY_MODEL, legacyCallsPerSec } from '../public/hud-legacy.js';
import { legacyRow } from '../public/hud-logic.js';

const root = new URL('../../', import.meta.url);

test('계산선 상수는 b1-full 시나리오의 legacyModel과 같다', () => {
  const yaml = readFileSync(new URL('scenarios/b1-full.yaml', root), 'utf8');
  const line = yaml.split('\n').find((l) => l.startsWith('legacyModel:'));
  const num = (key) => Number(line.match(new RegExp(`${key}: ([0-9.]+)`))[1]);
  assert.equal(LEGACY_MODEL.callsPerListPage, num('callsPerListPage'));
  assert.equal(LEGACY_MODEL.callsPerPartnerRequest, num('callsPerPartnerRequest'));
  assert.equal(LEGACY_MODEL.cacheHit, num('cacheHit'));
  assert.match(line, /callsPerDetail: auto/);
});

test('상세당 호출(auto)은 공급사 설정의 share 합과 같다', () => {
  const dir = new URL('deploy/suppliers/', root);
  const shares = readdirSync(dir).filter((f) => f.endsWith('.yaml'))
    .map((f) => Number(readFileSync(new URL(f, dir), 'utf8').match(/^share: ([0-9.]+)/m)[1]));
  const sum = shares.reduce((a, b) => a + b, 0);
  assert.ok(Math.abs(LEGACY_MODEL.callsPerDetail - sum) < 1e-9, `share 합 ${sum}`);
});

test('경로별 요청 수로 계산선을 구한다(lab Theory와 같은 식)', () => {
  const byUri = new Map([
    ['/api/properties', 10], ['/api/properties/{propertyId}', 2],
    ['/api/partner/availability', 4], ['/api/checkout/quote', 0.5], ['/api/regions', 99],
  ]);
  // (10×2 + 2×1.35 + 4×1) × 0.3 + 0.5 = 26.7 × 0.3 + 0.5 = 8.51
  assert.ok(Math.abs(legacyCallsPerSec(byUri) - 8.51) < 1e-9);
});

test('요청 지표가 없으면 계산선은 null이다', () => {
  assert.equal(legacyCallsPerSec(null), null);
  assert.equal(legacyCallsPerSec(new Map()), null);
});

test('계산선이 한도 합을 넘으면 배수와 경고 색을 보인다', () => {
  const row = legacyRow([{ label: '/api/properties', value: 100 }], [{ limit: 10 }, { limit: 10 }]);
  assert.equal(row.text, '60.0');
  assert.equal(row.limitText, '20.0');
  assert.equal(row.timesText, '3.0배');
  assert.equal(row.tone, 'ng');
});

test('한도를 모르면 배수는 대시다', () => {
  const row = legacyRow([{ label: '/api/properties', value: 1 }], [{ limit: null }]);
  assert.equal(row.timesText, '—');
  assert.equal(row.tone, 'na');
});
