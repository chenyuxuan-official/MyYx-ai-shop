import { useEffect, useMemo, useState } from 'react';
import type {
  CategoryVO,
  FulfillmentOptionVO,
  PaymentOptionVO,
  ProductBrandVO,
  ProductSpecSummaryVO,
  SiteConfigVO,
  SpecOptionsVO,
} from '@shop/api-types';
import { CheckoutPanel } from '../components/CheckoutPanel';
import { StatusPill } from '../components/StatusBadges';
import {
  ApiError,
  getCategories,
  getProductBrand,
  getProducts,
  getSpecOptions,
} from '../lib/api';
import { formatPrice, formatPriceDelta, getStockMeta } from '../lib/format';
import { useRouter } from '../lib/router';

interface StorefrontPageProps {
  siteConfig: SiteConfigVO;
  brandIdParam?: string;
}

export function StorefrontPage({ siteConfig, brandIdParam }: StorefrontPageProps) {
  const { navigate } = useRouter();
  const [categories, setCategories] = useState<CategoryVO[]>([]);
  const [selectedCategoryId, setSelectedCategoryId] = useState<string>('ALL');
  const [brands, setBrands] = useState<ProductBrandVO[]>([]);
  const [activeBrandId, setActiveBrandId] = useState<string | null>(brandIdParam ?? null);
  const [selectedSpecId, setSelectedSpecId] = useState<string | null>(null);
  const [specOptions, setSpecOptions] = useState<SpecOptionsVO | null>(null);
  const [selectedFulfillmentId, setSelectedFulfillmentId] = useState<string | null>(null);
  const [selectedPaymentId, setSelectedPaymentId] = useState<string | null>(null);

  const [loadingCatalog, setLoadingCatalog] = useState<boolean>(true);
  const [loadingOptions, setLoadingOptions] = useState<boolean>(false);
  const [catalogError, setCatalogError] = useState<string | null>(null);
  const [optionsError, setOptionsError] = useState<string | null>(null);

  // Load categories + products (or focused brand)
  useEffect(() => {
    let alive = true;
    setLoadingCatalog(true);
    setCatalogError(null);

    async function load() {
      try {
        if (brandIdParam) {
          const [cats, brandDetail] = await Promise.all([
            getCategories().catch(() => [] as CategoryVO[]),
            getProductBrand(brandIdParam),
          ]);
          if (!alive) {
            return;
          }
          setCategories(cats);
          setBrands([brandDetail]);
          setActiveBrandId(brandDetail.id ?? brandIdParam);
        } else {
          const [cats, prods] = await Promise.all([getCategories(), getProducts()]);
          if (!alive) {
            return;
          }
          setCategories(cats);
          setBrands(prods);
          setActiveBrandId((prev) => {
            if (prev && prods.some((b) => b.id === prev)) {
              return prev;
            }
            return prods[0]?.id ?? null;
          });
        }
      } catch (err) {
        if (!alive) {
          return;
        }
        setCatalogError(err instanceof ApiError ? err.message : '商品信息加载失败，请稍后刷新重试');
      } finally {
        if (alive) {
          setLoadingCatalog(false);
        }
      }
    }

    void load();
    return () => {
      alive = false;
    };
  }, [brandIdParam]);

  const visibleBrands = useMemo(() => {
    if (brandIdParam || selectedCategoryId === 'ALL') {
      return brands;
    }
    return brands.filter((b) => b.categoryId === selectedCategoryId);
  }, [brands, brandIdParam, selectedCategoryId]);

  const activeBrand = useMemo(() => {
    if (visibleBrands.length === 0) {
      return null;
    }
    return visibleBrands.find((b) => b.id === activeBrandId) ?? visibleBrands[0];
  }, [visibleBrands, activeBrandId]);

  const activeSpecs = useMemo(() => activeBrand?.specs ?? [], [activeBrand]);

  // Auto-select first available spec when brand changes
  useEffect(() => {
    if (activeSpecs.length === 0) {
      setSelectedSpecId(null);
      return;
    }
    setSelectedSpecId((prev) => {
      if (prev && activeSpecs.some((s) => s.id === prev)) {
        return prev;
      }
      const inStock = activeSpecs.find((s) => s.stockStatus !== 'OUT_OF_STOCK');
      return (inStock ?? activeSpecs[0])?.id ?? null;
    });
  }, [activeSpecs]);

  const selectedSpec: ProductSpecSummaryVO | null = useMemo(
    () => activeSpecs.find((s) => s.id === selectedSpecId) ?? null,
    [activeSpecs, selectedSpecId],
  );

  // Load spec options when selectedSpecId changes
  useEffect(() => {
    if (!selectedSpecId) {
      setSpecOptions(null);
      setSelectedFulfillmentId(null);
      setSelectedPaymentId(null);
      return;
    }
    let alive = true;
    setLoadingOptions(true);
    setOptionsError(null);

    async function loadOptions(specId: string) {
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
        setOptionsError(err instanceof ApiError ? err.message : '加载规格选项失败，请重试');
      } finally {
        if (alive) {
          setLoadingOptions(false);
        }
      }
    }

    void loadOptions(selectedSpecId);
    return () => {
      alive = false;
    };
  }, [selectedSpecId]);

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

  const showCategoryBar = !brandIdParam && categories.length >= 2;
  const showBrandTabs = !brandIdParam && visibleBrands.length >= 2 && visibleBrands.length <= 4;
  const showBrandGrid = !brandIdParam && visibleBrands.length >= 5;
  const isSingleBrandFocused = !brandIdParam && visibleBrands.length === 1;
  const upcomingBrands = siteConfig.upcomingBrands ?? [];

  const payableAmount =
    selectedFulfillment?.effectivePrice ?? specOptions?.basePrice ?? selectedSpec?.price ?? '--';

  if (loadingCatalog) {
    return (
      <section className="store-card" aria-busy="true">
        <p style={{ margin: 0, color: 'var(--store-text-secondary)' }}>正在为您点亮招牌菜单...</p>
      </section>
    );
  }

  if (catalogError) {
    return (
      <section className="store-card">
        <div className="store-alert store-alert--danger">{catalogError}</div>
        <button
          type="button"
          className="store-btn store-btn--dark"
          onClick={() => window.location.reload()}
        >
          重新加载
        </button>
      </section>
    );
  }

  if (!activeBrand) {
    return (
      <section className="store-card">
        <h2 className="store-brand-name">暂无在售商品</h2>
        <p className="store-brand-desc">小铺正在补货备料中，请稍后再来看看。</p>
      </section>
    );
  }

  return (
    <div>
      {/* Adaptive Category Bar (hidden when <= 1 category) */}
      {showCategoryBar ? (
        <div className="store-category-bar" role="tablist" aria-label="商品分类">
          <button
            type="button"
            role="tab"
            aria-selected={selectedCategoryId === 'ALL'}
            className={`store-pill-tab ${selectedCategoryId === 'ALL' ? 'is-active' : ''}`}
            onClick={() => setSelectedCategoryId('ALL')}
          >
            全部商品
          </button>
          {categories.map((cat) => (
            <button
              key={cat.id ?? cat.name}
              type="button"
              role="tab"
              aria-selected={selectedCategoryId === cat.id}
              className={`store-pill-tab ${selectedCategoryId === cat.id ? 'is-active' : ''}`}
              onClick={() => {
                if (cat.id) {
                  setSelectedCategoryId(cat.id);
                }
              }}
            >
              {cat.name ?? '未命名分类'}
            </button>
          ))}
        </div>
      ) : null}

      {/* Adaptive Brand Strip: Single-brand focused upcoming tags OR 2-4 brand switcher tabs */}
      {isSingleBrandFocused || showBrandTabs ? (
        <div className="store-brand-strip">
          <div className="store-brand-tabs">
            {visibleBrands.map((b) => {
              const isSelected = b.id === activeBrand.id;
              return (
                <button
                  key={b.id ?? b.name}
                  type="button"
                  className={`store-pill-tab ${isSelected ? 'is-active' : ''}`}
                  onClick={() => {
                    if (b.id) {
                      setActiveBrandId(b.id);
                    }
                  }}
                >
                  {b.name ?? '精选品牌'}
                </button>
              );
            })}
            {upcomingBrands.map((name) => (
              <span key={name} className="store-pill-tab is-soon" aria-disabled="true">
                {name}
                <span className="store-soon-tag">筹备中</span>
              </span>
            ))}
          </div>
          <div className="store-trust-strip">
            <span>免注册直买</span>
            <span>·</span>
            <span>付款自动发货</span>
            <span>·</span>
            <span>邮箱同步备份</span>
          </div>
        </div>
      ) : null}

      {/* Adaptive Showcase Grid for 5+ brands */}
      {showBrandGrid ? (
        <div className="store-brand-grid" aria-label="品牌列表">
          {visibleBrands.map((b) => {
            const isSelected = b.id === activeBrand.id;
            return (
              <button
                key={b.id ?? b.name}
                type="button"
                className={`store-brand-grid-card ${isSelected ? 'is-active' : ''}`}
                onClick={() => {
                  if (b.id) {
                    setActiveBrandId(b.id);
                  }
                }}
              >
                <div className="store-option-top">
                  <span className="store-option-title">{b.name ?? '品牌'}</span>
                  {b.minPrice ? (
                    <span className="store-price">{formatPrice(b.minPrice, b.currency)} 起</span>
                  ) : null}
                </div>
                {b.subtitle ? <p className="store-option-desc">{b.subtitle}</p> : null}
              </button>
            );
          })}
        </div>
      ) : null}

      {/* Brand detail back link when on /brand/:brandId */}
      {brandIdParam ? (
        <div style={{ marginBottom: 14 }}>
          <button
            type="button"
            className="store-btn store-btn--ghost store-btn--sm"
            onClick={() => navigate('/')}
          >
            ← 返回全部商品
          </button>
        </div>
      ) : null}

      {/* Main 2-column Workbench */}
      <div className="store-workbench">
        <div className="store-workbench-left">
          <section className="store-card">
            <div className="store-brand-header">
              <div className="store-brand-hero-meta">
                {activeBrand.logoUrl ? (
                  <img
                    src={activeBrand.logoUrl}
                    alt={activeBrand.name ?? '品牌图标'}
                    className="store-brand-logo"
                  />
                ) : (
                  <div className="store-brand-logo-fallback" aria-hidden="true">
                    {(activeBrand.name ?? 'AI').slice(0, 1)}
                  </div>
                )}
                <div>
                  <h2 className="store-brand-name">{activeBrand.name ?? '招牌商品'}</h2>
                  <p className="store-brand-desc">
                    {activeBrand.subtitle || activeBrand.description || '精选在售规格，付款即享极速发货'}
                  </p>
                </div>
              </div>
              {activeBrand.minPrice ? (
                <div className="store-price">
                  {formatPrice(activeBrand.minPrice, activeBrand.currency)} 起
                </div>
              ) : null}
            </div>

            {activeBrand.description && activeBrand.subtitle ? (
              <p className="store-brand-desc" style={{ marginTop: 12 }}>
                {activeBrand.description}
              </p>
            ) : null}

            {/* Spec Selector */}
            <div className="store-section-title">
              <span>选择规格</span>
              <span className="store-section-hint">点击切换不同套餐</span>
            </div>

            <div className="store-spec-grid" role="radiogroup" aria-label="商品规格">
              {activeSpecs.map((spec) => {
                const isSelected = spec.id === selectedSpecId;
                const badge = getStockMeta(spec.stockStatus);
                return (
                  <button
                    key={spec.id ?? spec.name}
                    type="button"
                    role="radio"
                    aria-checked={isSelected}
                    className={`store-option-card ${isSelected ? 'is-selected' : ''} ${
                      spec.stockStatus === 'OUT_OF_STOCK' ? 'is-unavailable' : ''
                    }`}
                    onClick={() => {
                      if (spec.id) {
                        setSelectedSpecId(spec.id);
                      }
                    }}
                  >
                    <div className="store-option-top">
                      <span className="store-option-title">{spec.name ?? '标准规格'}</span>
                      <StatusPill label={badge.label} tone={badge.tone} />
                    </div>
                    {spec.description ? (
                      <p className="store-option-desc">{spec.description}</p>
                    ) : null}
                    <div className="store-option-bottom">
                      <span className="store-price">
                        {formatPrice(spec.price, activeBrand.currency)}
                      </span>
                      {isSelected ? (
                        <span className="store-badge store-badge--accent">已选中</span>
                      ) : null}
                    </div>
                  </button>
                );
              })}
            </div>

            {/* Fulfillment Switcher — Hidden when <= 1 fulfillment option per ADR-03 */}
            {optionsError ? (
              <div className="store-alert store-alert--danger" style={{ marginTop: 16 }}>
                {optionsError}
              </div>
            ) : null}

            {!loadingOptions && fulfillmentMethods.length > 1 ? (
              <div>
                <div className="store-section-title">
                  <span>选择发货方式</span>
                  <span className="store-section-hint">不同方式独立库存，可自由切换</span>
                </div>
                <div className="store-spec-grid" role="radiogroup" aria-label="发货方式">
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
                        className={`store-option-card ${isSelected ? 'is-selected' : ''} ${
                          unavailable ? 'is-unavailable' : ''
                        }`}
                        onClick={() => {
                          if (method.methodId) {
                            setSelectedFulfillmentId(method.methodId);
                          }
                        }}
                      >
                        <div className="store-option-top">
                          <span className="store-option-title">{method.name ?? '标准发货'}</span>
                          <StatusPill label={badge.label} tone={badge.tone} />
                        </div>
                        {method.description ? (
                          <p className="store-option-desc">{method.description}</p>
                        ) : null}
                        <div className="store-option-bottom">
                          <span className="store-price">
                            {formatPrice(method.effectivePrice, activeBrand.currency)}
                          </span>
                          {delta ? <span className="store-delta-tag">{delta}</span> : null}
                        </div>
                      </button>
                    );
                  })}
                </div>
              </div>
            ) : null}
          </section>
        </div>

        {/* Right Sticky Checkout Panel */}
        <div className="store-workbench-right">
          <CheckoutPanel
            brand={activeBrand}
            spec={selectedSpec}
            options={specOptions}
            optionsLoading={loadingOptions}
            selectedFulfillment={selectedFulfillment}
            selectedPayment={selectedPayment}
            onSelectPayment={setSelectedPaymentId}
          />
        </div>
      </div>

      {/* Mobile Bottom Sticky Checkout Bar */}
      <div className="store-mobile-bar">
        <div>
          <div style={{ fontSize: 12, color: 'var(--store-text-muted)' }}>
            {selectedSpec?.name ?? '请选择规格'} · 数量 × 1
          </div>
          <div className="store-price">{formatPrice(payableAmount, activeBrand.currency)}</div>
        </div>
        <button
          type="button"
          className="store-btn store-btn--dark"
          onClick={() => {
            document.getElementById('checkout-panel')?.scrollIntoView({ behavior: 'smooth' });
          }}
        >
          去填写邮箱下单
        </button>
      </div>
    </div>
  );
}
