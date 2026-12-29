import { computed, reactive } from 'vue';

export type RouteName =
  | 'login'
  | 'dashboard'
  | 'orders'
  | 'order-detail'
  | 'manual-orders'
  | 'vouchers'
  | 'catalog'
  | 'settings-fulfillment'
  | 'settings-payments'
  | 'settings-site'
  | 'ops-refunds';

export interface RouteMatch {
  name: RouteName;
  path: string;
  params: Record<string, string>;
  query: Record<string, string>;
  title: string;
  menuKey: string;
}

const locationState = reactive({
  pathname: window.location.pathname || '/',
  search: window.location.search || '',
});

function syncFromWindow(): void {
  locationState.pathname = window.location.pathname || '/';
  locationState.search = window.location.search || '';
}

window.addEventListener('popstate', syncFromWindow);

function parseQuery(search: string): Record<string, string> {
  const params = new URLSearchParams(search);
  const result: Record<string, string> = {};
  params.forEach((value, key) => {
    result[key] = value;
  });
  return result;
}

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
      title: '待处理中心',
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
  if (normalized === '/manual-orders') {
    return {
      name: 'manual-orders',
      path: '/manual-orders',
      params: {},
      query,
      title: '人工代充工单',
      menuKey: '/manual-orders',
    };
  }
  if (normalized === '/vouchers') {
    return {
      name: 'vouchers',
      path: '/vouchers',
      params: {},
      query,
      title: '卡密库存池',
      menuKey: '/vouchers',
    };
  }
  if (normalized === '/catalog') {
    return {
      name: 'catalog',
      path: '/catalog',
      params: {},
      query,
      title: '商品目录',
      menuKey: '/catalog',
    };
  }
  if (normalized === '/settings/fulfillment') {
    return {
      name: 'settings-fulfillment',
      path: '/settings/fulfillment',
      params: {},
      query,
      title: '履约与发货方式',
      menuKey: '/settings/fulfillment',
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
    title: '待处理中心',
    menuKey: '/dashboard',
  };
}

export const currentRoute = computed<RouteMatch>(() =>
  matchPath(locationState.pathname, locationState.search),
);

export function navigateTo(
  path: string,
  options?: { replace?: boolean; query?: Record<string, string | number | undefined> },
): void {
  let target = path;
  if (options?.query) {
    const params = new URLSearchParams();
    for (const [k, v] of Object.entries(options.query)) {
      if (v !== undefined && v !== '') {
        params.set(k, String(v));
      }
    }
    const qs = params.toString();
    if (qs) {
      target = `${path}?${qs}`;
    }
  }
  if (options?.replace) {
    window.history.replaceState({}, '', target);
  } else {
    window.history.pushState({}, '', target);
  }
  syncFromWindow();
}
