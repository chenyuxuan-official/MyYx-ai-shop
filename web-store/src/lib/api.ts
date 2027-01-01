import type {
  ApiResultCheckoutEmailCodeResponse,
  ApiResultListCategoryVO,
  ApiResultListProductBrandVO,
  ApiResultMockCompleteVO,
  ApiResultOrderCreateResponse,
  ApiResultOrderDetailVO,
  ApiResultOrderPaymentStatusVO,
  ApiResultOrderRevealVO,
  ApiResultOrderSummaryList,
  ApiResultProductBrandVO,
  ApiResultRedeemLookupVO,
  ApiResultRedeemPollVO,
  ApiResultRedeemSubmitVO,
  ApiResultSiteConfigVO,
  ApiResultSpecOptionsVO,
  ApiResultVoid,
  CategoryVO,
  CheckoutEmailCodeBody,
  CheckoutEmailCodeResponse,
  MockCompleteBody,
  MockCompleteVO,
  OrderCreateBody,
  OrderCreateResponse,
  OrderDetailVO,
  OrderPaymentStatusVO,
  OrderRecoveryBody,
  OrderRevealVO,
  OrderSummaryVO,
  OrderVerifyBody,
  ProductBrandVO,
  RedeemLookupVO,
  RedeemPollVO,
  RedeemSubmitVO,
  SiteConfigVO,
  SpecOptionsVO,
} from '@shop/api-types';
import { getOrderToken, saveOrderToken } from './tokenStore';

export class ApiError extends Error {
  readonly httpStatus: number;
  readonly code: number;

  constructor(message: string, httpStatus: number, code: number) {
    super(message);
    this.name = 'ApiError';
    this.httpStatus = httpStatus;
    this.code = code;
  }
}

const FRIENDLY_ERROR_MAP: Record<number, string> = {
  10001: '请检查填写的信息格式是否正确',
  10002: '操作过于频繁，请稍后再试',
  10003: '上传的文件格式或大小不符合要求',
  10004: '验证码无效或已过期，请重新获取',
  30001: '该商品或规格暂不可购买，请刷新页面查看',
  30002: '当前所选发货或支付方式暂不可用，请切换后重试',
  30003: '该规格当前暂时缺货，请稍后再试或切换其他发货方式',
  30004: '请先阅读并勾选同意购买须知',
  40001: '未找到该订单，或当前设备暂无查看权限',
  40002: '该订单已超时关闭，请重新下单',
  40003: '当前订单状态不支持此操作，请刷新页面查看最新进度',
  40004: '您有较多未支付订单，请先前往「我的订单」继续支付或等待超时关闭',
  40005: '当前订单查看凭证已失效，请通过邮箱验证码找回订单',
  40006: '单笔订单固定购买 1 件',
  50001: '当前支付渠道暂不可用，请稍后重试',
  50003: '支付结果核对中，请稍后刷新查看',
  60003: '当前库存不足，系统已为您排入优先补发队列',
};

const JARGON_PATTERN = /cookie|redis|api|adr|outbox|sql|mysql|token|exception|trace|http|stack|json|null|undefined|field|voucher_viewed_at|mustReadAck|Idempotency/i;

export function toFriendlyMessage(code: number, rawMessage?: string, httpStatus?: number): string {
  if (httpStatus === 429 || code === 10002) {
    if (rawMessage && rawMessage.trim().length > 0 && !JARGON_PATTERN.test(rawMessage)) {
      return rawMessage.trim();
    }
    return '操作过于频繁或验证次数已达上限，请稍后再试';
  }
  if (code in FRIENDLY_ERROR_MAP) {
    return FRIENDLY_ERROR_MAP[code];
  }
  if (rawMessage && rawMessage.trim().length > 0 && !JARGON_PATTERN.test(rawMessage)) {
    return rawMessage.trim();
  }
  if (httpStatus === 401 || httpStatus === 403) {
    return '当前查看凭证已过期，请通过收货邮箱验证码重新找回订单';
  }
  if (httpStatus === 404) {
    return '未找到相关信息，请确认后重试';
  }
  return '网络开小差了，请稍后重试';
}

interface Envelope<T> {
  code?: number;
  message?: string;
  data?: T;
}

