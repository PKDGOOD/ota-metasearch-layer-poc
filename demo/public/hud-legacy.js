// "기존 구조라면 필요했을 호출"(계산선)의 모델. 실험 실행기 lab의 Theory.legacyCallsPerSec와 같은 식이다.
// 값은 scenarios/b1-full.yaml의 legacyModel과 deploy/suppliers/*.yaml의 share 합(callsPerDetail: auto)에서 왔다.
// demo/test/hud-legacy.test.mjs가 두 설정과 같은지 확인한다.
export const LEGACY_MODEL = { callsPerListPage: 2, callsPerDetail: 1.35, callsPerPartnerRequest: 1, cacheHit: 0.7 };

// 요청 경로(uri 라벨)별 초당 요청 수에서 계산선을 구한다.
// (리스트 × callsPerListPage + 상세 × callsPerDetail + 서버 간 조회 × callsPerPartnerRequest) × (1 − cacheHit) + 결제 확인
export function legacyCallsPerSec(byUri, model = LEGACY_MODEL) {
  if (!byUri || byUri.size === 0) return null;
  const r = (uri) => byUri.get(uri) ?? 0;
  const lookups = r('/api/properties') * model.callsPerListPage
    + r('/api/properties/{propertyId}') * model.callsPerDetail
    + r('/api/partner/availability') * model.callsPerPartnerRequest;
  return lookups * (1 - model.cacheHit) + r('/api/checkout/quote');
}
