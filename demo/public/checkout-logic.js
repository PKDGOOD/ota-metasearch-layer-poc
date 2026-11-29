// 결제 진입 화면의 로직(순수 함수). 예약 확정은 하지 않는다(demo-design 2.4).
import { formatPrice, ageText } from './list-logic.js';

const SELECTION_KEYS = ['supplierId', 'propertyId', 'roomTypeId', 'optionId', 'rateType', 'checkin', 'nights', 'adults', 'children', 'displayedTotalMinor'];
const NUMERIC_KEYS = ['nights', 'adults', 'children', 'displayedTotalMinor'];

export function quotePayload(params) {
  const body = {};
  for (const k of SELECTION_KEYS) body[k] = params[k];
  for (const k of NUMERIC_KEYS) body[k] = Number(body[k] ?? 0);
  return body;
}

// 결과 -> 표시. 응답은 200 본문이거나 503 UNVERIFIED 본문이다.
export function describeQuote(resp, displayedTotalMinor, currency = 'KRW') {
  const shown = formatPrice(displayedTotalMinor, currency);
  switch (resp.result) {
    case 'MATCH':
      return { tone: 'green', title: 'MATCH', lines: ['표시 금액과 같음', '여기서부터는 이 PoC의 범위 밖입니다'] };
    case 'CHANGED':
      return { tone: 'yellow', title: 'CHANGED', lines: [`표시 ${shown} -> 공급사 ${formatPrice(resp.totalMinor, resp.currency || currency)}`] };
    case 'SOLD_OUT':
      return { tone: 'red', title: 'SOLD_OUT', lines: ['방금 품절'] };
    case 'UNVERIFIED':
      return { tone: 'gray', title: 'UNVERIFIED', lines: [`확인하지 못함: ${resp.reason}`] };
    default:
      return { tone: 'gray', title: String(resp.result), lines: [] };
  }
}

// 유효 시간. validUntilMs가 null이면 유효 시간 없음, 지났으면 지남.
export function validityText(validUntilMs, nowMs) {
  if (validUntilMs === null || validUntilMs === undefined) return '유효 시간 없음';
  const sec = Math.ceil((validUntilMs - nowMs) / 1000);
  return sec > 0 ? `유효 시간 ${sec}초 남음` : '유효 시간 지남';
}

export const checkedText = (checkedAtMs, nowMs) => `확인 ${ageText(nowMs, checkedAtMs)}`;

// UNVERIFIED의 "다시 시도"는 retryAfterMs 뒤에 켠다.
export function retryRemainingMs(receivedAtMs, retryAfterMs, nowMs) {
  return Math.max(0, receivedAtMs + (retryAfterMs || 0) - nowMs);
}
