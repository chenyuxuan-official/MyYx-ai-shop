import { useEffect, useState } from 'react';
import type {
  ApiResultListProductBrandVO,
  ApiResultSiteConfigVO,
  ProductBrandVO,
  ProductSpecSummaryVO,
  SiteConfigVO,
} from '@shop/api-types';

const FALLBACK_SITE_CONFIG: SiteConfigVO = {
  siteName: '麻油夜宵AI小铺',
  announcement: '深夜不打烊 · 无需注册，仅填收货邮箱即可极速下单，付款后自动发卡并同步发至邮箱。',
  supportContact: {
    hours: '每日 10:00 - 24:00',
  },
  upcomingBrands: ['Gemini', 'Claude'],
};

const FALLBACK_BRANDS: ProductBrandVO[] = [
  {
    id: '1001',
    categoryId: '100',
    name: 'ChatGPT · OpenAI',
    subtitle: '官方原版会员与充值卡密，现货即发',
    description: '支持支付宝直付，单笔直买更省心，付款后自动发送卡密与兑换指引。',
    featured: true,
    minPrice: '138.00',
    currency: 'CNY',
    specs: [
      {
        id: '2001',
        name: 'ChatGPT Plus 月卡',
        description: '自动发卡 · 附图文兑换指引',
        price: '138.00',
        stockStatus: 'IN_STOCK',
        status: 'ACTIVE',
      },
    ],
  },
];

function getStockLabel(spec: ProductSpecSummaryVO): { text: string; ok: boolean } {
  switch (spec.stockStatus) {
    case 'IN_STOCK':
      return { text: '现货充足', ok: true };
    case 'LOW_STOCK':
      return { text: '少量余货', ok: false };
    case 'OUT_OF_STOCK':
      return { text: '暂时缺货', ok: false };
    default:
      return { text: '可下单', ok: true };
  }
}

export function App() {
  const [siteConfig, setSiteConfig] = useState<SiteConfigVO>(FALLBACK_SITE_CONFIG);
  const [brands, setBrands] = useState<ProductBrandVO[]>(FALLBACK_BRANDS);
  const [loading, setLoading] = useState<boolean>(true);

  useEffect(() => {
    let active = true;

    async function loadStorefront() {
      try {
        const [configRes, productsRes] = await Promise.all([
          fetch('/api/shop/site-config'),
          fetch('/api/shop/products'),
        ]);

        if (active && configRes.ok) {
          const payload = (await configRes.json()) as ApiResultSiteConfigVO;
          if (payload.code === 0 && payload.data) {
            setSiteConfig(payload.data);
          }
        }

        if (active && productsRes.ok) {
          const payload = (await productsRes.json()) as ApiResultListProductBrandVO;
          if (payload.code === 0 && payload.data && payload.data.length > 0) {
            setBrands(payload.data);
          }
        }
      } catch {
        // 保持默认兜底展示，避免离线预览白屏
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    }

    void loadStorefront();

    return () => {
      active = false;
    };
  }, []);

  const primaryBrand = brands[0];

  return (
    <div className="store-page">
      <header className="store-topbar">
        <div className="store-topbar-inner">
          <div className="store-brand">
            <div className="store-brand-mark" aria-hidden="true">
              宵
            </div>
            <div>
              <h1 className="store-brand-title">{siteConfig.siteName ?? '麻油夜宵AI小铺'}</h1>
              <p className="store-brand-sub">暖灯常亮 · 支付宝直付 · 付款自动发卡</p>
            </div>
          </div>
          <button type="button" className="store-order-btn">
            查询订单
          </button>
        </div>
      </header>

      <main className="store-main">
        {siteConfig.announcement ? (
          <div className="store-announcement" role="status">
            {siteConfig.announcement}
          </div>
        ) : null}

        {primaryBrand ? (
          <section className="store-card" aria-busy={loading}>
            <div className="store-brand-header">
              <div>
                <h2 className="store-brand-name">{primaryBrand.name ?? '招牌商品'}</h2>
                <p className="store-brand-desc">
                  {primaryBrand.subtitle ?? primaryBrand.description ?? '精选在售规格，单笔直买更省心'}
                </p>
              </div>
              {primaryBrand.minPrice ? (
                <div className="store-price">¥{primaryBrand.minPrice} 起</div>
              ) : null}
            </div>

            <div className="store-spec-grid">
              {(primaryBrand.specs ?? []).map((spec) => {
                const badge = getStockLabel(spec);
                return (
                  <article key={spec.id ?? spec.name} className="store-spec-item">
                    <div className="store-spec-top">
                      <span className="store-spec-title">{spec.name ?? '标准规格'}</span>
                      <span
                        className={`store-badge ${badge.ok ? 'store-badge--ok' : 'store-badge--warn'}`}
                      >
                        {badge.text}
                      </span>
                    </div>
                    {spec.description ? <p className="store-spec-desc">{spec.description}</p> : null}
                    <div className="store-price">¥{spec.price ?? '--'}</div>
                  </article>
                );
              })}
            </div>
          </section>
        ) : null}

        {siteConfig.upcomingBrands && siteConfig.upcomingBrands.length > 0 ? (
          <div className="store-upcoming">
            <span>筹备上新：</span>
            {siteConfig.upcomingBrands.map((brandName) => (
              <span key={brandName} className="store-upcoming-tag">
                {brandName}
              </span>
            ))}
          </div>
        ) : null}
      </main>

      <footer className="store-footer">
        <span>{siteConfig.siteName ?? '麻油夜宵AI小铺'}</span>
        <span>
          客服时段：{siteConfig.supportContact?.hours ?? '每日在线'}
          {siteConfig.supportContact?.email ? ` · ${siteConfig.supportContact.email}` : ''}
        </span>
      </footer>
    </div>
  );
}
