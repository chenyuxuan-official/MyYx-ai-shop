import { computed, reactive } from 'vue';

export type RouteName =
  | 'login'
  | 'dashboard'
  | 'orders'
  | 'order-detail'
  | 'vouchers'
  | 'catalog'
  | 'settings-upstream'
  | 'settings-payments'
  | 'settings-site'
  | 'settings-security'
  | 'ops-refunds';

export interface RouteMatch {
  name: RouteName;
  path: string;
  params: Record<string, string>;
  query: Record<string, string>;
  title: string;
  menuKey: string;
}

function parseQuery(search: string): Record<string, string> {
  const params = new URLSearchParams(search);
  const result: Record<string, string> = {};
  params.forEach((value, key) => {
    result[key] = value;
  });
  return result;
}

function resolveLegacyRedirect(
  pathname: string,
  search: string,
): { pathname: string; search: string; redirected: boolean } {
  const normalized = pathname.replace(/\/+$/, '') || '/';
  const params = new URLSearchParams(search);

  if (normalized === '/manual-orders') {
    const nextParams = new URLSearchParams();
    nextParams.set('fulfillmentType', 'MANUAL');
    const legacyId = params.get('id') || params.get('workOrderId');
    if (legacyId) {
      nextParams.set('workOrderId', legacyId);
    }
    return {
      pathname: '/orders',
      search: `?${nextParams.toString()}`,
      redirected: true,
    };
  }

  if (normalized === '/settings/fulfillment') {
    return {
      pathname: '/catalog',
      search: '',
      redirected: true,
    };
  }

  return { pathname, search, redirected: false };
}

const initialResolved = resolveLegacyRedirect(
  window.location.pathname || '/',
  window.location.search || '',
);
if (initialResolved.redirected) {
  window.history.replaceState({}, '', `${initialResolved.pathname}${initialResolved.search}`);
}

const locationState = reactive({
  pathname: initialResolved.pathname,
  search: initialResolved.search,
});

function syncFromWindow(): void {
  const resolved = resolveLegacyRedirect(
    window.location.pathname || '/',
    window.location.search || '',
  );
  if (resolved.redirected) {
    window.history.replaceState({}, '', `${resolved.pathname}${resolved.search}`);
  }
  locationState.pathname = resolved.pathname;
  locationState.search = resolved.search;
}

window.addEventListener('popstate', syncFromWindow);

function matchPath(pathname: string, search: string): RouteMatch {
  const normalized = pathname.replace(/\/+$/, '') || '/';
  const query = parseQuery(search);

  if (normalized === '/login') {
    return { name: 'login', path: '/login', params: {}, query, title: '管理员登录', menuKey: '/login' };
  }
  if (normalized === '/' || normalized === '/dashboard') {
    return {
      name: 'dashboard',
      path: '/dashboard',
      params: {},
      query,
      title: '运营总览',
      menuKey: '/dashboard',
    };
  }
  if (normalized === '/orders') {
    return { name: 'orders', path: '/orders', params: {}, query, title: '订单管理', menuKey: '/orders' };
  }
  const orderDetailMatch = /^\/orders\/([^/]+)$/.exec(normalized);
  if (orderDetailMatch) {
    return {
      name: 'order-detail',
      path: normalized,
      params: { orderNo: decodeURIComponent(orderDetailMatch[1]) },
      query,
      title: `订单详情 · ${decodeURIComponent(orderDetailMatch[1])}`,
      menuKey: '/orders',
    };
  }
  if (normalized === '/vouchers') {
    return {
      name: 'vouchers',
      path: '/vouchers',
      params: {},
      query,
      title: '卡密管理',
      menuKey: '/vouchers',
    };
  }
  if (normalized === '/catalog') {
    return {
      name: 'catalog',
      path: '/catalog',
      params: {},
      query,
      title: '商品与分类',
      menuKey: '/catalog',
    };
  }
  if (normalized === '/settings/upstream') {
    return {
      name: 'settings-upstream',
      path: '/settings/upstream',
      params: {},
      query,
      title: '上游渠道看板',
      menuKey: '/settings/upstream',
    };
  }
  if (normalized === '/settings/payments') {
    return {
      name: 'settings-payments',
      path: '/settings/payments',
      params: {},
      query,
      title: '支付渠道配置',
      menuKey: '/settings/payments',
    };
  }
  if (normalized === '/settings/site') {
    return {
      name: 'settings-site',
      path: '/settings/site',
      params: {},
      query,
      title: '站点与客服配置',
      menuKey: '/settings/site',
    };
  }
  if (normalized === '/settings/security') {
    return {
      name: 'settings-security',
      path: '/settings/security',
      params: {},
      query,
      title: '账号安全与两步验证',
      menuKey: '/settings/security',
    };
  }
  if (normalized === '/ops/refunds') {
    return {
      name: 'ops-refunds',
      path: '/ops/refunds',
      params: {},
      query,
      title: '退款与运维中心',
      menuKey: '/ops/refunds',
    };
  }

  return {
    name: 'dashboard',
    path: '/dashboard',
    params: {},
    query,
    title: '运营总览',
    menuKey: '/dashboard',
  };
}

export const currentRoute = computed<RouteMatch>(() =>
  matchPath(locationState.pathname, locationState.search),
);

export function navigateTo(
  path: string,
  options?: { replace?: boolean; query?: Record<string, string | number | boolean | undefined> },
): void {
  const [rawPath, rawSearch = ''] = path.split('?');
  const params = new URLSearchParams(rawSearch);
  if (options?.query) {
    for (const [k, v] of Object.entries(options.query)) {
      if (v !== undefined && v !== '') {
        params.set(k, String(v));
      } else {
        params.delete(k);
      }
    }
  }
  const qs = params.toString();
  const resolved = resolveLegacyRedirect(rawPath || '/', qs ? `?${qs}` : '');
  const target = `${resolved.pathname}${resolved.search}`;
  if (options?.replace || resolved.redirected) {
    window.history.replaceState({}, '', target);
  } else {
    window.history.pushState({}, '', target);
  }
  syncFromWindow();
}
