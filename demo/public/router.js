// 해시 라우터. 주소는 #/<화면>/<인자>?<파라미터> 모양이다(demo-design 2절).

export function parseHash(hash) {
  const raw = (hash || '').replace(/^#/, '') || '/';
  const [path, query = ''] = raw.split('?');
  const segments = path.split('/').filter(Boolean);
  return {
    name: segments[0] || 'home',
    args: segments.slice(1).map(decodeURIComponent),
    params: Object.fromEntries(new URLSearchParams(query)),
  };
}

// routes: { home: (route) => cleanup 함수 또는 undefined }. 화면을 바꿀 때 앞 화면의 cleanup을 부른다.
export function startRouter(routes, { win = window, notFound } = {}) {
  let cleanup = null;
  const show = () => {
    if (cleanup) cleanup();
    cleanup = null;
    const route = parseHash(win.location.hash);
    const view = routes[route.name] || notFound;
    cleanup = view ? view(route) || null : null;
  };
  win.addEventListener('hashchange', show);
  show();
}
