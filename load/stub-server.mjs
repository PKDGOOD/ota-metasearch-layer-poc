// browse.js를 app 없이 돌려 보기 위한 스텁 서버. 06 문서의 리스트와 결제 확인 응답 모양만 흉내 낸다.
// 실행: node load/stub-server.mjs [포트=18080]
import http from 'node:http';

const port = parseInt(process.argv[2] || '18080', 10);
const PAGES = 8;

function json(res, status, body) {
  const data = JSON.stringify(body);
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(data);
}

http.createServer((req, res) => {
  const url = new URL(req.url, `http://localhost:${port}`);
  if (req.method === 'GET' && url.pathname === '/api/properties') {
    const page = url.searchParams.get('cursor') ? parseInt(Buffer.from(url.searchParams.get('cursor'), 'base64').toString(), 10) : 0;
    const debug = req.headers['x-debug-option'] === 'true';
    const items = Array.from({ length: 20 }, (_, i) => {
      const n = page * 20 + i;
      const price = { supplierId: 'S1', totalMinor: 100000 + n, currency: 'KRW', confirmedAtMs: Date.now() };
      if (debug) Object.assign(price, { roomTypeId: `p${n}-r01`, optionId: `p${n}-r01-o01`, rateType: 'A' });
      return { propertyId: `p${String(n).padStart(6, '0')}`, name: `stub ${n}`, starRating: 3, reviewScore: 4.0, price };
    });
    const next = page + 1 < PAGES ? Buffer.from(String(page + 1)).toString('base64') : null;
    return json(res, 200, { items, nextCursor: next });
  }
  if (req.method === 'POST' && url.pathname === '/api/checkout/quote') {
    let raw = '';
    req.on('data', (c) => (raw += c));
    req.on('end', () => {
      const body = JSON.parse(raw);
      const roll = Math.random();
      if (roll < 0.1) return json(res, 503, { result: 'UNVERIFIED', reason: 'NO_BUDGET', retryAfterMs: 1000 });
      const now = Date.now();
      return json(res, 200, {
        result: roll < 0.8 ? 'MATCH' : 'CHANGED',
        totalMinor: body.displayedTotalMinor, currency: 'KRW', checkedAtMs: now, validUntilMs: now + 60000,
      });
    });
    return;
  }
  json(res, 404, { error: 'NOT_FOUND', message: req.url });
}).listen(port, () => console.error(`stub listening on ${port}`));
