import { useEffect, useState } from 'react';
import { formatCountdown, formatPrice } from '../lib/format';

interface InSiteQrCashierProps {
  payUrl: string;
  totalAmount?: string;
  currency?: string;
  subChannel?: string;
  remainingMs: number;
  copiedAmount: boolean;
  onCopyAmount: () => void;
}

export function InSiteQrCashier({
  payUrl,
  totalAmount,
  currency,
  subChannel,
  remainingMs,
  copiedAmount,
  onCopyAmount,
}: InSiteQrCashierProps) {
  const [qrDataUrl, setQrDataUrl] = useState<string | null>(null);
  const [qrError, setQrError] = useState<string | null>(null);

  const isWechat = /^weixin:\/\/wxpay\//i.test(payUrl.trim()) || subChannel === 'WXPAY' || subChannel === 'WECHAT';
  const appName = isWechat ? '微信' : '支付宝';

  useEffect(() => {
    let cancelled = false;
    setQrDataUrl(null);
    setQrError(null);

    async function renderQr() {
      try {
        const mod = await import('qrcode');
        const QRCode = mod.default ?? mod;
        const dataUrl = await QRCode.toDataURL(payUrl, {
          width: 240,
          margin: 2,
          errorCorrectionLevel: 'M',
        });
        if (!cancelled) {
          setQrDataUrl(dataUrl);
        }
      } catch {
        if (!cancelled) {
          setQrError('付款二维码生成失败，请点击下方刷新状态或刷新页面重试');
        }
      }
    }

    void renderQr();
    return () => {
      cancelled = true;
    };
  }, [payUrl]);

  return (
    <section className="store-insite-cashier" aria-label="站内扫码收银台">
      <div className="store-insite-cashier-head">
        <div className="store-insite-cashier-title-wrap">
          <span className="store-insite-cashier-badge">{appName}扫码付</span>
          <span className="store-insite-cashier-title">站内安全收银台</span>
        </div>
        <div className="store-insite-cashier-timer" aria-live="polite">
          <span className="store-insite-cashier-timer-label">剩余支付时间</span>
          <span className="store-insite-cashier-clock">
            {remainingMs > 0 ? formatCountdown(remainingMs) : '00:00'}
          </span>
        </div>
      </div>

      <div className="store-insite-cashier-body">
        <div className="store-insite-qr-col">
          <div className="store-insite-qr-frame">
            {qrDataUrl ? (
              <img
                src={qrDataUrl}
                alt={`${appName}付款二维码`}
                width={240}
                height={240}
                className="store-insite-qr-img"
              />
            ) : qrError ? (
              <div className="store-insite-qr-fallback" role="alert">
                {qrError}
              </div>
            ) : (
              <div className="store-insite-qr-skeleton" aria-busy="true">
                正在生成高清付款码...
              </div>
            )}
          </div>
          <p className="store-insite-qr-caption">
            请使用手机<strong>{appName}「扫一扫」</strong>完成付款
          </p>
        </div>

        <div className="store-insite-info-col">
          <div className="store-insite-amount-card">
            <span className="store-insite-amount-label">应付金额</span>
            <div className="store-insite-amount-row">
              <strong className="store-insite-amount-val">
                {formatPrice(totalAmount, currency)}
              </strong>
              <button
                type="button"
                className={`store-btn store-btn--sm ${copiedAmount ? 'store-btn--copied' : 'store-btn--soft'}`}
                onClick={onCopyAmount}
              >
                {copiedAmount ? '已复制 ✓' : '复制金额'}
              </button>
            </div>
          </div>

          <div className="store-insite-listen-box" role="status" aria-live="polite">
            <div className="store-insite-listen-head">
              <span className="store-insite-listen-dot" aria-hidden="true" />
              <span>付款后约 2~3 秒自动出卡</span>
            </div>
            <p className="store-insite-listen-desc">
              页面正在自动监听到账状态，付款完成后将立刻展示卡密并同步发送至您的收货邮箱，请勿重复支付。
            </p>
          </div>

          <a
            href={payUrl}
            className="store-btn store-btn--accent store-btn--lg store-btn--full store-insite-qr-mobile-cta"
          >
            {isWechat ? '一键打开微信付款 ↗' : '一键打开支付宝 App 付款 ↗'}
          </a>
        </div>
      </div>
    </section>
  );
}
