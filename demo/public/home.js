import { defaultCheckin, validateSearch, STAY_KEYS } from './search.js';
import { buildQuery } from './api.js';
import { fakeRegionName, fakeName, fakeProperty, photoUri } from './fake-logic.js';

function options(from, to, selected) {
  let html = '';
  for (let i = from; i <= to; i++) html += `<option value="${i}"${i === selected ? ' selected' : ''}>${i}</option>`;
  return html;
}

// 홈. 지역 목록은 GET /api/regions(06 문서 3.1). 응답에 이름이 없어 화면이 가상 지역 이름을 붙이고 regionId를 함께 보인다.
const CURATION = ['머무는 것만으로 여행이 되는 곳', '조용히 쉬어 가기 좋은 곳', '도시의 밤을 가까이에서', '물가에서 보내는 하루'];

// 큐레이션 줄과 지역별 섹션. 사진은 지역 ID에서 만든 가짜 그림이고 가격은 넣지 않는다(리스트가 공급사를 부르지 않게 하려고 API도 부르지 않는다).
function renderCuration(root, regions, checkin) {
  const link = (r) => `#/list?${buildQuery({ region: r.regionId, checkin, nights: 2, adults: 2, children: 0 })}`;
  const card = (r, i, big) => {
    const pid = `${r.regionId}-c${i}`;
    return `<a class="pcard${big ? ' big' : ''}" href="${link(r)}">
      <span class="ph"><img alt="" src="${photoUri(pid)}"><i class="heart" aria-hidden="true">&#9825;</i></span>
      <span class="pname">${fakeName(pid)}</span><span class="psub">${fakeRegionName(r.regionId)} <small>${r.regionId}</small></span>
      <span class="psub">${fakeProperty(pid).type}</span></a>`;
  };
  root.querySelector('#hero').innerHTML = regions.slice(0, 6).map((r, i) => `<a class="slide" href="${link(r)}">
    <img alt="" src="${photoUri(`${r.regionId}-hero`)}"><span class="shade"></span>
    <span class="slide-text"><em>CURATION</em><b>${fakeRegionName(r.regionId)},<br>${CURATION[i % CURATION.length]}</b></span></a>`).join('');
  root.querySelector('#sections').innerHTML = regions.slice(0, 3).map((r, k) => `<section class="band">
    <div class="band-text"><h2>${fakeRegionName(r.regionId)}</h2><p>${CURATION[(k + 1) % CURATION.length]}.</p><a class="more" href="${link(r)}">${r.propertyCount}개 숙소 보기 &rarr;</a></div>
    <div class="band-cards">${[1, 2, 3].map((i) => card(r, i)).join('')}</div></section>`).join('');
}

export function renderHome(root, { api, today = new Date() }) {
  let closed = false;
  root.innerHTML = `
    <section class="hero" id="hero" aria-label="큐레이션"></section>
    <form id="search" class="panel">
      <h2 class="panel-title">숙소 찾기</h2>
      <label>지역 <select name="region"><option value="">불러오는 중</option></select></label>
      <label>체크인 <input name="checkin" type="date" value="${defaultCheckin(today)}"></label>
      <label>박수 <select name="nights">${options(1, 7, 2)}</select></label>
      <label>성인 <select name="adults">${options(1, 8, 2)}</select></label>
      <label>어린이 <select name="children">${options(0, 6, 0)}</select></label>
      <button type="submit">검색</button>
      <p class="error" id="form-error"></p>
    </form>
    <p class="hint">날짜를 바꿔 가며 처음 보는 조합을 눌러 보세요.</p>
    <div id="sections"></div>`;
  const form = root.querySelector('#search');
  const select = form.elements.region;
  const error = root.querySelector('#form-error');

  api.get('/api/regions').then(({ data }) => {
    if (closed) return;
    select.innerHTML = data.regions
      .map((r) => `<option value="${r.regionId}">${fakeRegionName(r.regionId)} · ${r.regionId} (${r.propertyCount})</option>`).join('');
    renderCuration(root, data.regions, defaultCheckin(today));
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
