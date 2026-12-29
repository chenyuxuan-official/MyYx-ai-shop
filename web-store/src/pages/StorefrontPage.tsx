import { useEffect, useMemo, useState } from 'react';
import type {
  CategoryVO,
  ProductBrandVO,
  ProductSpecSummaryVO,
  SiteConfigVO,
} from '@shop/api-types';
import { StatusPill } from '../components/StatusBadges';
import { ApiError, getCategories, getProductBrand, getProducts } from '../lib/api';
import { formatPrice, getSafeHttpUrl, getStockMeta } from '../lib/format';
import { useRouter } from '../lib/router';

interface StorefrontPageProps {
  siteConfig: SiteConfigVO;
  brandIdParam?: string;
}

type FulfillmentFilter = 'ALL' | 'VOUCHER' | 'MANUAL';

interface CatalogRow {
  brand: ProductBrandVO;
  spec: ProductSpecSummaryVO;
  displayName: string;
  summaryText: string;
  fulfillmentTypes: string[];
  hasDemoVideo: boolean;
}

function getFulfillmentTypeLabel(type: string): string {
  if (type === 'VOUCHER') {
    return '自动发卡';
  }
  if (type === 'MANUAL') {
    return '人工代充';
  }
  return type;
}

export function StorefrontPage({ siteConfig, brandIdParam }: StorefrontPageProps) {
  const { navigate } = useRouter();
  const [categories, setCategories] = useState<CategoryVO[]>([]);
  const [selectedCategoryId, setSelectedCategoryId] = useState<string>('ALL');
  const [brands, setBrands] = useState<ProductBrandVO[]>([]);
  const [searchKeyword, setSearchKeyword] = useState<string>('');
  const [fulfillmentFilter, setFulfillmentFilter] = useState<FulfillmentFilter>('ALL');

  const [loadingCatalog, setLoadingCatalog] = useState<boolean>(true);
  const [catalogError, setCatalogError] = useState<string | null>(null);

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
        } else {
          const [cats, prods] = await Promise.all([getCategories(), getProducts()]);
          if (!alive) {
            return;
          }
          setCategories(cats);
          setBrands(prods);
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

  // Flatten brands -> specs for V5 dense catalog table
  const allRows = useMemo<CatalogRow[]>(() => {
    const rows: CatalogRow[] = [];
    for (const brand of brands) {
      const brandName = (brand.name ?? '').trim();
      for (const spec of brand.specs ?? []) {
        const specName = (spec.name ?? '').trim();
        const displayName =
          brandName && specName && !specName.toLowerCase().includes(brandName.toLowerCase())
            ? `${brandName} · ${specName}`
            : specName || brandName || '标准商品';
        const summaryText =
          spec.description?.trim() ||
          spec.intro?.trim() ||
          brand.subtitle?.trim() ||
          brand.description?.trim() ||
          '免注册直买，付款后自动发卡并同步发至邮箱';
        const types = (spec.fulfillmentTypes ?? []).filter(
          (t): t is string => typeof t === 'string' && t.length > 0,
        );
        rows.push({
          brand,
          spec,
          displayName,
          summaryText,
          fulfillmentTypes: types,
          hasDemoVideo: Boolean(getSafeHttpUrl(spec.demoVideoUrl)),
        });
      }
    }
    return rows;
  }, [brands]);

  const categorySpecCounts = useMemo(() => {
    const map = new Map<string, number>();
    for (const row of allRows) {
      const cid = row.brand.categoryId;
      if (cid) {
        map.set(cid, (map.get(cid) ?? 0) + 1);
      }
    }
    return map;
  }, [allRows]);

  const filteredRows = useMemo(() => {
    const kw = searchKeyword.trim().toLowerCase();
    return allRows.filter((row) => {
      if (!brandIdParam && selectedCategoryId !== 'ALL') {
        if (row.brand.categoryId !== selectedCategoryId) {
          return false;
        }
      }
      if (fulfillmentFilter !== 'ALL') {
        if (!row.fulfillmentTypes.includes(fulfillmentFilter)) {
          return false;
        }
      }
      if (kw.length > 0) {
        const haystack = [
          row.displayName,
          row.brand.name ?? '',
          row.spec.name ?? '',
          row.summaryText,
        ]
          .join(' ')
          .toLowerCase();
        if (!haystack.includes(kw)) {
          return false;
        }
      }
      return true;
    });
  }, [allRows, brandIdParam, selectedCategoryId, fulfillmentFilter, searchKeyword]);

  const upcomingBrands = useMemo(() => {
    const existingNames = new Set(
      [
        ...categories.map((c) => (c.name ?? '').toLowerCase()),
        ...brands.map((b) => (b.name ?? '').toLowerCase()),
      ].filter(Boolean),
    );
    return (siteConfig.upcomingBrands ?? []).filter((name) => {
      const lower = name.toLowerCase();
      for (const existing of existingNames) {
        if (existing.includes(lower) || lower.includes(existing)) {
          return false;
        }
      }
      return true;
    });
  }, [categories, brands, siteConfig.upcomingBrands]);

  const openSpecDetail = (specId?: string) => {
    if (!specId) {
      return;
    }
    navigate(`/product/${encodeURIComponent(specId)}`);
  };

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

  if (allRows.length === 0) {
    return (
      <section className="store-card">
        <h2 className="store-brand-name">暂无在售商品</h2>
        <p className="store-brand-desc">小铺正在补货备料中，请稍后再来看看。</p>
      </section>
    );
  }

  return (
    <div className="store-v5-shell">
      {/* 左侧细分类栏 */}
      <aside className="store-v5-aside" aria-label="商品分类">
        <div className="store-v5-aside-title">全部分类</div>

        {brandIdParam ? (
          <div className="store-v5-cat-list">
            <button
              type="button"
              className="store-v5-cat-item is-active"
              onClick={() => navigate('/')}
            >
              <span>{brands[0]?.name ?? '当前品牌'}</span>
              <span className="store-v5-cat-count">{allRows.length}</span>
            </button>
            <button
              type="button"
              className="store-v5-cat-item"
              onClick={() => navigate('/')}
            >
              <span>← 查看全部商品</span>
            </button>
          </div>
        ) : (
          <div className="store-v5-cat-list" role="tablist" aria-label="商品分类筛选">
            <button
              type="button"
              role="tab"
              aria-selected={selectedCategoryId === 'ALL'}
              className={`store-v5-cat-item ${selectedCategoryId === 'ALL' ? 'is-active' : ''}`}
              onClick={() => setSelectedCategoryId('ALL')}
            >
              <span>全部商品</span>
              <span className="store-v5-cat-count">{allRows.length}</span>
            </button>

            {categories.map((cat) => {
              const cid = cat.id ?? '';
              const isActive = cid !== '' && selectedCategoryId === cid;
              const count = cid ? (categorySpecCounts.get(cid) ?? 0) : 0;
              return (
                <button
                  key={cid || cat.name}
                  type="button"
                  role="tab"
                  aria-selected={isActive}
                  className={`store-v5-cat-item ${isActive ? 'is-active' : ''}`}
                  onClick={() => {
                    if (cid) {
                      setSelectedCategoryId(cid);
                    }
                  }}
                >
                  <span>{cat.name ?? '未命名分类'}</span>
                  <span className="store-v5-cat-count">{count}</span>
                </button>
              );
            })}

            {upcomingBrands.length > 0 ? (
              <div className="store-v5-upcoming-group">
                <div className="store-v5-aside-sub">即将上新</div>
                {upcomingBrands.map((name) => (
                  <div key={name} className="store-v5-cat-item is-soon" aria-disabled="true">
                    <span>{name} 系列</span>
                    <span className="store-soon-tag">筹备中</span>
                  </div>
                ))}
              </div>
            ) : null}
          </div>
        )}
      </aside>

      {/* 右侧主清单区 */}
      <section className="store-v5-main" aria-label="商品清单">
        <div className="store-v5-filter-bar">
          <div className="store-v5-search-wrap">
            <span className="store-v5-search-icon" aria-hidden="true">
              🔍
            </span>
            <input
              type="search"
              className="store-v5-search-input"
              placeholder="输入关键词快速定位商品（如 Plus / Pro / Gemini / Claude）..."
              value={searchKeyword}
              onChange={(e) => setSearchKeyword(e.target.value)}
              aria-label="搜索商品"
            />
          </div>

          <div className="store-v5-filter-chips" role="group" aria-label="发货方式筛选">
            <button
              type="button"
              className={`store-v5-chip ${fulfillmentFilter === 'ALL' ? 'is-active' : ''}`}
              onClick={() => setFulfillmentFilter('ALL')}
            >
              全部方式
            </button>
            <button
              type="button"
              className={`store-v5-chip ${fulfillmentFilter === 'VOUCHER' ? 'is-active' : ''}`}
              onClick={() => setFulfillmentFilter('VOUCHER')}
            >
              自动发卡
            </button>
            <button
              type="button"
              className={`store-v5-chip ${fulfillmentFilter === 'MANUAL' ? 'is-active' : ''}`}
              onClick={() => setFulfillmentFilter('MANUAL')}
            >
              人工代充
            </button>
          </div>
        </div>

        {filteredRows.length === 0 ? (
          <div className="store-v5-empty">
            <p style={{ margin: '0 0 12px', color: 'var(--store-text-secondary)' }}>
              没有找到符合当前筛选条件的商品。
            </p>
            <button
              type="button"
              className="store-btn store-btn--ghost store-btn--sm"
              onClick={() => {
                setSelectedCategoryId('ALL');
                setFulfillmentFilter('ALL');
                setSearchKeyword('');
              }}
            >
              重置筛选条件
            </button>
          </div>
        ) : (
          <div className="store-v5-table">
            <div className="store-v5-table-head" aria-hidden="true">
              <span>商品与简介</span>
              <span>发货方式</span>
              <span>库存状态</span>
              <span>价格</span>
              <span style={{ textAlign: 'right' }}>操作</span>
            </div>

            {filteredRows.map((row) => {
              const stockMeta = getStockMeta(row.spec.stockStatus);
              const outOfStock = row.spec.stockStatus === 'OUT_OF_STOCK';
              return (
                <div
                  key={row.spec.id ?? row.displayName}
                  role="button"
                  tabIndex={0}
                  className={`store-v5-row ${outOfStock ? 'is-unavailable' : ''}`}
                  onClick={() => openSpecDetail(row.spec.id)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      openSpecDetail(row.spec.id);
                    }
                  }}
                >
                  <div className="store-v5-col-info">
                    <div className="store-v5-name-line">
                      <span className="store-v5-prod-name">{row.displayName}</span>
                      {row.hasDemoVideo ? (
                        <span className="store-v5-video-tag">含演示视频</span>
                      ) : null}
                    </div>
                    <p className="store-v5-prod-desc">{row.summaryText}</p>
                  </div>

                  <div className="store-v5-col-fulfillment">
                    {row.fulfillmentTypes.length > 0 ? (
                      row.fulfillmentTypes.map((type) => (
                        <span key={type} className="store-v5-mini-tag">
                          {getFulfillmentTypeLabel(type)}
                        </span>
                      ))
                    ) : (
                      <span className="store-v5-mini-tag">标准发货</span>
                    )}
                  </div>

                  <div className="store-v5-col-stock">
                    <StatusPill label={stockMeta.label} tone={stockMeta.tone} />
                  </div>

                  <div className="store-v5-col-price">
                    <span className="store-price">
                      {formatPrice(row.spec.price, row.brand.currency)}
                    </span>
                  </div>

                  <div className="store-v5-col-action">
                    <button
                      type="button"
                      className={`store-btn store-btn--sm ${outOfStock ? 'store-btn--ghost' : 'store-btn--dark'}`}
                      onClick={(e) => {
                        e.stopPropagation();
                        openSpecDetail(row.spec.id);
                      }}
                    >
                      {outOfStock ? '查看详情' : '去下单 →'}
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>
    </div>
  );
}
