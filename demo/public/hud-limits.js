// 공급사별 한도 창 길이(ms). deploy/suppliers/<ID>.yaml의 limit.per와 같아야 한다(demo/test/hud-limits.test.mjs가 확인한다).
// 지표 metasearchlayer_budget_effective_permits는 창당 허용 수라서, 초당 한도는 이 창 길이로 나눠 얻는다.
export const LIMIT_WINDOW_MS = { S1: 60000, S2: 1000 };
