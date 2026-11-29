// 검색 입력의 규칙과 기본값. 규칙은 06 문서 1절의 파라미터와 같다.
const DAY_MS = 24 * 60 * 60 * 1000;

export const STAY_KEYS = ['region', 'checkin', 'nights', 'adults', 'children'];

export function formatDate(d) {
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

export function addDays(date, days) {
  const d = new Date(date.getFullYear(), date.getMonth(), date.getDate());
  d.setDate(d.getDate() + days);
  return d;
}

export const defaultCheckin = (today) => formatDate(addDays(today, 30));

// 체크인은 오늘 이후, 오늘 + 180일 이내. 어긋나면 사유 문자열을, 맞으면 null을 돌려준다.
export function validateSearch({ region, checkin, nights, adults, children }, today) {
  if (!region) return '지역을 고르세요';
  if (!/^\d{4}-\d{2}-\d{2}$/.test(checkin || '')) return '체크인 날짜를 입력하세요';
  const [y, m, d] = checkin.split('-').map(Number);
  const date = new Date(y, m - 1, d);
  if (formatDate(date) !== checkin) return '체크인 날짜가 올바르지 않습니다';
  const startOfToday = new Date(today.getFullYear(), today.getMonth(), today.getDate());
  const days = Math.round((date - startOfToday) / DAY_MS);
  if (days < 1 || days > 180) return '체크인은 오늘 이후 180일 이내여야 합니다';
  const inRange = (v, lo, hi) => Number.isInteger(Number(v)) && Number(v) >= lo && Number(v) <= hi;
  if (!inRange(nights, 1, 7)) return '박수는 1 ~ 7';
  if (!inRange(adults, 1, 8)) return '성인은 1 ~ 8';
  if (!inRange(children ?? 0, 0, 6)) return '어린이는 0 ~ 6';
  return null;
}
