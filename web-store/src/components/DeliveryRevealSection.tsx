import { useState } from 'react';
import type { DeliveryGuideVO, OrderDetailVO, OrderRevealVO } from '@shop/api-types';
import { ApiError, revealOrderDelivery } from '../lib/api';
import {
  copyToClipboard,
  formatShanghaiTime,
  getSafeHttpUrl,
  parseDeliveryItems,
} from '../lib/format';
import { Link } from '../lib/router';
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
  const isUpstreamApi = detail.fulfillmentType === 'UPSTREAM_API';
  const hasViewedBefore = Boolean(detail.voucherViewedAt);

  const guide: DeliveryGuideVO | undefined = revealData?.deliveryGuide ?? detail.deliveryGuide;
  const safeRedeemUrl = getSafeHttpUrl(guide?.redeemUrl);
  const safeDemoVideoUrl = getSafeHttpUrl(guide?.demoVideoUrl);
  const effectiveRedeemMode = revealData?.redeemMode ?? detail.redeemMode ?? null;
  const useInSiteRedeem = effectiveRedeemMode === 'IN_SITE_PROXY';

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
            !isManual && deliveryItems.length === 1 && (isUpstreamApi || useInSiteRedeem || safeRedeemUrl) ? (
              <div className="store-b-step-card">
                <div className="store-b-step-card-head">
                  <span className="store-b-step-card-title">跟着两步完成激活</span>
                  <span className="store-b-step-card-eta">全程约 30 秒</span>
                </div>

                {/* 步骤 1：复制卡密 */}
                <div className="store-b-step-block">
                  <div className="store-b-step-num-row">
                    <span className="store-b-step-badge">
                      <span className="store-b-step-num">1</span>
                      <span>复制您的专属卡密</span>
                    </span>
                    <span className="store-b-step-hint">请妥善保存</span>
                  </div>
                  <div className="store-b-code-line">
                    <span className="store-b-code-text">{deliveryItems[0].value}</span>
                    <button
                      type="button"
                      className={`store-b-copy-btn${copiedKey === 'primary' ? ' is-copied' : ''}`}
                      onClick={() => void handleCopy('primary', deliveryItems[0].value)}
                    >
                      {copiedKey === 'primary' ? '已复制 ✓' : '一键复制'}
                    </button>
                  </div>
                </div>

                {/* 步骤 2：打开兑换页（站内直充零跳转 / 外部白标页） */}
                {useInSiteRedeem || safeRedeemUrl ? (
                  <div className="store-b-step-block">
                    <div className="store-b-step-num-row">
                      <span className="store-b-step-badge">
                        <span className="store-b-step-num">2</span>
                        <span>打开兑换页粘贴激活</span>
                      </span>
                      <span className="store-b-step-hint">
                        {useInSiteRedeem ? '站内直充 · 零跳转' : '白标专属通道'}
                      </span>
                    </div>
                    {useInSiteRedeem ? (
                      <Link
                        to={`/redeem?code=${encodeURIComponent(deliveryItems[0].value)}`}
                        className="store-b-redeem-btn"
                      >
                        直达站内直充页完成充值 →
                      </Link>
                    ) : safeRedeemUrl ? (
                      <a
                        href={safeRedeemUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        className="store-b-redeem-btn"
                      >
                        {guide?.redeemBtnText || '直达白标兑换页完成充值'} →
                      </a>
                    ) : null}
                  </div>
                ) : null}

                {/* 邮件备份确认条 */}
                {detail.deliveryEmailSentAt ? (
                  <div className="store-b-mail-ok">
                    <span className="store-b-mail-ok-ic" aria-hidden="true">
                      ✓
                    </span>
                    <span>
                      <strong>已同步发邮件：</strong>卡密与兑换网址已于{' '}
                      {formatShanghaiTime(detail.deliveryEmailSentAt, true)} 备份至{' '}
                      <strong>{detail.emailMasked ?? '您的收货邮箱'}</strong>，随时可查。
                    </span>
                  </div>
                ) : null}
              </div>
            ) : (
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
                        {isPrimaryCard && useInSiteRedeem ? (
                          <Link
                            to={`/redeem?code=${encodeURIComponent(item.value)}`}
                            className="store-btn store-btn--ghost store-delivery-redeem-btn"
                          >
                            前往站内直充 →
                          </Link>
                        ) : isPrimaryCard && safeRedeemUrl ? (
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
            )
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
