import { defaultCheckin, validateSearch, STAY_KEYS } from './search.js';
import { buildQuery } from './api.js';

function options(from, to, selected) {
  let html = '';
  for (let i = from; i <= to; i++) html += `<option value="${i}"${i === selected ? ' selected' : ''}>${i}</option>`;
  return html;
}

// 홈. 지역 목록은 GET /api/regions(06 문서 3.1). 응답에 이름이 없어 regionId를 그대로 보인다.
export function renderHome(root, { api, today = new Date() }) {
  let closed = false;
  root.innerHTML = `
    <form id="search">
      <label>지역 <select name="region"><option value="">불러오는 중</option></select></label>
      <label>체크인 <input name="checkin" type="date" value="${defaultCheckin(today)}"></label>
      <label>박수 <select name="nights">${options(1, 7, 2)}</select></label>
      <label>성인 <select name="adults">${options(1, 8, 2)}</select></label>
      <label>어린이 <select name="children">${options(0, 6, 0)}</select></label>
      <button type="submit">검색</button>
      <p class="error" id="form-error"></p>
    </form>
    <p class="hint">날짜를 바꿔 가며 처음 보는 조합을 눌러 보세요.</p>`;
  const form = root.querySelector('#search');
  const select = form.elements.region;
  const error = root.querySelector('#form-error');

  api.get('/api/regions').then(({ data }) => {
    if (closed) return;
    select.innerHTML = data.regions
      .map((r) => `<option value="${r.regionId}">${r.regionId} (${r.propertyCount})</option>`).join('');
  }).catch((e) => {
    if (closed) return;
    select.innerHTML = '<option value="">목록을 불러오지 못했습니다</option>';
    error.textContent = `지역 목록 오류: ${e.message}`;
  });

  form.addEventListener('submit', (ev) => {
    ev.preventDefault();
    const values = Object.fromEntries(STAY_KEYS.map((k) => [k, form.elements[k].value]));
    const problem = validateSearch(values, new Date());
    if (problem) { error.textContent = problem; return; }
    window.location.hash = `#/list?${buildQuery(values)}`;
  });

  return () => { closed = true; };
}
