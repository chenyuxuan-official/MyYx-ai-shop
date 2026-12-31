import { useState } from 'react';
import type { DeliveryGuideVO, OrderDetailVO, OrderRevealVO } from '@shop/api-types';
import { ApiError, revealOrderDelivery } from '../lib/api';
import {
  copyToClipboard,
  formatShanghaiTime,
  getSafeHttpUrl,
  parseDeliveryItems,
} from '../lib/format';
import { DemoVideoCard } from './DemoVideoCard';

interface DeliveryRevealSectionProps {
  detail: OrderDetailVO;
  onRevealed: () => void;
}

export function DeliveryRevealSection({ detail, onRevealed }: DeliveryRevealSectionProps) {
  const [confirmOpen, setConfirmOpen] = useState<boolean>(false);
  const [revealing, setRevealing] = useState<boolean>(false);
  const [revealData, setRevealData] = useState<OrderRevealVO | null>(null);
  const [revealError, setRevealError] = useState<string | null>(null);
  const [copiedKey, setCopiedKey] = useState<string | null>(null);

  const orderNo = detail.orderNo ?? '';
  const isManual = detail.fulfillmentType === 'MANUAL';
  const hasViewedBefore = Boolean(detail.voucherViewedAt);

  const guide: DeliveryGuideVO | undefined = revealData?.deliveryGuide ?? detail.deliveryGuide;
  const safeRedeemUrl = getSafeHttpUrl(guide?.redeemUrl);
  const safeDemoVideoUrl = getSafeHttpUrl(guide?.demoVideoUrl);

  const executeReveal = async () => {
    if (!orderNo || revealing) {
      return;
    }
    setRevealing(true);
    setRevealError(null);
    try {
      const data = await revealOrderDelivery(orderNo);
      setRevealData(data);
      setConfirmOpen(false);
      onRevealed();
    } catch (err) {
      setRevealError(err instanceof ApiError ? err.message : '获取发货内容失败，请稍后重试');
    } finally {
      setRevealing(false);
    }
  };

  const handleCopy = async (key: string, value: string) => {
    const ok = await copyToClipboard(value);
    if (ok) {
      setCopiedKey(key);
      window.setTimeout(() => {
        setCopiedKey((prev) => (prev === key ? null : prev));
      }, 2000);
    }
  };

  const deliveryItems = parseDeliveryItems(revealData?.voucherCode);

  return (
    <section className="store-card" style={{ marginTop: 18 }} aria-label="订单发货内容">
      <div className="store-checkout-head">
        <h3 className="store-checkout-title">
          {isManual ? '人工代充已完成' : '商品已发货 · 卡密与兑换指引'}
        </h3>
        {detail.voucherViewedAt ? (
          <span className="store-badge store-badge--neutral">
            首次查看：{formatShanghaiTime(detail.voucherViewedAt)}
          </span>
        ) : null}
      </div>

      {detail.deliveryEmailSentAt ? (
        <div className="store-alert store-alert--ok">
          <strong>邮件已备份：</strong>已于 {formatShanghaiTime(detail.deliveryEmailSentAt)}{' '}
          同步发送至您的收货邮箱（{detail.emailMasked ?? '已填写邮箱'}），请妥善保存。
        </div>
      ) : null}

      {revealError ? (
        <div className="store-alert store-alert--danger" role="alert">
          {revealError}
        </div>
      ) : null}

      {!revealData ? (
        <div className="store-reveal-mask">
          <div className="store-reveal-blur-preview" aria-hidden="true">
            {isManual ? '已完成代充 · 点击查看店主回执' : 'XXXX-XXXX-XXXX-XXXX'}
          </div>
          <p style={{ margin: '0 0 14px', fontSize: 13.5, color: 'var(--store-text-secondary)' }}>
            {isManual
              ? '店主已完成本次充值，点击下方按钮查看交付回执与说明。'
              : hasViewedBefore
                ? '您此前已查看过本单卡密，点击下方按钮可重新获取明文。'
                : '为保护您的数字商品安全，卡密默认遮罩保护，请确认周围环境安全后点击查看。'}
          </p>
          <button
            type="button"
            className="store-btn store-btn--accent store-btn--lg"
            disabled={revealing}
            onClick={() => {
              if (isManual || hasViewedBefore) {
                void executeReveal();
              } else {
                setConfirmOpen(true);
              }
            }}
          >
            {revealing
              ? '正在获取...'
              : isManual
                ? '查看交付回执'
                : hasViewedBefore
                  ? '重新获取卡密'
                  : '解锁并查看明文卡密'}
          </button>
        </div>
      ) : (
        <div>
          {deliveryItems.length > 0 ? (
            <div className="store-delivery-list">
              {deliveryItems.map((item, idx) => {
                const itemKey = `${idx}-${item.label}`;
                const isCopied = copiedKey === itemKey;
                const isPrimaryCard = !isManual && deliveryItems.length === 1;
                return (
                  <div
                    key={itemKey}
                    className={`store-delivery-item${isPrimaryCard ? ' store-delivery-item--featured' : ''}`}
                  >
                    <div className="store-delivery-content">
                      <span className="store-delivery-key">{item.label}</span>
                      <div className="store-delivery-code-box">
                        <span className="store-delivery-val">{item.value}</span>
                      </div>
                    </div>
                    <div className="store-delivery-actions">
                      <button
                        type="button"
                        className={`store-btn store-delivery-copy-btn ${
                          isCopied ? 'store-btn--copied' : 'store-btn--accent'
                        }`}
                        onClick={() => void handleCopy(itemKey, item.value)}
                      >
                        {isCopied
                          ? '已复制 ✓'
                          : isPrimaryCard
                            ? '一键复制卡密'
                            : '一键复制'}
                      </button>
                      {isPrimaryCard && safeRedeemUrl ? (
                        <a
                          href={safeRedeemUrl}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="store-btn store-btn--ghost store-delivery-redeem-btn"
                        >
                          {guide?.redeemBtnText || '兑换指引'} →
                        </a>
                      ) : null}
                    </div>
                  </div>
                );
              })}
              {deliveryItems.length > 1 && revealData.voucherCode ? (
                <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
                  <button
                    type="button"
                    className="store-btn store-btn--ghost store-btn--sm"
                    onClick={() => void handleCopy('all', revealData.voucherCode ?? '')}
                  >
                    {copiedKey === 'all' ? '已复制全部 ✓' : '复制全部内容'}
                  </button>
                </div>
              ) : null}
            </div>
          ) : (
            <div className="store-alert store-alert--accent">
              已完成发货，请留意您的收货邮箱或联系客服核对。
            </div>
          )}
        </div>
      )}

      {/* External Redemption Link, Step-by-Step Guide & Demo Video */}
      {guide && (safeRedeemUrl || guide.redeemGuide || safeDemoVideoUrl) ? (
        <div className="store-guide-box">
          <div className="store-guide-header">
            <strong style={{ fontSize: 15 }}>使用与兑换指引</strong>
            {safeRedeemUrl ? (
              <a
                href={safeRedeemUrl}
                target="_blank"
                rel="noopener noreferrer"
                className="store-btn store-btn--accent"
              >
                {guide.redeemBtnText || '前往兑换页'} →
              </a>
            ) : null}
          </div>
          {guide.redeemGuide ? <p className="store-guide-text">{guide.redeemGuide}</p> : null}
          {safeDemoVideoUrl ? (
            <div style={{ marginTop: 14 }}>
              <DemoVideoCard
                demoVideoUrl={safeDemoVideoUrl}
                heading="兑换指引 · 演示视频"
                title="照着演示视频快速完成兑换"
                subtitle="点击上方或右侧链接前往观看完整兑换操作演示"
                linkLabel="观看兑换演示视频"
              />
            </div>
          ) : null}
        </div>
      ) : null}

      {/* First-time Reveal Confirmation Modal */}
      {confirmOpen ? (
        <div
          className="store-modal-backdrop"
          role="dialog"
          aria-modal="true"
          aria-labelledby="reveal-confirm-title"
        >
          <div className="store-modal">
            <h4 id="reveal-confirm-title" className="store-modal-title">
              确认查看明文卡密？
            </h4>
            <p className="store-modal-body">
              首次查看将记录您的查看时间。根据数字商品消费规则，
              <strong>卡密明文展示后不支持无理由自动退款</strong>
              ，如有使用疑问请联系客服人工协助处理。请确认当前环境安全并准备好复制保存。
            </p>
            <div className="store-modal-actions">
              <button
                type="button"
                className="store-btn store-btn--ghost"
                disabled={revealing}
                onClick={() => setConfirmOpen(false)}
              >
                暂不查看
              </button>
              <button
                type="button"
                className="store-btn store-btn--accent"
                disabled={revealing}
                onClick={() => void executeReveal()}
              >
                {revealing ? '正在解锁...' : '确认并查看卡密'}
              </button>
            </div>
          </div>
        </div>
      ) : null}
    </section>
  );
}
