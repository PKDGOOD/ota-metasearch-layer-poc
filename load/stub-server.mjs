// browse.js를 app 없이 돌려 보기 위한 스텁 서버. 06 문서의 리스트, 결제 확인, 상세, 서버 간 조회 응답 모양만 흉내 낸다.
// 실행: node load/stub-server.mjs [포트=18080]
// GET /__stats는 받은 요청의 종류별 개수(헤더와 필터 포함)를 돌려준다. 부하 스크립트가 흐름대로 요청을 보내는지 확인하는 데 쓴다.
import http from 'node:http';

const port = parseInt(process.argv[2] || '18080', 10);
const PAGES = 8;

const stats = {
  list: 0, listFiltered: 0, listStars: 0, listMinReview: 0, listSubRegion: 0,
  detail: 0, detailWithScreen: 0, detailWithListed: 0, detailListedMalformed: 0, detailRepoll: 0, detailBare: 0,
  quote: 0, quoteWithScreen: 0, quoteChanged: 0, quoteSoldOut: 0, quoteWithRefreshed: 0, quoteSecondAttempt: 0,
  partner: 0, partnerBadBody: 0, partnerClients: {}, partnerItemsMax: 0,
};
const screens = new Map(); // 화면 ID -> 상세 요청 수
const quotedScreens = new Map(); // 화면 ID -> 결제 확인 수

function json(res, status, body) {
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(body));
}

// 상세 응답. 공급사 둘, 객실 둘. 금액은 숙소 번호와 호출 시각(10초 단위)에 따라 조금 변한다.
function detailView(propertyId, drift = 0) {
  const n = parseInt(propertyId.slice(1), 10) || 0;
  const now = Date.now();
  const opt = (room, o, total) => ({ optionId: `${propertyId}-${room}-${o}`, rateType: 'A', totalMinor: total, currency: 'KRW', confirmedAtMs: now });
  return {
    propertyId, name: `stub ${n}`, starRating: 3, reviewScore: 4.0,
    suppliers: [
      { supplierId: 'S1', available: true, confirmedAtMs: now, refetch: 'NOT_NEEDED', rooms: [
        { roomTypeId: `${propertyId}-r01`, options: [opt('r01', 'o01', 100000 + n + drift), opt('r01', 'o02', 120000 + n)] },
        { roomTypeId: `${propertyId}-r02`, options: [opt('r02', 'o01', 150000 + n)] } ] },
      { supplierId: 'S2', available: true, confirmedAtMs: now, refetch: 'NOT_NEEDED', rooms: [
        { roomTypeId: `${propertyId}-r01`, options: [opt('r01', 'o03', 101000 + n)] } ] },
    ],
  };
}

function readJson(req, cb) {
  let raw = '';
  req.on('data', (c) => (raw += c));
  req.on('end', () => {
    try { cb(JSON.parse(raw)); } catch { cb(null); }
  });
}

