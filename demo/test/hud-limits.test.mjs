import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { LIMIT_WINDOW_MS } from '../public/hud-limits.js';

const dir = new URL('../../deploy/suppliers/', import.meta.url);
const UNIT_MS = { ms: 1, s: 1000, m: 60000 };

// "per: 60s" 같은 값을 ms로 바꾼다.
function perMs(yaml) {
  const m = /\bper:\s*(\d+)(ms|s|m)\b/.exec(yaml);
  return m ? Number(m[1]) * UNIT_MS[m[2]] : null;
}

test('HUD의 공급사별 창 길이가 deploy/suppliers/*.yaml의 limit.per와 같다', () => {
  const files = readdirSync(dir).filter((f) => f.endsWith('.yaml'));
  assert.ok(files.length > 0);
  for (const f of files) {
    const id = f.replace(/\.yaml$/, '');
    const expected = perMs(readFileSync(new URL(f, dir), 'utf8'));
    assert.equal(LIMIT_WINDOW_MS[id], expected, `${id}: deploy 설정의 per(${expected}ms)와 demo/public/hud-limits.js가 어긋남`);
  }
});
