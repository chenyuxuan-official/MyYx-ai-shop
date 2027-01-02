const SHANGHAI_TIMEZONE = 'Asia/Shanghai';

const dateTimeFormatter = new Intl.DateTimeFormat('zh-CN', {
  timeZone: SHANGHAI_TIMEZONE,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
});

const dateTimeMinuteFormatter = new Intl.DateTimeFormat('zh-CN', {
  timeZone: SHANGHAI_TIMEZONE,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
});

export function formatShanghaiTime(iso?: string | null, withSeconds = true): string {
  if (!iso) return '-';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  const formatter = withSeconds ? dateTimeFormatter : dateTimeMinuteFormatter;
  const parts = formatter.formatToParts(date);
  const map: Record<string, string> = {};
  for (const part of parts) {
    map[part.type] = part.value;
  }
  const base = `${map.year ?? ''}-${map.month ?? ''}-${map.day ?? ''} ${map.hour ?? ''}:${map.minute ?? ''}`;
  return withSeconds ? `${base}:${map.second ?? '00'}` : base;
}

export function toSafeNumber(value?: number | string | null): number {
  if (value === undefined || value === null || value === '') return 0;
  const parsed = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(parsed) ? parsed : 0;
}

export function formatAmount(amount?: string | number | null, currency = 'CNY'): string {
  if (amount === undefined || amount === null || amount === '') return '-';
  const num = typeof amount === 'number' ? amount : Number(amount);
  const formatted = Number.isNaN(num) ? String(amount) : num.toFixed(2);
  const symbol = currency === 'USD' ? '$' : '¥';
  return `${symbol}${formatted}`;
}

export function createIdempotencyKey(prefix = 'admin'): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return `${prefix}-${crypto.randomUUID()}`;
  }
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

export async function copyToClipboard(text: string): Promise<boolean> {
  if (!text) return false;
  try {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    // Fallback below
  }
  try {
    const textarea = document.createElement('textarea');
    textarea.value = text;
    textarea.style.position = 'fixed';
    textarea.style.opacity = '0';
    document.body.appendChild(textarea);
    textarea.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(textarea);
    return ok;
  } catch {
    return false;
  }
}

export type TagType = 'primary' | 'success' | 'warning' | 'danger' | 'info';

export interface StatusMeta {
  label: string;
  type: TagType;
}