async function requestEnvelope<TEnvelope extends Envelope<unknown>>(
  url: string,
  init: RequestInit = {},
  orderNoForToken?: string,
  options?: { passthroughValidationMessage?: boolean },
): Promise<TEnvelope> {
  const headers = new Headers(init.headers);
  if (init.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  const orderToken = getOrderToken(orderNoForToken);
  if (orderToken && !headers.has('X-Order-Token')) {
    headers.set('X-Order-Token', orderToken);
  }

  let response: Response;
  try {
    response = await fetch(url, {
      ...init,
      credentials: 'include',
      headers,
    });
  } catch {
    throw new ApiError('网络连接不稳定，请检查网络后重试', 0, -1);
  }

  let payload: TEnvelope | null = null;
  try {
    payload = (await response.json()) as TEnvelope;
  } catch {
    payload = null;
  }

  if (!response.ok) {
    const code = payload?.code ?? response.status;
    const rawMsg = payload?.message?.trim();
    const message =
      options?.passthroughValidationMessage && code === 10001 && rawMsg
        ? rawMsg
        : toFriendlyMessage(code, rawMsg, response.status);
    throw new ApiError(message, response.status, code);
  }

  if (!payload || payload.code !== 0) {
    const code = payload?.code ?? -1;
    const rawMsg = payload?.message?.trim();
    const message =
      options?.passthroughValidationMessage && code === 10001 && rawMsg
        ? rawMsg
        : toFriendlyMessage(code, rawMsg, response.status);
    throw new ApiError(message, response.status, code);
  }

  return payload;
}

export async function getSiteConfig(): Promise<SiteConfigVO> {
  const res = await requestEnvelope<ApiResultSiteConfigVO>('/api/shop/site-config');
  return res.data ?? {};
}

export async function getCategories(): Promise<CategoryVO[]> {
  const res = await requestEnvelope<ApiResultListCategoryVO>('/api/shop/categories');
  return res.data ?? [];
}

export async function getProducts(params?: {
  categoryId?: string;
  featured?: boolean;
}): Promise<ProductBrandVO[]> {
  const search = new URLSearchParams();
  if (params?.categoryId) {
    search.set('categoryId', params.categoryId);
  }
  if (typeof params?.featured === 'boolean') {
    search.set('featured', String(params.featured));
  }
  const qs = search.toString();
  const url = qs ? `/api/shop/products?${qs}` : '/api/shop/products';
  const res = await requestEnvelope<ApiResultListProductBrandVO>(url);
  return res.data ?? [];
}

export async function getProductBrand(brandId: string): Promise<ProductBrandVO> {
  const res = await requestEnvelope<ApiResultProductBrandVO>(
    `/api/shop/products/${encodeURIComponent(brandId)}`,
  );
  if (!res.data) {
    throw new ApiError('未找到该品牌商品', 404, 30001);
  }
  return res.data;
}

export async function getSpecOptions(specId: string): Promise<SpecOptionsVO> {
  const res = await requestEnvelope<ApiResultSpecOptionsVO>(
    `/api/shop/specs/${encodeURIComponent(specId)}/options`,
  );
  if (!res.data) {
    throw new ApiError('暂无可用购买选项', 404, 30002);
  }
  return res.data;
}

export async function sendCheckoutEmailCode(
  body: CheckoutEmailCodeBody,
): Promise<CheckoutEmailCodeResponse> {
  const res = await requestEnvelope<ApiResultCheckoutEmailCodeResponse>(
    '/api/shop/orders/email-code/send',
    {
      method: 'POST',
      body: JSON.stringify(body),
    },
  );
  return res.data ?? { cooldownSeconds: 60, expiresInSeconds: 600 };
}

export async function createOrder(
  body: OrderCreateBody,
  idempotencyKey: string,
): Promise<OrderCreateResponse> {
  const res = await requestEnvelope<ApiResultOrderCreateResponse>('/api/shop/orders', {
    method: 'POST',
    headers: {
      'Idempotency-Key': idempotencyKey,
    },
    body: JSON.stringify(body),
  });
  const data = res.data;
  if (!data || !data.orderNo) {
    throw new ApiError('创建订单失败，请稍后重试', 500, -1);
  }
  saveOrderToken(data.orderNo, data.orderAccessToken);
  return data;
}

export async function getOrderDetail(orderNo: string): Promise<OrderDetailVO> {
  const res = await requestEnvelope<ApiResultOrderDetailVO>(
    `/api/shop/orders/${encodeURIComponent(orderNo)}`,
    { method: 'GET' },
    orderNo,
  );
  if (!res.data) {
    throw new ApiError('未找到该订单', 404, 40001);
  }
  return res.data;
}

export async function getOrderPaymentStatus(
  orderNo: string,
  sync = false,
): Promise<OrderPaymentStatusVO> {
  const url = `/api/shop/orders/${encodeURIComponent(orderNo)}/payment-status?sync=${sync ? 'true' : 'false'}`;
  const res = await requestEnvelope<ApiResultOrderPaymentStatusVO>(
    url,
    { method: 'GET' },
    orderNo,
  );
  if (!res.data) {
    throw new ApiError('暂时无法获取订单状态', 500, -1);
  }
  return res.data;
}

export async function revealOrderDelivery(orderNo: string): Promise<OrderRevealVO> {
  const res = await requestEnvelope<ApiResultOrderRevealVO>(
    `/api/shop/orders/${encodeURIComponent(orderNo)}/delivery/reveal`,
    { method: 'POST' },
    orderNo,
  );
  if (!res.data) {
    throw new ApiError('暂时无法获取发货内容，请稍后重试', 500, -1);
  }
  return res.data;
}

export async function redeemLookup(code: string): Promise<RedeemLookupVO> {
  const res = await requestEnvelope<ApiResultRedeemLookupVO>('/api/redeem/lookup', {
    method: 'POST',
    body: JSON.stringify({ code }),
  });
  if (!res.data) {
    throw new ApiError('卡密核验失败，请稍后重试', 500, -1);
  }
  return res.data;
}

export async function redeemSubmit(code: string, sessionJson: string): Promise<RedeemSubmitVO> {
  const res = await requestEnvelope<ApiResultRedeemSubmitVO>(
    '/api/redeem/submit',
    {
      method: 'POST',
      body: JSON.stringify({ code, sessionJson }),
    },
    undefined,
    { passthroughValidationMessage: true },
  );
  if (!res.data) {
    throw new ApiError('提交直充请求失败，请稍后重试', 500, -1);
  }
  return res.data;
}

export async function redeemPoll(code: string, orderNo?: string): Promise<RedeemPollVO> {
  const res = await requestEnvelope<ApiResultRedeemPollVO>('/api/redeem/poll', {
    method: 'POST',
    body: JSON.stringify(orderNo ? { code, orderNo } : { code }),
  });
  if (!res.data) {
    throw new ApiError('获取直充进度失败，请稍后重试', 500, -1);
  }
  return res.data;
}

export function getGoogleExtensionDownloadUrl(code?: string): string {
  if (!code || !code.trim()) {
    return '/api/redeem/google-extension';
  }
  return `/api/redeem/google-extension?code=${encodeURIComponent(code.trim())}`;
}

export async function getRecentOrders(): Promise<OrderSummaryVO[]> {
  const res = await requestEnvelope<ApiResultOrderSummaryList>('/api/shop/orders/recent');
  const list = res.data ?? [];
  for (const item of list) {
    saveOrderToken(item.orderNo, item.orderAccessToken);
  }
  return list;
}

export async function sendRecoveryCode(body: OrderRecoveryBody): Promise<void> {
  await requestEnvelope<ApiResultVoid>('/api/shop/orders/recovery/send-code', {
    method: 'POST',
    body: JSON.stringify(body),
  });
}

export async function verifyRecoveryCode(body: OrderVerifyBody): Promise<OrderSummaryVO[]> {
  const res = await requestEnvelope<ApiResultOrderSummaryList>('/api/shop/orders/recovery/verify', {
    method: 'POST',
    body: JSON.stringify(body),
  });
  const list = res.data ?? [];
  for (const item of list) {
    saveOrderToken(item.orderNo, item.orderAccessToken);
  }
  return list;
}

export async function completeMockPayment(body: MockCompleteBody): Promise<MockCompleteVO> {
  const res = await requestEnvelope<ApiResultMockCompleteVO>('/api/callbacks/mock/complete', {
    method: 'POST',
    body: JSON.stringify(body),
  });
  return res.data ?? {};
}
