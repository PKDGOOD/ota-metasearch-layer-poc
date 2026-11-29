import { createApi, loadClientId } from './api.js';
import { startRouter } from './router.js';
import { renderHome } from './home.js';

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
  list: placeholder('리스트'),
  property: placeholder('상세'),
  checkout: placeholder('결제 진입'),
  results: placeholder('실험 결과'),
}, {
  notFound: () => { view.innerHTML = '<p class="error">없는 주소입니다. <a href="#/">홈으로</a></p>'; },
});
