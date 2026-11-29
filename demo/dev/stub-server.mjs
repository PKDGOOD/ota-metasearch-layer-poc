// 화면 시험용 스텁. 앱 없이 demo/public을 내리고 /api/regions와 /api/properties를 06 문서의 모양으로 흉내 낸다.
// 실행: node demo/dev/stub-server.mjs [포트=8089]  -> http://localhost:8089
// 상세와 quote 시험은 demo/test/detail-logic.test.mjs, checkout-logic.test.mjs가 stubDetail, stubQuote를 쓴다.
// 리스트 시험은 demo/test/list-logic.test.mjs가 같은 stubProperties를 쓴다.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const PAGE = 20;

export const REGIONS = {
  regions: [
    { regionId: 'rg001', propertyCount: 100, subRegions: ['rg001-s01', 'rg001-s02'] },
    { regionId: 'rg002', propertyCount: 0, subRegions: ['rg002-s01'] },
  ],
};

// 지역 하나에 숙소 total개. 순위 = 번호. 커서는 06 문서처럼 마지막으로 살펴본 순위를 Base64로 감싼 것이다.
export function stubProperties({ total = 100, cursor = null, stars = [], minReview = null, now = Date.now() } = {}) {
  const start = cursor === null ? 0 : parseInt(Buffer.from(cursor, 'base64').toString(), 10) + 1;
  const items = [];
  let rank = start;
  for (; rank < total && items.length < PAGE; rank++) {
    const starRating = (rank % 5) + 1;
    const reviewScore = 3 + (rank % 20) / 10;
    if (stars.length && !stars.includes(starRating)) continue;
    if (minReview !== null && reviewScore < minReview) continue;
    items.push({
      propertyId: `p${String(rank).padStart(6, '0')}`, name: `stub ${rank}`, starRating, reviewScore,
      price: { supplierId: 'S1', totalMinor: 100000 + rank * 1000, currency: 'KRW', confirmedAtMs: now - rank * 7000 },
    });
  }
  const nextCursor = rank >= total ? null : Buffer.from(String(rank - 1)).toString('base64');
  return { items, nextCursor };
}

// 상세. 값은 30초마다 7,000원 오르내려서 화면의 재호출과 강조를 볼 수 있다. S1은 방금 확인(REFRESHED), S2는 저장값(NOT_NEEDED).
// 객실 r01에 요금 A, B, r02에 요금 A, C가 있다. 결제 진입 시험용으로 quote는 요금 B를 품절, 요금 C를 확인 불가로 답한다.
export const REPOLL_BUCKET_MS = 30000;
export const stubPrice = (base, now) => base + (Math.floor(now / REPOLL_BUCKET_MS) % 2) * 7000;

export function stubDetail({ propertyId, now = Date.now() } = {}) {
  const opt = (room, o, rateType, base) => ({ optionId: `${propertyId}-${room}-${o}`, rateType, totalMinor: stubPrice(base, now), currency: 'KRW', confirmedAtMs: now - 1000 });
  const rooms = (base) => [
    { roomTypeId: `${propertyId}-r01`, options: [opt('r01', 'o01', 'A', base), opt('r01', 'o02', 'B', base + 21000)] },
    { roomTypeId: `${propertyId}-r02`, options: [opt('r02', 'o01', 'A', base - 26000), opt('r02', 'o02', 'C', base - 10000)] },
  ];
  return {
    propertyId, name: `stub ${propertyId}`, starRating: 4, reviewScore: 4.3,
    suppliers: [
      { supplierId: 'S1', available: true, confirmedAtMs: now - 1000, refetch: 'REFRESHED', rooms: rooms(184000) },
      { supplierId: 'S2', available: true, confirmedAtMs: now - 40000, refetch: 'NOT_NEEDED', rooms: rooms(190000) },
      { supplierId: 'S3', available: false, confirmedAtMs: now - 90000, refetch: 'NO_BUDGET', rooms: [] },
    ],
  };
}

// 품절 응답의 refreshed에는 방금 품절된 옵션이 없다. 처음 상세에는 남아 있어 첫 실패를 만들 수 있다.
export function withoutOption(detail, supplierId, optionId) {
  const suppliers = detail.suppliers.map((s) => (s.supplierId !== supplierId ? s : {
    ...s,
    rooms: s.rooms.map((r) => ({ ...r, options: r.options.filter((o) => o.optionId !== optionId) })).filter((r) => r.options.length > 0),
  }));
  return { ...detail, suppliers };
}

export function stubQuote(body, now = Date.now()) {
  const detail = stubDetail({ propertyId: body.propertyId, now });
  const supplier = detail.suppliers.find((s) => s.supplierId === body.supplierId);
  const option = supplier && supplier.rooms.flatMap((r) => r.options).find((o) => o.optionId === body.optionId);
  if (!option) return { status: 404, body: { error: 'UNKNOWN_OPTION' } };
  if (option.rateType === 'C') return { status: 503, body: { result: 'UNVERIFIED', reason: 'SUPPLIER_THROTTLED', retryAfterMs: 3000 } };
  const times = { currency: 'KRW', checkedAtMs: now, validUntilMs: now + 60000 };
  if (option.rateType === 'B') return { status: 200, body: { result: 'SOLD_OUT', totalMinor: null, ...times, refreshed: withoutOption(detail, body.supplierId, option.optionId) } };
  if (option.totalMinor === body.displayedTotalMinor) return { status: 200, body: { result: 'MATCH', totalMinor: option.totalMinor, ...times, refreshed: null } };
  return { status: 200, body: { result: 'CHANGED', totalMinor: option.totalMinor, ...times, refreshed: detail } };
}

function main() {
  const port = parseInt(process.argv[2] || '8089', 10);
  const root = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'public');
  const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css' };
  const json = (res, status, body) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };

  http.createServer((req, res) => {
    const url = new URL(req.url, `http://localhost:${port}`);
    const q = url.searchParams;
    if (url.pathname === '/api/regions') return json(res, 200, REGIONS);
    const detail = /^\/api\/properties\/([^/]+)$/.exec(url.pathname);
    if (detail) return json(res, 200, stubDetail({ propertyId: decodeURIComponent(detail[1]) }));
    if (url.pathname === '/api/checkout/quote' && req.method === 'POST') {
      let raw = '';
      req.on('data', (c) => { raw += c; });
      req.on('end', () => { const r = stubQuote(JSON.parse(raw || '{}')); json(res, r.status, r.body); });
      return;
    }
    if (url.pathname === '/api/properties') {
      const region = REGIONS.regions.find((r) => r.regionId === q.get('region'));
      if (!region) return json(res, 404, { code: 'UNKNOWN_REGION' });
      return json(res, 200, stubProperties({
        total: region.propertyCount, cursor: q.get('cursor'),
        stars: (q.get('stars') || '').split(',').filter(Boolean).map(Number),
        minReview: q.get('minReview') === null ? null : Number(q.get('minReview')),
      }));
    }
    const file = path.join(root, url.pathname === '/' ? 'index.html' : url.pathname);
    if (!file.startsWith(root) || !fs.existsSync(file)) { res.writeHead(404); return res.end(); }
    res.writeHead(200, { 'Content-Type': types[path.extname(file)] || 'application/octet-stream' });
    res.end(fs.readFileSync(file));
  }).listen(port, () => console.log(`stub demo: http://localhost:${port}`));
}

if (process.argv[1] === fileURLToPath(import.meta.url)) main();
