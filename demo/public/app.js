import { createApi, loadClientId } from './api.js';
import { startRouter } from './router.js';
import { renderHome } from './home.js';
import { renderList } from './list.js';
import { renderResults } from './results.js';
import { startMeter } from './meter.js';
import { startHud } from './hud.js';
import { renderDetail } from './detail.js';
import { renderCheckout } from './checkout.js';

// 저장소 접근 자체가 던질 수 있으므로 loadClientId 안에서 잡도록 접근을 함수로 감싼다.
const lazyStorage = {
  getItem: (k) => window.localStorage.getItem(k),
  setItem: (k, v) => window.localStorage.setItem(k, v),
};
const api = createApi({ clientId: loadClientId(lazyStorage) });
const view = document.getElementById('view');

const placeholder = (title) => () => {
  view.innerHTML = `<p class="hint">${title} 화면은 아직 없습니다.</p>`;
};

startRouter({
  home: () => renderHome(view, { api }),
  list: (route) => renderList(view, { api, params: route.params }),
  property: (route) => renderDetail(view, { api, propertyId: route.args[0], params: route.params }),
  checkout: (route) => renderCheckout(view, { api, params: route.params }),
  results: () => renderResults(view),
}, {
  notFound: () => { view.innerHTML = '<p class="error">없는 주소입니다. <a href="#/">홈으로</a></p>'; },
});
startMeter(document.getElementById('meter'));
startHud(document.getElementById('hud'));
