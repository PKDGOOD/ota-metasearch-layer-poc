// 리스트 화면의 로직. DOM과 fetch를 모르는 순수 함수와 상태 기계라서 node로 시험한다(demo/test/list-logic.test.mjs).

// 대기를 눈치챌 만한 첫 페이지 응답 시간. 응답에 대기 결과가 없어 화면은 추정만 한다(demo-design Q3).
export const SLOW_FIRST_PAGE_MS = 800;

// 필터 입력(stars: 숫자 배열, minReview: 숫자 또는 null, subRegion: 문자열 배열)을 API 파라미터로 바꾼다. 비어 있으면 뺀다.
export function filterParams({ stars = [], minReview = null, subRegion = [] } = {}) {
  const params = {};
  if (stars.length) params.stars = [...new Set(stars)].sort((a, b) => a - b).join(',');
  if (minReview !== null && minReview !== undefined && minReview !== '') params.minReview = minReview;
  if (subRegion.length) params.subRegion = [...subRegion].join(',');
  return params;
}

export function ageText(nowMs, confirmedAtMs) {
  const sec = Math.max(0, Math.floor((nowMs - confirmedAtMs) / 1000));
  if (sec < 60) return `${sec}초 전`;
  if (sec < 3600) return `${Math.floor(sec / 60)}분 전`;
  if (sec < 86400) return `${Math.floor(sec / 3600)}시간 전`;
  return `${Math.floor(sec / 86400)}일 전`;
}

// 통화는 URL이나 응답에서 온 값이라 innerHTML에 들어가도 안전하도록 3자리 대문자만 받는다.
export const safeCurrency = (currency) => (/^[A-Z]{3}$/.test(String(currency)) ? currency : '???');

export function formatPrice(totalMinor, currency) {
  const n = Number(totalMinor).toLocaleString('ko-KR');
  const c = safeCurrency(currency);
  return c === 'KRW' ? `${n}원` : `${n} ${c}`;
}

export function firstPageNote(elapsedMs) {
  const wait = elapsedMs >= SLOW_FIRST_PAGE_MS ? '대기 있음(추정)' : '대기 없음(추정)';
  return `첫 페이지 ${elapsedMs}ms · ${wait}`;
}

// 빈 리스트는 원인을 단정하지 않는다. 응답으로는 필터 결과 없음, 모두 품절, 채우기 실패 등을 구분할 수 없다.
export const EMPTY_NOTICE = '조건에 맞는 결과가 없습니다';

export function createListState() {
  return { items: [], nextCursor: null, started: false, done: false, loading: false, firstPageMs: null, error: null };
}

// 오류 뒤 재시도는 retry, 화면 이탈은 dispose. 한 화면의 리스트를 불러오는 로더. fetchPage(cursor, filters) -> Promise<{ data: {items, nextCursor}, elapsedMs }>.
// 필터가 바뀌면 reset으로 커서 없이 처음부터 다시 부른다(06 문서 1.1). 옛 요청의 응답은 버린다.
export function createListLoader({ fetchPage, onChange = () => {} }) {
  let state = createListState();
  let filters = {};
  let generation = 0;

  const set = (patch) => { state = { ...state, ...patch }; onChange(state); };

  async function load(cursor) {
    const mine = generation;
    set({ loading: true, error: null });
    try {
      const { data, elapsedMs } = await fetchPage(cursor, filters);
      if (mine !== generation) return;
      set({
        items: [...state.items, ...data.items],
        nextCursor: data.nextCursor,
        done: data.nextCursor === null || data.nextCursor === undefined,
        started: true,
        loading: false,
        firstPageMs: cursor === null ? elapsedMs : state.firstPageMs,
      });
    } catch (e) {
      if (mine !== generation) return;
      set({ loading: false, started: true, error: e });
    }
  }

  return {
    get state() { return state; },
    reset(newFilters = {}) {
      generation++;
      filters = newFilters;
      state = createListState();
      return load(null);
    },
    // 더 가져올 것이 있고 진행 중이 아닐 때만 다음 페이지를 부른다. 오류 뒤에는 같은 커서로 다시 시도한다.
    // 오류가 난 뒤에는 자동으로 다시 부르지 않는다(무한 재요청 방지). 사용자가 retry를 눌러야 한다.
    loadMore() {
      if (!state.started || state.loading || state.done || state.error) return Promise.resolve();
      return load(state.nextCursor);
    },
    retry() {
      if (!state.error || state.loading) return Promise.resolve();
      return load(state.nextCursor);
    },
    // 화면을 떠날 때 부른다. 진행 중인 요청의 응답은 버려지고 onChange도 더는 불리지 않는다.
    dispose() { generation++; },
  };
}
