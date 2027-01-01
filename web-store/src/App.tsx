import { useEffect, useState } from 'react';
import type { SiteConfigVO } from '@shop/api-types';
import { Layout } from './components/Layout';
import { getSiteConfig } from './lib/api';
import { Link, RouterProvider, useRouter } from './lib/router';
import { LegalPage } from './pages/LegalPage';
import type { LegalDocType } from './pages/LegalPage';
import { OrderDetailPage } from './pages/OrderDetailPage';
import { OrdersCenterPage } from './pages/OrdersCenterPage';
import { PayReturnPage } from './pages/PayReturnPage';
import { ProductDetailPage } from './pages/ProductDetailPage';
import { RedeemPage } from './pages/RedeemPage';
import { StorefrontPage } from './pages/StorefrontPage';

const DEFAULT_SITE_CONFIG: SiteConfigVO = {
  siteName: '麻油夜宵AI小铺',
  announcement: '深夜不打烊 · 无需注册，仅填收货邮箱即可极速下单，付款后自动发卡并同步发至邮箱。',
  supportContact: {
    hours: '每日 10:00 - 24:00',
  },
  upcomingBrands: ['Gemini', 'Claude'],
};

function StoreRoutes({ siteConfig }: { siteConfig: SiteConfigVO }) {
  const { location } = useRouter();
  const path = location.pathname.replace(/\/+$/, '') || '/';
  const siteName = siteConfig.siteName || '麻油夜宵AI小铺';

  if (path === '/') {
    return (
      <Layout siteConfig={siteConfig}>
        <StorefrontPage siteConfig={siteConfig} />
      </Layout>
    );
  }

  const brandMatch = /^\/brand\/([^/]+)$/.exec(path);
  if (brandMatch) {
    return (
      <Layout siteConfig={siteConfig}>
        <StorefrontPage siteConfig={siteConfig} brandIdParam={decodeURIComponent(brandMatch[1])} />
      </Layout>
    );
  }

  const productMatch = /^\/product\/([^/]+)$/.exec(path);
  if (productMatch) {
    return (
      <Layout siteConfig={siteConfig} hideAnnouncement>
        <ProductDetailPage specId={decodeURIComponent(productMatch[1])} />
      </Layout>
    );
  }

  if (path === '/redeem') {
    return (
      <Layout siteConfig={siteConfig} hideAnnouncement>
        <RedeemPage siteConfig={siteConfig} />
      </Layout>
    );
  }

  if (path === '/orders') {
    return (
      <Layout siteConfig={siteConfig} hideAnnouncement>
        <OrdersCenterPage />
      </Layout>
    );
  }

  if (path === '/pay/return') {
    return (
      <Layout siteConfig={siteConfig} hideAnnouncement>
        <PayReturnPage />
      </Layout>
    );
  }

  const orderMatch = /^\/(?:orders|pay)\/([^/]+)$/.exec(path);
  if (orderMatch) {
    return (
      <Layout siteConfig={siteConfig} hideAnnouncement>
        <OrderDetailPage orderNo={decodeURIComponent(orderMatch[1])} siteConfig={siteConfig} />
      </Layout>
    );
  }

  const legalMatch = /^\/legal\/(terms|privacy|refund)$/.exec(path);
  if (legalMatch) {
    return (
      <Layout siteConfig={siteConfig} hideAnnouncement>
        <LegalPage type={legalMatch[1] as LegalDocType} siteName={siteName} />
      </Layout>
    );
  }

  return (
    <Layout siteConfig={siteConfig} hideAnnouncement>
      <section className="store-card store-card--narrow">
        <h2 className="store-brand-name" style={{ fontSize: 22 }}>
          页面走丢了
        </h2>
        <p className="store-brand-desc" style={{ marginTop: 8 }}>
          您访问的页面不存在或已迁移，可以返回首页继续选购，或前往「我的订单」查看记录。
        </p>
        <div className="store-action-bar">
          <Link to="/" className="store-btn store-btn--dark">
            返回首页
          </Link>
          <Link to="/orders" className="store-btn store-btn--ghost">
            我的订单
          </Link>
        </div>
      </section>
    </Layout>
  );
}

export function App() {
  const [siteConfig, setSiteConfig] = useState<SiteConfigVO>(DEFAULT_SITE_CONFIG);

  useEffect(() => {
    let alive = true;
    async function loadConfig() {
      try {
        const cfg = await getSiteConfig();
        if (alive && cfg && Object.keys(cfg).length > 0) {
          setSiteConfig((prev) => ({
            ...prev,
            ...cfg,
          }));
          if (cfg.siteName) {
            document.title = cfg.siteName;
          }
        }
      } catch {
        // 保留默认站点配置兜底
      }
    }
    void loadConfig();
    return () => {
      alive = false;
    };
  }, []);

  return (
    <RouterProvider>
      <StoreRoutes siteConfig={siteConfig} />
    </RouterProvider>
  );
}
