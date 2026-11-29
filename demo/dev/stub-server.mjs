// 화면 시험용 스텁. 앱 없이 demo/public을 내리고 /api/regions와 /api/properties를 06 문서의 모양으로 흉내 낸다.
// 실행: node demo/dev/stub-server.mjs [포트=8089]  -> http://localhost:8089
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

function main() {
  const port = parseInt(process.argv[2] || '8089', 10);
  const root = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'public');
  const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css' };
  const json = (res, status, body) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };

  http.createServer((req, res) => {
    const url = new URL(req.url, `http://localhost:${port}`);
    const q = url.searchParams;
    if (url.pathname === '/api/regions') return json(res, 200, REGIONS);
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
