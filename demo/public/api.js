// 화면이 앱을 부르는 유일한 곳. 같은 출처의 /api만 부른다.
// 모든 요청에 브라우저별 무작위 X-Client-Id를 붙인다(09 문서 5절, demo-design Q8).
// 실험 전용 헤더(X-Debug-*)는 보내지 않는다(demo-design 4.5).

const CLIENT_ID_KEY = 'demo.clientId';

export class ApiError extends Error {
  constructor(status, body, elapsedMs) {
    super(`HTTP ${status}${body && body.code ? ` ${body.code}` : ''}`);
    this.status = status;
    this.body = body;
    this.elapsedMs = elapsedMs;
  }
}

// randomUUID는 보안 컨텍스트(https, localhost)에서만 있다. 다른 기기에서 http://<호스트>:8088로 열면 없으므로 getRandomValues로 만든다.
export function randomHex(cryptoObj = globalThis.crypto) {
  if (cryptoObj && typeof cryptoObj.randomUUID === 'function') return cryptoObj.randomUUID();
  const bytes = new Uint8Array(16);
  if (cryptoObj && typeof cryptoObj.getRandomValues === 'function') cryptoObj.getRandomValues(bytes);
  else for (let i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

export function newClientId(random = randomHex) {
  return `demo-${random()}`;
}

// 저장소가 막혀 있으면 이 페이지가 열려 있는 동안만 쓰는 값을 만든다.
export function loadClientId(storage, create = newClientId) {
  try {
    const saved = storage.getItem(CLIENT_ID_KEY);
    if (saved) return saved;
    const id = create();
    storage.setItem(CLIENT_ID_KEY, id);
    return id;
  } catch {
    return create();
  }
}

export function buildQuery(params) {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') q.set(k, String(v));
  }
  return q.toString();
}

// get('/api/properties', {region: ...}) -> { data, elapsedMs }. 2xx가 아니면 ApiError(경과 시간 포함)를 던진다.
export function createApi({ fetchFn = fetch.bind(globalThis), clientId, nowMs = () => performance.now() }) {
  async function get(path, params = {}, { signal } = {}) {
    const qs = buildQuery(params);
    const started = nowMs();
    const res = await fetchFn(qs ? `${path}?${qs}` : path, { headers: { 'X-Client-Id': clientId }, signal });
    let body = null;
    try { body = await res.json(); } catch { /* 본문이 JSON이 아니면 null */ }
    const elapsedMs = Math.round(nowMs() - started);
    if (!res.ok) throw new ApiError(res.status, body, elapsedMs);
    return { data: body, elapsedMs };
  }
  return { get, clientId };
}
