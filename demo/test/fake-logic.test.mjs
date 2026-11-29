import test from 'node:test';
import assert from 'node:assert/strict';
import { fakeProperty, fakeName, fakeRegionName, fakeSubRegionName, photoSvg, photoUri, FORBIDDEN_WORDS, THEMES } from '../public/fake-logic.js';

const ids = Array.from({ length: 500 }, (_, i) => `p${String(i * 7 + 3).padStart(6, '0')}`);

test('같은 ID는 늘 같은 이름, 유형, 테마, 사진이다', () => {
  assert.deepEqual(fakeProperty('p003161'), fakeProperty('p003161'));
  assert.equal(photoSvg('p003161'), photoSvg('p003161'));
  assert.equal(fakeRegionName('rg000'), fakeRegionName('rg000'));
  assert.equal(fakeSubRegionName('rg000-s01'), fakeSubRegionName('rg000-s01'));
});

test('500개 ID에서 이름이 90% 넘게 서로 다르고 테마가 모두 쓰인다', () => {
  const names = new Set(ids.map(fakeName));
  assert.ok(names.size / ids.length > 0.9, `고유 이름 ${names.size}`);
  const themes = new Set(ids.map((id) => fakeProperty(id).theme));
  for (const t of THEMES) assert.ok(themes.has(t), `테마 ${t}`);
});

test('이름과 지역 이름에 실제 브랜드 조각이 없다', () => {
  const all = [...ids.map(fakeName), ...ids.map(fakeRegionName), ...ids.map((id) => fakeSubRegionName(`rg001-${id}`))];
  for (const text of all) for (const w of FORBIDDEN_WORDS) assert.ok(!text.includes(w), `${text} 에 ${w}`);
});

test('사진은 외부 URL 없이 SVG만이고 data URI로 바꿀 수 있다', () => {
  for (const id of ids.slice(0, 50)) {
    const svg = photoSvg(id);
    assert.ok(svg.startsWith('<svg'));
    assert.ok(!/https?:\/\/(?!www\.w3\.org)/.test(svg));
    assert.ok(!svg.includes('<script'));
  }
  assert.ok(photoUri('p1').startsWith('data:image/svg+xml'));
});

test('하위 지역 ID는 "지역-하위" 모양이든 하위 한 조각이든 이름을 만든다', () => {
  assert.ok(fakeSubRegionName('rg000-s01').startsWith(fakeRegionName('rg000')));
  assert.ok(fakeSubRegionName('s01').length > 0);
});