const ORDER_STATUS_MAP: Record<string, StatusMeta> = {
  PENDING_PAYMENT: { label: '待支付', type: 'warning' },
  PAID: { label: '已支付', type: 'primary' },
  FULFILLING: { label: '履约中', type: 'primary' },
  COMPLETED: { label: '已完成', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' },
  EXPIRED: { label: '已过期', type: 'info' },
  REFUNDING: { label: '退款中', type: 'warning' },
  REFUNDED: { label: '已退款', type: 'danger' },
  EXCEPTION: { label: '异常待核', type: 'danger' },
  CLOSED: { label: '已关闭', type: 'info' },
};

const PAYMENT_STATUS_MAP: Record<string, StatusMeta> = {
  UNPAID: { label: '未支付', type: 'info' },
  PENDING_REVIEW: { label: '凭证待审', type: 'warning' },
  PAID: { label: '已支付', type: 'success' },
  FAILED: { label: '支付失败', type: 'danger' },
  REFUNDING: { label: '退款中', type: 'warning' },
  REFUNDED: { label: '已退款', type: 'danger' },
  EXPIRED: { label: '已超时', type: 'info' },
};

const FULFILLMENT_STATUS_MAP: Record<string, StatusMeta> = {
  PENDING: { label: '待履约', type: 'info' },
  PROCESSING: { label: '处理中', type: 'primary' },
  OUT_OF_STOCK: { label: '付款后缺货', type: 'danger' },
  DELIVERED: { label: '已交付', type: 'success' },
  FAILED: { label: '履约失败', type: 'danger' },
  CANCELLED: { label: '已取消', type: 'info' },
};

const ATTENTION_REASON_MAP: Record<string, StatusMeta> = {
  PROOF_PENDING: { label: '人工凭证待核', type: 'warning' },
  MANUAL_PENDING: { label: '人工代充待办', type: 'primary' },
  OUT_OF_STOCK: { label: '付款后缺货', type: 'danger' },
  PAID_AFTER_CANCEL: { label: '取消后到账', type: 'danger' },
  DUPLICATE_PAYMENT: { label: '重复付款', type: 'danger' },
  AMOUNT_MISMATCH: { label: '金额不符', type: 'danger' },
  PAYMENT_UNKNOWN: { label: '支付状态未知', type: 'warning' },
  REFUND_FAILED: { label: '退款失败', type: 'danger' },
  FULFILLMENT_FAILED: { label: '履约失败', type: 'danger' },
  UPSTREAM_INSUFFICIENT_BALANCE: { label: '上游余额不足', type: 'danger' },
  UPSTREAM_IP_FORBIDDEN: { label: '上游 IP 受限', type: 'danger' },
  UPSTREAM_PRICE_EXCEEDED: { label: '上游涨价熔断', type: 'danger' },
  UPSTREAM_FULFILL_FAILED: { label: '上游拉卡失败', type: 'danger' },
  LOCAL_CHECK_FAILED: { label: '本地卡复检失败', type: 'danger' },
};

const MANUAL_STATUS_MAP: Record<string, StatusMeta> = {
  PENDING: { label: '待接单', type: 'warning' },
  PROCESSING: { label: '处理中', type: 'primary' },
  COMPLETED: { label: '已完成', type: 'success' },
  FAILED: { label: '处理失败', type: 'danger' },
  CANCELLED: { label: '已取消', type: 'info' },
};

const REFUND_STATUS_MAP: Record<string, StatusMeta> = {
  PENDING_CONFIRM: { label: '待二次确认', type: 'warning' },
  PROCESSING: { label: '退款执行中', type: 'primary' },
  SUCCEEDED: { label: '退款成功', type: 'success' },
  FAILED: { label: '退款失败', type: 'danger' },
  CANCELLED: { label: '已取消', type: 'info' },
};

const OUTBOX_STATUS_MAP: Record<string, StatusMeta> = {
  PENDING: { label: '待执行', type: 'warning' },
  PROCESSING: { label: '执行中', type: 'primary' },
  SUCCEEDED: { label: '已成功', type: 'success' },
  FAILED: { label: '失败待重试', type: 'danger' },
  DEAD: { label: '死信', type: 'danger' },
};

const VOUCHER_STATUS_MAP: Record<string, StatusMeta> = {
  AVAILABLE: { label: '可用', type: 'success' },
  RESERVED: { label: '已锁定', type: 'warning' },
  DELIVERED: { label: '已发卡', type: 'primary' },
  INVALID: { label: '已作废', type: 'info' },
};

const PROOF_REVIEW_STATUS_MAP: Record<string, StatusMeta> = {
  PENDING: { label: '待审核', type: 'warning' },
  APPROVED: { label: '已通过', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' },
};

export function getOrderStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return ORDER_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export function getPaymentStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return PAYMENT_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export function getFulfillmentStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return FULFILLMENT_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export function getAttentionReasonMeta(reason?: string): StatusMeta {
  if (!reason) return { label: '异常待处理', type: 'warning' };
  if (reason === 'LOCAL_CARD_CHECK_FAILED') {
    return { label: '本地卡复检失败', type: 'danger' };
  }
  return ATTENTION_REASON_MAP[reason] ?? { label: reason, type: 'danger' };
}

export interface DeliverySourceMeta {
  label: string;
  shortLabel: string;
  type: TagType;
  toneClass: 'is-local' | 'is-upstream' | 'is-manual';
}

const DELIVERY_SOURCE_MAP: Record<string, DeliverySourceMeta> = {
  LOCAL_POOL: {
    label: '本地库存池出卡',
    shortLabel: '本地池出卡',
    type: 'warning',
    toneClass: 'is-local',
  },
  UPSTREAM_API: {
    label: '上游实时拉卡',
    shortLabel: '上游实时拉卡',
    type: 'success',
    toneClass: 'is-upstream',
  },
  MANUAL_RESCUE: {
    label: '人工救急补卡',
    shortLabel: '人工救急补卡',
    type: 'warning',
    toneClass: 'is-manual',
  },
};

export function getDeliverySourceMeta(source?: string | null): DeliverySourceMeta | null {
  if (!source || source === 'NONE') return null;
  return DELIVERY_SOURCE_MAP[source] ?? null;
}

export function getManualStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return MANUAL_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export function getRefundStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return REFUND_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export function getOutboxStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return OUTBOX_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export function getVoucherStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return VOUCHER_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export function getProofReviewStatusMeta(status?: string): StatusMeta {
  if (!status) return { label: '-', type: 'info' };
  return PROOF_REVIEW_STATUS_MAP[status] ?? { label: status, type: 'info' };
}

export const ORDER_STATUS_OPTIONS = Object.entries(ORDER_STATUS_MAP).map(([value, meta]) => ({
  value,
  label: meta.label,
}));

export const PAYMENT_STATUS_OPTIONS = Object.entries(PAYMENT_STATUS_MAP).map(([value, meta]) => ({
  value,
  label: meta.label,
}));

export const FULFILLMENT_STATUS_OPTIONS = Object.entries(FULFILLMENT_STATUS_MAP).map(([value, meta]) => ({
  value,
  label: meta.label,
}));

export const ATTENTION_REASON_OPTIONS = Object.entries(ATTENTION_REASON_MAP).map(([value, meta]) => ({
  value,
  label: meta.label,
}));

export function normalizeFulfillmentType(
  raw?: string | null,
): '' | 'VOUCHER' | 'UPSTREAM_API' | 'MANUAL' {
  if (!raw) return '';
  const upper = raw.trim().toUpperCase();
  if (upper === 'UPSTREAM_API') return 'UPSTREAM_API';
  if (upper === 'VOUCHER' || upper === 'AUTO_VOUCHER' || upper === 'AUTO_CARD') return 'VOUCHER';
  if (upper === 'MANUAL' || upper === 'MANUAL_RECHARGE' || upper === 'MANUAL_TOPUP') return 'MANUAL';
  return '';
}

export function getFulfillmentTypeMeta(type?: string): StatusMeta {
  const normalized = normalizeFulfillmentType(type);
  if (normalized === 'UPSTREAM_API') return { label: '上游自动发卡', type: 'primary' };
  if (normalized === 'MANUAL') return { label: '人工代充', type: 'warning' };
  if (normalized === 'VOUCHER') return { label: '自动发卡', type: 'success' };
  return { label: type || '-', type: 'info' };
}

export function getSpecStatusMeta(status?: string): StatusMeta {
  if (status === 'ON_SALE') return { label: '已上架', type: 'success' };
  if (status === 'OFFLINE') return { label: '已下架', type: 'info' };
  if (status === 'DRAFT') return { label: '草稿', type: 'warning' };
  if (status === 'ARCHIVED') return { label: '已归档', type: 'info' };
  return { label: status || '-', type: 'info' };
}

export function getPoolStatusMeta(status?: string): StatusMeta {
  if (status === 'ACTIVE') return { label: '启用中', type: 'success' };
  if (status === 'PAUSED') return { label: '已暂停', type: 'info' };
  return { label: status || '-', type: 'info' };
}

export function getPaymentChannelLabel(channelType?: string): string {
  if (!channelType) return '其他渠道';
  if (channelType === 'MANUAL_QR') return '人工收款码';
  if (channelType === 'ZPAY' || channelType === 'ALIPAY_GATEWAY' || channelType === 'GATEWAY') {
    return '在线聚合支付';
  }
  if (channelType === 'MOCK') return '本地测试通道';
  return channelType;
}

export const REFUND_MODE_LABELS: Record<string, string> = {
  ORIGINAL_ROUTE: '原路退回（支付网关接口）',
  OFFLINE_RECORD: '线下人工退款登记',
};

export function getRefundModeLabel(mode?: string): string {
  if (!mode) return '-';
  return REFUND_MODE_LABELS[mode] ?? mode;
}