http.createServer((req, res) => {
  const url = new URL(req.url, `http://localhost:${port}`);
  const q = url.searchParams;
  const h = req.headers;

  if (req.method === 'GET' && url.pathname === '/__stats') {
    const screenCounts = [...screens.values()];
    return json(res, 200, {
      ...stats,
      screensWithRepoll: screenCounts.filter((c) => c > 1).length,
      screensTotal: screenCounts.length,
      screensQuoted: quotedScreens.size,
    });
  }

  if (req.method === 'GET' && url.pathname === '/api/properties') {
    stats.list++;
    if (q.get('stars')) stats.listStars++;
    if (q.get('minReview')) stats.listMinReview++;
    if (q.get('subRegion')) stats.listSubRegion++;
    if (q.get('stars') || q.get('minReview') || q.get('subRegion')) stats.listFiltered++;
    const page = q.get('cursor') ? parseInt(Buffer.from(q.get('cursor'), 'base64').toString(), 10) : 0;
    const debug = h['x-debug-option'] === 'true';
    const items = Array.from({ length: 20 }, (_, i) => {
      const n = page * 20 + i;
      const price = { supplierId: 'S1', totalMinor: 100000 + n, currency: 'KRW', confirmedAtMs: Date.now() };
      if (debug) Object.assign(price, { roomTypeId: `p${String(n).padStart(6, '0')}-r01`, optionId: `p${String(n).padStart(6, '0')}-r01-o01`, rateType: 'A' });
      return { propertyId: `p${String(n).padStart(6, '0')}`, name: `stub ${n}`, starRating: 3, reviewScore: 4.0, price };
    });
    const next = page + 1 < PAGES ? Buffer.from(String(page + 1)).toString('base64') : null;
    return json(res, 200, { items, nextCursor: next });
  }

  const detailMatch = req.method === 'GET' && url.pathname.match(/^\/api\/properties\/(p\d{6})$/);
  if (detailMatch) {
    stats.detail++;
    const screen = h['x-debug-screen'];
    const listed = h['x-debug-listed'];
    if (!screen) stats.detailBare++;
    else {
      stats.detailWithScreen++;
      const seenBefore = screens.get(screen) || 0;
      if (seenBefore > 0) stats.detailRepoll++;
      screens.set(screen, seenBefore + 1);
    }
    if (listed) {
      stats.detailWithListed++;
      if (!/^[^|]+\|\d+\|\d+\|\d+$/.test(listed)) stats.detailListedMalformed++;
    }
    return json(res, 200, detailView(detailMatch[1]));
  }

  if (req.method === 'POST' && url.pathname === '/api/checkout/quote') {
    return readJson(req, (body) => {
      if (!body) return json(res, 400, { error: 'BAD_REQUEST' });
      stats.quote++;
      const screen = h['x-debug-screen'];
      if (screen) {
        stats.quoteWithScreen++;
        const c = quotedScreens.get(screen) || 0;
        if (c > 0) stats.quoteSecondAttempt++;
        quotedScreens.set(screen, c + 1);
      }
      const roll = Math.random();
      if (roll < 0.1) return json(res, 503, { result: 'UNVERIFIED', reason: 'NO_BUDGET', retryAfterMs: 1000 });
      const now = Date.now();
      // 첫 시도는 자주 실패하게 해서 refreshed 경로가 나타나게 한다. 같은 화면의 두 번째 시도는 맞는다.
      const second = screen && quotedScreens.get(screen) > 1;
      const result = second || roll < 0.4 ? 'MATCH' : roll < 0.8 ? 'CHANGED' : 'SOLD_OUT';
      if (result === 'MATCH') {
        return json(res, 200, { result, totalMinor: body.displayedTotalMinor, currency: 'KRW', checkedAtMs: now, validUntilMs: now + 60000, refreshed: null });
      }
      if (result === 'CHANGED') stats.quoteChanged++;
      else stats.quoteSoldOut++;
      stats.quoteWithRefreshed++;
      return json(res, 200, {
        result, totalMinor: result === 'SOLD_OUT' ? null : body.displayedTotalMinor + 1000, currency: 'KRW',
        checkedAtMs: now, validUntilMs: now + 60000, refreshed: detailView(body.propertyId, 1000),
      });
    });
  }

  if (req.method === 'POST' && url.pathname === '/api/partner/availability') {
    return readJson(req, (body) => {
      const ids = body && body.propertyIds;
      if (!Array.isArray(ids) || ids.length < 1 || ids.length > 20 || new Set(ids).size !== ids.length) {
        stats.partnerBadBody++;
        return json(res, 400, { error: 'BAD_REQUEST' });
      }
      stats.partner++;
      const client = h['x-client-id'] || 'none';
      stats.partnerClients[client] = (stats.partnerClients[client] || 0) + 1;
      stats.partnerItemsMax = Math.max(stats.partnerItemsMax, ids.length);
      const items = ids.map((id) => ({
        propertyId: id,
        price: Math.random() < 0.8 ? { supplierId: 'S1', totalMinor: 100000, currency: 'KRW', confirmedAtMs: Date.now() } : null,
      }));
      return json(res, 200, { items });
    });
  }

  json(res, 404, { error: 'NOT_FOUND', message: req.url });
}).listen(port, () => console.error(`stub listening on ${port}`));
