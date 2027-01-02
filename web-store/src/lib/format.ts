export type BadgeTone = 'ok' | 'warn' | 'danger' | 'neutral' | 'accent';

export interface StatusMeta {
  label: string;
  tone: BadgeTone;
}

export function formatShanghaiTime(iso?: string, withSeconds = false): string {
  if (!iso) {
    return '--';
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return '--';
  }
  const formatter = new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    ...(withSeconds ? { second: '2-digit' } : {}),
    hour12: false,
  });
  const parts = formatter.formatToParts(date);
  const get = (type: Intl.DateTimeFormatPartTypes): string =>
    parts.find((p) => p.type === type)?.value ?? '00';
  const base = `${get('year')}-${get('month')}-${get('day')} ${get('hour')}:${get('minute')}`;
  return withSeconds ? `${base}:${get('second')}` : base;
}

export function formatPrice(amount?: string, currency = 'CNY'): string {
  if (!amount) {
    return '--';
  }
  const symbol = currency === 'USD' ? '$' : '¥';
  return `${symbol}${amount}`;
}

export function formatPriceDelta(delta?: string): string | null {
  if (!delta) {
    return null;
  }
  const trimmed = delta.trim();
  const numeric = Number(trimmed);
  if (!Number.isFinite(numeric) || numeric === 0) {
    return null;
  }
  const absStr = trimmed.startsWith('-') || trimmed.startsWith('+') ? trimmed.slice(1) : trimmed;
  return numeric > 0 ? `+¥${absStr}` : `-¥${absStr}`;
}

export function formatCountdown(remainingMs: number): string {
  if (remainingMs <= 0) {
    return '00:00';
  }
  const totalSec = Math.ceil(remainingMs / 1000);
  const hours = Math.floor(totalSec / 3600);
  const minutes = Math.floor((totalSec % 3600) / 60);
  const seconds = totalSec % 60;
  const pad = (n: number): string => String(n).padStart(2, '0');
  if (hours > 0) {
    return `${pad(hours)}:${pad(minutes)}:${pad(seconds)}`;
  }
  return `${pad(minutes)}:${pad(seconds)}`;
}

export function generateIdempotencyKey(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  const hex = () => Math.floor(Math.random() * 0xffffffff).toString(16).padStart(8, '0');
  return `${hex()}-${hex().slice(0, 4)}-4${hex().slice(0, 3)}-a${hex().slice(0, 3)}-${hex()}${hex().slice(0, 4)}`;
}

export function isMockPayUrl(payUrl?: string): boolean {
  if (!payUrl) {
    return false;
  }
  return /[?&]mockPay=1(?:&|$)/.test(payUrl);
}

export function isInSiteQrPayUrl(payUrl?: string): boolean {
  if (!payUrl) {
    return false;
  }
  const trimmed = payUrl.trim();
  return /^https:\/\/qr\.alipay\.com\//i.test(trimmed) || /^weixin:\/\/wxpay\//i.test(trimmed);
}

export function isInternalPath(url?: string): boolean {
  if (!url) {
    return false;
  }
  return url.startsWith('/') && !url.startsWith('//');
}

export function getSafeHttpUrl(raw?: string): string | null {
  if (!raw) {
    return null;
  }
  const trimmed = raw.trim();
  if (!/^https?:\/\//i.test(trimmed)) {
    return null;
  }
  return trimmed;
}

export function isDirectVideoUrl(url: string): boolean {
  const withoutHash = url.split('#')[0] ?? url;
  const withoutQuery = withoutHash.split('?')[0] ?? withoutHash;
  return /\.(mp4|webm)$/i.test(withoutQuery);
}

export function getStockMeta(
  stockStatus?: string,
  fulfillmentType?: string,
  manualRemaining?: number,
): StatusMeta {
  if (fulfillmentType === 'MANUAL') {
    if (stockStatus === 'OUT_OF_STOCK') {
      return { label: '暂停接单', tone: 'danger' };
    }
    if (typeof manualRemaining === 'number' && manualRemaining > 0 && manualRemaining <= 5) {
      return { label: `仅剩 ${manualRemaining} 单`, tone: 'warn' };
    }
    if (stockStatus === 'LOW_STOCK') {
      return { label: '余单紧张', tone: 'warn' };
    }
    return { label: '人工接单中', tone: 'ok' };
  }

  switch (stockStatus) {
    case 'IN_STOCK':
      return { label: '现货充足', tone: 'ok' };
    case 'LOW_STOCK':
      return { label: '少量余货', tone: 'warn' };
    case 'BACKORDER':
      return { label: '缺货可订 / 补货后发', tone: 'warn' };
    case 'OUT_OF_STOCK':
      return { label: '暂时缺货', tone: 'danger' };
    default:
      return { label: '可下单', tone: 'ok' };
  }
}

