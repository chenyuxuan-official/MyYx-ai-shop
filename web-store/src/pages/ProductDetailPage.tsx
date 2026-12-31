import { useEffect, useMemo, useState } from 'react';
import type {
  FulfillmentOptionVO,
  PaymentOptionVO,
  ProductBrandVO,
  ProductSpecSummaryVO,
  SpecOptionsVO,
} from '@shop/api-types';
import { CheckoutPanel } from '../components/CheckoutPanel';
import { DemoVideoCard } from '../components/DemoVideoCard';
import { StatusPill } from '../components/StatusBadges';
import { ApiError, getSpecOptions } from '../lib/api';
import { formatPrice, formatPriceDelta, getStockMeta } from '../lib/format';
import { Link } from '../lib/router';

interface ProductDetailPageProps {
  specId: string;
}

export function ProductDetailPage({ specId }: ProductDetailPageProps) {
  const [specOptions, setSpecOptions] = useState<SpecOptionsVO | null>(null);
  const [selectedFulfillmentId, setSelectedFulfillmentId] = useState<string | null>(null);
  const [selectedPaymentId, setSelectedPaymentId] = useState<string | null>(null);
  const [loading, setLoading] = useState<boolean>(true);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    setLoading(true);
    setErrorMsg(null);

    async function load() {
      try {
        const opts = await getSpecOptions(specId);
        if (!alive) {
          return;
        }
        setSpecOptions(opts);
        const fulfillments = opts.fulfillmentMethods ?? [];
        const firstAvailable = fulfillments.find(
          (f) => f.available !== false && f.stockStatus !== 'OUT_OF_STOCK',
        );
        setSelectedFulfillmentId((firstAvailable ?? fulfillments[0])?.methodId ?? null);
        const payments = opts.paymentMethods ?? [];
        setSelectedPaymentId(payments[0]?.paymentMethodId ?? null);
      } catch (err) {
        if (!alive) {
          return;
        }
        setSpecOptions(null);
        setSelectedFulfillmentId(null);
        setSelectedPaymentId(null);
        setErrorMsg(err instanceof ApiError ? err.message : '加载商品详情失败，请返回列表重试');
      } finally {
        if (alive) {
          setLoading(false);
        }
      }
    }

    void load();
    return () => {
      alive = false;
    };
  }, [specId]);

  const fulfillmentMethods: FulfillmentOptionVO[] = useMemo(
    () => specOptions?.fulfillmentMethods ?? [],
    [specOptions],
  );
  const selectedFulfillment: FulfillmentOptionVO | null = useMemo(
    () => fulfillmentMethods.find((f) => f.methodId === selectedFulfillmentId) ?? null,
    [fulfillmentMethods, selectedFulfillmentId],
  );
  const paymentMethods: PaymentOptionVO[] = useMemo(
    () => specOptions?.paymentMethods ?? [],
    [specOptions],
  );
  const selectedPayment: PaymentOptionVO | null = useMemo(
    () => paymentMethods.find((p) => p.paymentMethodId === selectedPaymentId) ?? null,
    [paymentMethods, selectedPaymentId],
  );

  const brandSnapshot: ProductBrandVO = useMemo(
    () => ({
      id: specOptions?.brandId,
      name: specOptions?.brandName ?? '精选商品',
      currency: 'CNY',
    }),
    [specOptions?.brandId, specOptions?.brandName],
  );

  const specSnapshot: ProductSpecSummaryVO | null = useMemo(() => {
    if (!specOptions) {
      return null;
    }
    return {
      id: specOptions.specId ?? specId,
      name: specOptions.specName,
      description: specOptions.description,
      intro: specOptions.intro,
      price: specOptions.basePrice,
      demoVideoUrl: specOptions.demoVideoUrl,
    };
  }, [specOptions, specId]);

  const payableAmount = selectedFulfillment?.effectivePrice ?? specOptions?.basePrice ?? '--';

  if (loading) {
    return (
      <div className="store-v5-detail-wrap">
        <section className="store-card" aria-busy="true">
          <p style={{ margin: 0, color: 'var(--store-text-secondary)' }}>正在加载商品详情...</p>
        </section>
      </div>
    );
  }

  if (errorMsg || !specOptions) {
    return (
      <div className="store-v5-detail-wrap">
        <section className="store-card">
          <div className="store-alert store-alert--danger">
            {errorMsg ?? '未找到该商品或已下架'}
          </div>
          <Link to="/" className="store-btn store-btn--dark">
            ← 返回全部商品
          </Link>
        </section>
      </div>
    );
  }

  const showFulfillmentSwitcher = fulfillmentMethods.length > 1;
  const singleStockMeta = selectedFulfillment
    ? getStockMeta(
        selectedFulfillment.stockStatus,
        selectedFulfillment.type,
        selectedFulfillment.manualRemaining,
      )
    : null;
  const trimmedDesc = (specOptions.description ?? '').trim();
  const trimmedIntro = (specOptions.intro ?? '').trim();
  const primaryNotice = trimmedDesc || trimmedIntro;
  const secondaryNotice =
    trimmedDesc && trimmedIntro && trimmedDesc !== trimmedIntro ? trimmedIntro : '';

  return (
    <div className="store-v5-detail-wrap">
      {/* 返回面包屑 */}
      <nav className="store-v5-breadcrumb" aria-label="页面导航">
        <Link to="/" className="store-v5-back-link">
          ← 返回商品列表
        </Link>
        <span className="store-v5-crumb-trail">
          {specOptions.brandName ? (
            <>
              <span className="store-v5-crumb-sep" aria-hidden="true">/</span>
              <span>{specOptions.brandName}</span>
            </>
          ) : null}
          <span className="store-v5-crumb-sep" aria-hidden="true">/</span>
          <strong className="store-v5-crumb-current">{specOptions.specName ?? '商品详情'}</strong>
        </span>
      </nav>

      {/* V5 单栏居中效率卡片 */}
      <section className="store-card store-v5-detail-card">
        <div className="store-v5-detail-head">
          <div className="store-v5-detail-titles">
            <div className="store-v5-detail-title-row">
              <h1 className="store-v5-detail-title">
                {specOptions.specName ?? specOptions.brandName ?? '精选商品'}
              </h1>
              {singleStockMeta ? (
                <StatusPill label={singleStockMeta.label} tone={singleStockMeta.tone} />
              ) : null}
            </div>
          </div>

          <div className="store-v5-detail-price-box">
            <div className="store-price store-price--lg">{formatPrice(payableAmount, 'CNY')}</div>
            <span className="store-qty-pill">数量 × 1</span>
          </div>
        </div>

        {primaryNotice ? (
          <div className="store-v5-detail-notice" role="note" aria-label="商品说明 · 购前必看">
            <div className="store-v5-detail-notice-head">
              <svg
                className="store-v5-detail-notice-icon"
                viewBox="0 0 20 20"
                fill="none"
                aria-hidden="true"
              >
                <path
                  d="M8.57 3.22 1.82 15a1.65 1.65 0 0 0 1.43 2.47h13.5a1.65 1.65 0 0 0 1.43-2.47L11.43 3.22a1.65 1.65 0 0 0-2.86 0Z"
                  stroke="currentColor"
                  strokeWidth="1.75"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
                <path
                  d="M10 7.5v4.2"
                  stroke="currentColor"
                  strokeWidth="1.85"
                  strokeLinecap="round"
                />
                <circle cx="10" cy="14.2" r="1" fill="currentColor" />
              </svg>
              <span className="store-v5-detail-notice-badge">商品说明 · 购前必看</span>
            </div>
            <p className="store-v5-detail-notice-primary">{primaryNotice}</p>
            {secondaryNotice ? (
              <p className="store-v5-detail-notice-secondary">{secondaryNotice}</p>
            ) : null}
          </div>
        ) : null}

        {/* 独立演示视频区（配置了合法链接才显示，完全与发货方式分离） */}
        <DemoVideoCard
          demoVideoUrl={specOptions.demoVideoUrl}
          heading="代充 / 使用演示视频"
          title="购前实操演示视频"
          subtitle="新客可先观看完整演示了解流程，老客可直接跳过下方极速下单"
          linkLabel="前往观看演示视频"
        />

        {/* 分段发货方式切换（ADR-03：仅 1 种时自动隐藏） */}
        {showFulfillmentSwitcher ? (
          <div className="store-v5-fulfill-block">
            <div className="store-v5-block-label">
              <span>选择发货方式</span>
              <span className="store-section-hint">不同方式独立库存，可自由切换</span>
            </div>
            <div className="store-v5-seg-switch" role="radiogroup" aria-label="发货方式">
              {fulfillmentMethods.map((method) => {
                const isSelected = method.methodId === selectedFulfillmentId;
                const badge = getStockMeta(
                  method.stockStatus,
                  method.type,
                  method.manualRemaining,
                );
                const delta = formatPriceDelta(method.priceDelta);
                const unavailable =
                  method.available === false || method.stockStatus === 'OUT_OF_STOCK';

                return (
                  <button
                    key={method.methodId ?? method.name}
                    type="button"
                    role="radio"
                    aria-checked={isSelected}
                    className={`store-v5-seg-item ${isSelected ? 'is-selected' : ''} ${
                      unavailable ? 'is-unavailable' : ''
                    }`}
                    onClick={() => {
                      if (method.methodId) {
                        setSelectedFulfillmentId(method.methodId);
                      }
                    }}
                  >
                    <div className="store-v5-seg-top">
                      <span className="store-v5-seg-name">{method.name ?? '标准发货'}</span>
                      <StatusPill label={badge.label} tone={badge.tone} />
                    </div>
                    <div className="store-v5-seg-meta">
                      <span className="store-price">
                        {formatPrice(method.effectivePrice, 'CNY')}
                      </span>
                      {delta ? <span className="store-delta-tag">{delta}</span> : null}
                    </div>
                    {method.description ? (
                      <span className="store-v5-seg-desc">{method.description}</span>
                    ) : null}
                  </button>
                );
              })}
            </div>
          </div>
        ) : null}

        {/* 完整复用 CheckoutPanel（单邮箱、人工代充动态字段、必读勾选、幂等防重与支付跳转） */}
        <CheckoutPanel
          brand={brandSnapshot}
          spec={specSnapshot}
          options={specOptions}
          optionsLoading={loading}
          selectedFulfillment={selectedFulfillment}
          selectedPayment={selectedPayment}
          onSelectPayment={setSelectedPaymentId}
          embedded
        />
      </section>
    </div>
  );
}
