import { buildQuery } from './api.js';
import { STAY_KEYS } from './search.js';
import { fakeName, fakeProperty, fakeRegionName, fakeSubRegionName, photoUri } from './fake-logic.js';
import { createListLoader, filterParams, ageText, formatPrice, firstPageNote, EMPTY_NOTICE } from './list-logic.js';

const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const MIN_REVIEWS = ['', '3', '3.5', '4', '4.5'];

// 리스트 화면. 공급사를 부르지 않는 저장값이라 카드를 눌러도 가격을 새로 묻지 않는다(demo-design 2.2).
export function renderList(root, { api, params }) {
  const stay = Object.fromEntries(STAY_KEYS.map((k) => [k, params[k]]));
  const filters = {
    stars: (params.stars || '').split(',').filter(Boolean).map(Number),
    minReview: params.minReview || null,
    subRegion: (params.subRegion || '').split(',').filter(Boolean),
  };
  const detailQuery = buildQuery({ checkin: stay.checkin, nights: stay.nights, adults: stay.adults, children: stay.children });

  root.innerHTML = `
    <div class="list-head"><a href="#/">&larr; 검색</a>
      <h2>${esc(fakeRegionName(stay.region || ''))} <small>${esc(stay.region || '')}</small></h2>
      <p class="hint">${esc(stay.checkin || '')} · ${esc(stay.nights || '')}박 · 성인 ${esc(stay.adults || '')} · 어린이 ${esc(stay.children || 0)}</p></div>
    <div class="filters" id="filters"></div>
    <p class="status" id="status"></p>
    <div id="cards" class="grid"></div>
    <div id="sentinel"></div>`;
  const $ = (id) => root.querySelector(id);
  const cardsEl = $('#cards');
  let rendered = 0;
  let loadingSince = null;
  let closed = false;

  const loader = createListLoader({
    fetchPage: (cursor, f) => api.get('/api/properties', { ...stay, ...filterParams(f), cursor }),
    onChange: render,
  });

  function cardHtml(item) {
    const p = item.price;
    const fake = fakeProperty(item.propertyId);
    return `<a class="card pcard" href="#/property/${encodeURIComponent(item.propertyId)}?${detailQuery}&listed=${encodeURIComponent(`${p.supplierId}:${p.totalMinor}`)}">
      <span class="ph"><img alt="" src="${photoUri(item.propertyId)}"><i class="heart" aria-hidden="true">&#9825;</i></span>
      <span class="chips"><span class="chip">${esc(fake.type)}</span><span class="chip">★${esc(item.starRating)}</span><span class="chip">평점 ${esc(item.reviewScore)}</span></span>
      <span class="pname">${esc(fakeName(item.propertyId))}</span>
      <span class="psub">${esc(fakeRegionName(stay.region || ''))} <small>${esc(item.propertyId)}</small></span>
      <span class="price"><b class="pprice">${formatPrice(p.totalMinor, p.currency)}</b> <small>${esc(p.supplierId)} · ${esc(stay.nights || '')}박</small></span>
      <span class="confirmed" data-confirmed="${Number(p.confirmedAtMs)}">확인 ${ageText(Date.now(), Number(p.confirmedAtMs))}</span>
    </a>`;
  }

  function render(state) {
    if (state.items.length < rendered) { cardsEl.innerHTML = ''; rendered = 0; }
    cardsEl.insertAdjacentHTML('beforeend', state.items.slice(rendered).map(cardHtml).join(''));
    rendered = state.items.length;
    loadingSince = state.loading ? (loadingSince ?? performance.now()) : null;
    renderStatus(state);
    if (!state.loading && !state.error && !closed) observeSentinel();
  }

  function renderStatus(state) {
    const parts = [];
    if (state.firstPageMs !== null) parts.push(firstPageNote(state.firstPageMs));
    if (state.loading) {
      const sec = ((performance.now() - loadingSince) / 1000).toFixed(1);
      parts.push(`<span class="spinner"></span> 불러오는 중 ${sec}초`);
    }
    if (state.error) parts.push(`<span class="error">오류: ${esc(state.error.message)} (${state.error.elapsedMs ?? '?'}ms)</span> <button type="button" id="retry">다시 시도</button>`);
    if (state.started && !state.loading && !state.error && state.items.length === 0 && state.done) parts.push(EMPTY_NOTICE);
    if (state.done && state.items.length > 0) parts.push('끝');
    $('#status').innerHTML = parts.join(' · ');
    const retry = $('#retry');
    if (retry) retry.addEventListener('click', () => loader.retry());
  }

  function renderFilters(subRegions) {
    $('#filters').innerHTML = `
      <fieldset>성급 ${[1, 2, 3, 4, 5].map((s) => `<label><input type="checkbox" name="stars" value="${s}"${filters.stars.includes(s) ? ' checked' : ''}>${s}</label>`).join('')}</fieldset>
      <fieldset><label>평점 <select name="minReview">${MIN_REVIEWS.map((v) => `<option value="${v}"${String(filters.minReview ?? '') === v ? ' selected' : ''}>${v ? `${v}+` : '전체'}</option>`).join('')}</select></label></fieldset>
      <fieldset>하위 지역 ${subRegions.map((s) => `<label><input type="checkbox" name="subRegion" value="${esc(s)}"${filters.subRegion.includes(s) ? ' checked' : ''}>${esc(fakeSubRegionName(s))} <small>${esc(s.split('-').pop())}</small></label>`).join('') || '<span class="hint">없음</span>'}</fieldset>`;
  }

  // 필터를 바꾸면 커서 없이 처음부터 다시 부른다. 주소는 새로고침해도 같은 필터가 되도록 갱신하되 화면을 다시 그리지 않는다.
  $('#filters').addEventListener('change', () => {
    const checked = (name) => [...root.querySelectorAll(`#filters input[name=${name}]:checked`)].map((i) => i.value);
    filters.stars = checked('stars').map(Number);
    filters.subRegion = checked('subRegion');
    filters.minReview = root.querySelector('#filters select[name=minReview]').value || null;
    const query = buildQuery({ ...stay, ...filterParams(filters) });
    history.replaceState(null, '', `#/list?${query}`);
    loader.reset(filters);
  });

  const observer = new IntersectionObserver((entries) => {
    if (entries.some((e) => e.isIntersecting)) loader.loadMore();
  }, { rootMargin: '300px' });
  // 페이지를 붙인 뒤에도 sentinel이 화면 안이면 관찰을 다시 걸어야 다음 페이지가 이어진다.
  function observeSentinel() { observer.unobserve($('#sentinel')); observer.observe($('#sentinel')); }

  const timer = setInterval(() => {
    const now = Date.now();
    for (const el of root.querySelectorAll('[data-confirmed]')) el.textContent = `확인 ${ageText(now, Number(el.dataset.confirmed))}`;
    if (loader.state.loading) renderStatus(loader.state);
  }, 1000);

  renderFilters([]);
  api.get('/api/regions').then(({ data }) => {
    if (closed) return;
    const region = data.regions.find((r) => r.regionId === stay.region);
    renderFilters(region ? region.subRegions : []);
  }).catch(() => { /* 하위 지역 입력만 비어 있다. 리스트는 그대로 동작한다 */ });
  loader.reset(filters);

  return () => { closed = true; loader.dispose(); clearInterval(timer); observer.disconnect(); };
}