export function getOrderStatusMeta(status?: string): StatusMeta {
  switch (status) {
    case 'PENDING_PAYMENT':
      return { label: '待付款', tone: 'accent' };
    case 'PAID':
      return { label: '已付款', tone: 'ok' };
    case 'COMPLETED':
      return { label: '已完成', tone: 'ok' };
    case 'CANCELLED':
      return { label: '已关闭', tone: 'neutral' };
    case 'REFUNDING':
      return { label: '退款中', tone: 'warn' };
    case 'REFUNDED':
      return { label: '已退款', tone: 'neutral' };
    case 'EXCEPTION':
    case 'PAID_AFTER_CANCEL':
      return { label: '订单异常', tone: 'danger' };
    default:
      return { label: '处理中', tone: 'neutral' };
  }
}

export function getPaymentStatusMeta(status?: string): StatusMeta {
  switch (status) {
    case 'UNPAID':
    case 'PENDING':
      return { label: '未支付', tone: 'accent' };
    case 'PAID':
      return { label: '已支付', tone: 'ok' };
    case 'FAILED':
    case 'CLOSED':
      return { label: '支付关闭', tone: 'neutral' };
    case 'PAYMENT_UNKNOWN':
      return { label: '支付待核对', tone: 'warn' };
    case 'REFUNDING':
      return { label: '退款中', tone: 'warn' };
    case 'REFUNDED':
      return { label: '已退款', tone: 'neutral' };
    default:
      return { label: '确认中', tone: 'neutral' };
  }
}

export function getFulfillmentStatusMeta(status?: string, fulfillmentType?: string): StatusMeta {
  switch (status) {
    case 'NOT_STARTED':
      return {
        label: fulfillmentType === 'MANUAL' ? '待接单' : '待发货',
        tone: 'neutral',
      };
    case 'PENDING':
      return {
        label:
          fulfillmentType === 'MANUAL'
            ? '待接单'
            : fulfillmentType === 'UPSTREAM_API'
              ? '正在提取卡密'
              : '待发货',
        tone: fulfillmentType === 'UPSTREAM_API' ? 'accent' : 'neutral',
      };
    case 'PROCESSING':
      return {
        label:
          fulfillmentType === 'MANUAL'
            ? '正在为您充值'
            : fulfillmentType === 'UPSTREAM_API'
              ? '正在提取卡密'
              : '发货中',
        tone: 'accent',
      };
    case 'DELIVERED':
      return { label: '已发货', tone: 'ok' };
    case 'OUT_OF_STOCK':
      return {
        label: fulfillmentType === 'UPSTREAM_API' ? '人工优先配货中' : '补货排单中',
        tone: 'warn',
      };
    case 'FAILED':
    case 'FULFILL_FAILED':
      return { label: '发货异常', tone: 'danger' };
    case 'CANCELLED':
      return { label: '已终止', tone: 'neutral' };
    default:
      return { label: '待处理', tone: 'neutral' };
  }
}

export function getPaymentChannelLabel(channelType?: string, subChannel?: string): string {
  if (channelType === 'MANUAL_QR') {
    return '扫码转账支付';
  }
  if (subChannel === 'ALIPAY') {
    return '支付宝';
  }
  if (subChannel === 'WXPAY' || subChannel === 'WECHAT') {
    return '微信支付';
  }
  return '在线支付';
}

export interface DeliveryLineItem {
  label: string;
  value: string;
  isUrl?: boolean;
}

export function parseDeliveryItems(raw?: string): DeliveryLineItem[] {
  if (!raw) {
    return [];
  }
  const lines = raw
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0);

  if (lines.length === 0) {
    return [];
  }

  if (lines.length === 1) {
    const single = lines[0];
    if (single.includes('----')) {
      const parts = single.split('----').map((p) => p.trim()).filter(Boolean);
      if (parts.length === 2) {
        return [
          { label: '账号', value: parts[0] },
          { label: '密码 / 密钥', value: parts[1] },
        ];
      }
    }
    return [{ label: '卡密内容', value: single, isUrl: /^https?:\/\//i.test(single) }];
  }

  return lines.map((line, index) => {
    const colonMatch = /^([^:：]{1,12})[:：]\s*(.+)$/.exec(line);
    if (colonMatch) {
      const val = colonMatch[2].trim();
      return {
        label: colonMatch[1].trim(),
        value: val,
        isUrl: /^https?:\/\//i.test(val),
      };
    }
    return {
      label: `内容 ${index + 1}`,
      value: line,
      isUrl: /^https?:\/\//i.test(line),
    };
  });
}

export async function copyToClipboard(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    // fallback below
  }
  try {
    const textarea = document.createElement('textarea');
    textarea.value = text;
    textarea.style.position = 'fixed';
    textarea.style.opacity = '0';
    document.body.appendChild(textarea);
    textarea.focus();
    textarea.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(textarea);
    return ok;
  } catch {
    return false;
  }
}
