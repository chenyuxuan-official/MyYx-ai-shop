import type { ReactNode } from 'react';
import type { SiteConfigVO } from '@shop/api-types';
import { Link, useRouter } from '../lib/router';

interface LayoutProps {
  siteConfig: SiteConfigVO;
  children: ReactNode;
  hideAnnouncement?: boolean;
}

export function Layout({ siteConfig, children, hideAnnouncement = false }: LayoutProps) {
  const { location } = useRouter();
  const isHomeRoute = location.pathname === '/' || location.pathname.startsWith('/brand/');
  const isProductRoute = location.pathname.startsWith('/product/');
  const isRedeemRoute = location.pathname === '/redeem' || location.pathname.startsWith('/redeem/');
  const isOrdersRoute = location.pathname.startsWith('/orders') || location.pathname.startsWith('/pay');
  const siteName = siteConfig.siteName || '麻油夜宵AI小铺';
  const contact = siteConfig.supportContact;

  return (
    <div
      className={`store-page${isHomeRoute ? ' store-page--home' : ''}${
        isProductRoute ? ' store-page--product' : ''
      }`}
    >
      <header className="store-topbar">
        <div className="store-topbar-inner">
          <Link to="/" className="store-brand store-brand-link">
            <div className="store-brand-mark" aria-hidden="true">
              宵
            </div>
            <div className="store-brand-text">
              <div className="store-brand-title-row">
                <span className="store-brand-title">{siteName}</span>
                {isHomeRoute ? (
                  <span className="store-mobile-live-pill">
                    <span className="store-mobile-live-dot" aria-hidden="true" />
                    自动发货
                  </span>
                ) : null}
              </div>
              <span className="store-brand-sub">
                <span className="store-live-dot" aria-hidden="true" />
                深夜暖灯 · 极简直付 · 付款自动发货
              </span>
            </div>
          </Link>

          <nav className="store-top-actions" aria-label="主导航">
            {location.pathname !== '/' && !isProductRoute ? (
              <Link to="/" className="store-btn store-btn--ghost store-top-back-btn">
                返回选购
              </Link>
            ) : null}
            <Link
              to="/redeem"
              className={`store-btn store-top-redeem-btn ${isRedeemRoute ? 'store-btn--dark' : 'store-btn--soft'}`}
              aria-current={isRedeemRoute ? 'page' : undefined}
            >
              卡密兑换
            </Link>
            <Link
              to="/orders"
              className={`store-btn store-top-order-btn ${isOrdersRoute ? 'store-btn--dark' : 'store-btn--ghost'}`}
              aria-current={isOrdersRoute ? 'page' : undefined}
            >
              我的订单
            </Link>
          </nav>
        </div>
      </header>

      <main className="store-main">
        {!hideAnnouncement && siteConfig.announcement ? (
          <div className="store-announcement" role="status">
            <span className="store-announcement-icon" aria-hidden="true">
              🔔
            </span>
            <span className="store-announcement-pill">店铺公告</span>
            <span className="store-announcement-text" title={siteConfig.announcement}>
              {siteConfig.announcement}
            </span>
          </div>
        ) : null}
        {children}
      </main>

      <footer className="store-footer">
        <div className="store-footer-inner">
          <div className="store-footer-left">
            <strong className="store-footer-brand">{siteName}</strong>
            <span className="store-footer-meta">
              {contact?.hours ? `客服时段：${contact.hours}` : '客服每日在线'}
              {contact?.email ? ` · 邮箱：${contact.email}` : ''}
              {contact?.wechat ? ` · 微信：${contact.wechat}` : ''}
              {contact?.tg ? ` · Telegram：${contact.tg}` : ''}
            </span>
          </div>
          <div className="store-footer-links">
            <Link to="/redeem" className="store-footer-link store-footer-link--accent">
              卡密兑换
            </Link>
            <Link to="/legal/terms" className="store-footer-link">
              服务条款
            </Link>
            <Link to="/legal/privacy" className="store-footer-link">
              隐私政策
            </Link>
            <Link to="/legal/refund" className="store-footer-link">
              退款说明
            </Link>
          </div>
        </div>
      </footer>
    </div>
  );
}
