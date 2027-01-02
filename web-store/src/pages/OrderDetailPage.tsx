import { useCallback, useEffect, useRef, useState } from 'react';
import type { OrderDetailVO, SiteConfigVO } from '@shop/api-types';
import { DeliveryRevealSection } from '../components/DeliveryRevealSection';
import { InSiteQrCashier } from '../components/InSiteQrCashier';
import { OrderProgressSteps, OrderThreeStateBadges } from '../components/StatusBadges';
import {
  ApiError,
  completeMockPayment,
  getOrderDetail,
  getOrderPaymentStatus,
} from '../lib/api';
import {
  copyToClipboard,
  formatCountdown,
  formatPrice,
  formatShanghaiTime,
  getPaymentChannelLabel,
  isInSiteQrPayUrl,
  isMockPayUrl,
} from '../lib/format';
import { Link, useRouter } from '../lib/router';

interface OrderDetailPageProps {
  orderNo: string;
  siteConfig: SiteConfigVO;
}

export function OrderDetailPage({ orderNo, siteConfig }: OrderDetailPageProps) {
  const { location, navigate } = useRouter();
  const [detail, setDetail] = useState<OrderDetailVO | null>(null);
  const [loading, setLoading] = useState<boolean>(true);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [authBlocked, setAuthBlocked] = useState<boolean>(false);

  const [syncing, setSyncing] = useState<boolean>(false);
  const [syncCooldown, setSyncCooldown] = useState<number>(0);
  const [syncNotice, setSyncNotice] = useState<string | null>(null);
  const [upstreamPolling, setUpstreamPolling] = useState<boolean>(false);

  const [mockPaying, setMockPaying] = useState<boolean>(false);
  const [copiedOrderNo, setCopiedOrderNo] = useState<boolean>(false);
  const [copiedAmount, setCopiedAmount] = useState<boolean>(false);
  const [nowMs, setNowMs] = useState<number>(() => Date.now());

  const queryParams = new URLSearchParams(location.search);
  const isMockQuery = queryParams.get('mockPay') === '1';

  const loadDetail = useCallback(async () => {
    if (!orderNo) {
      return;
    }
    try {
      const data = await getOrderDetail(orderNo);
      setDetail(data);
      setErrorMsg(null);
      setAuthBlocked(false);
    } catch (err) {
      if (err instanceof ApiError) {
        setErrorMsg(err.message);
        if (err.httpStatus === 401 || err.httpStatus === 403 || err.code === 40005 || err.code === 40001) {
          setAuthBlocked(true);
        }
      } else {
        setErrorMsg('加载订单详情失败，请稍后重试');
      }
    } finally {
      setLoading(false);
    }
  }, [orderNo]);

  useEffect(() => {
    setLoading(true);
    void loadDetail();
  }, [loadDetail]);

  // Countdown tick for expiration timer & sync cooldown
  useEffect(() => {
    const timer = window.setInterval(() => {
      setNowMs(Date.now());
      setSyncCooldown((prev) => (prev > 0 ? prev - 1 : 0));
    }, 1000);
    return () => window.clearInterval(timer);
  }, []);

  const isPendingPayment = detail?.orderStatus === 'PENDING_PAYMENT';
  const isUpstreamApi = detail?.fulfillmentType === 'UPSTREAM_API';
  const isUpstreamProcessing =
    isUpstreamApi &&
    detail?.paymentStatus === 'PAID' &&
    (detail?.fulfillmentStatus === 'PENDING' || detail?.fulfillmentStatus === 'PROCESSING');
  const expiredMs = detail?.expiredAt ? new Date(detail.expiredAt).getTime() : 0;
  const remainingMs = expiredMs > 0 ? Math.max(0, expiredMs - nowMs) : 0;
  const isExpired = expiredMs > 0 && remainingMs <= 0;

  const handleSyncStatus = useCallback(
    async (manualTrigger: boolean) => {
      if (!orderNo || syncing) {
        return;
      }
      if (manualTrigger && syncCooldown > 0) {
        return;
      }
      setSyncing(true);
      if (manualTrigger) {
        setSyncNotice(null);
      }
      try {
        const status = await getOrderPaymentStatus(orderNo, true);
        const cd = status.syncCooldownRemainingSec ?? 0;
        if (cd > 0) {
          setSyncCooldown(cd);
        } else if (manualTrigger) {
          setSyncCooldown(5);
        }

        if (
          status.orderStatus !== detail?.orderStatus ||
          status.paymentStatus !== detail?.paymentStatus ||
          status.fulfillmentStatus !== detail?.fulfillmentStatus
        ) {
          await loadDetail();
          if (manualTrigger) {
            setSyncNotice('订单状态已更新');
          }
        } else if (manualTrigger) {
          setSyncNotice('暂未收到到账通知，若您已完成付款请稍候几秒再试');
        }
      } catch (err) {
        if (manualTrigger) {
          setSyncNotice(err instanceof ApiError ? err.message : '刷新状态失败，请稍后重试');
        }
      } finally {
        setSyncing(false);
      }
    },
    [orderNo, syncing, syncCooldown, detail, loadDetail],
  );

  const syncStatusRef = useRef(handleSyncStatus);
  const syncCooldownRef = useRef(syncCooldown);
  const syncingRef = useRef(syncing);
  const detailRef = useRef(detail);
  const loadDetailRef = useRef(loadDetail);

  syncStatusRef.current = handleSyncStatus;
  syncCooldownRef.current = syncCooldown;
  syncingRef.current = syncing;
  detailRef.current = detail;
  loadDetailRef.current = loadDetail;

  // Optimized pending-payment polling:
  // - Every 3s while visible: lightweight DB check (sync=false)
  // - Every 4th tick (~12s) or on tab return when cooldown is 0: active query fallback (sync=true)
  useEffect(() => {
    if (!isPendingPayment || isExpired || !orderNo) {
      return;
    }
    let inFlight = false;
    let tickCount = 0;

    const runLightCheck = async () => {
      if (inFlight || syncingRef.current) {
        return;
      }
      inFlight = true;
      try {
        const status = await getOrderPaymentStatus(orderNo, false);
        const cd = status.syncCooldownRemainingSec ?? 0;
        if (cd > 0) {
          setSyncCooldown(cd);
        }
        const current = detailRef.current;
        if (
          status.orderStatus !== current?.orderStatus ||
          status.paymentStatus !== current?.paymentStatus ||
          status.fulfillmentStatus !== current?.fulfillmentStatus
        ) {
          await loadDetailRef.current();
        }
      } catch {
        // Silent fallback until next poll
      } finally {
        inFlight = false;
      }
    };

    const tick = () => {
      if (document.hidden || inFlight || syncingRef.current) {
        return;
      }
      tickCount += 1;
      if (tickCount % 4 === 0 && syncCooldownRef.current === 0) {
        void syncStatusRef.current(false);
      } else {
        void runLightCheck();
      }
    };

    const interval = window.setInterval(tick, 3000);
    const onVisibilityChange = () => {
      if (document.hidden || inFlight || syncingRef.current) {
        return;
      }
      if (syncCooldownRef.current === 0) {
        void syncStatusRef.current(false);
      } else {
        void runLightCheck();
      }
    };
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      window.clearInterval(interval);
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [isPendingPayment, isExpired, orderNo]);

  const pollUpstreamStatus = useCallback(
    async (manual = false) => {
      if (!orderNo) return;
      if (manual) {
        setUpstreamPolling(true);
      }
      try {
        const status = await getOrderPaymentStatus(orderNo, false);
        if (
          status.orderStatus !== detail?.orderStatus ||
          status.paymentStatus !== detail?.paymentStatus ||
          status.fulfillmentStatus !== detail?.fulfillmentStatus
        ) {
          await loadDetail();
        } else if (manual) {
          await loadDetail();
        }
      } catch {
        // 静默容错，等待下一次轮询
      } finally {
        if (manual) {
          setUpstreamPolling(false);
        }
      }
    },
    [orderNo, detail, loadDetail],
  );

  const pollUpstreamRef = useRef(pollUpstreamStatus);
  pollUpstreamRef.current = pollUpstreamStatus;

  // 每 2 秒轮询 /payment-status?sync=false 自动切出卡态（UPSTREAM_API + PROCESSING/PENDING）
  useEffect(() => {
    if (!isUpstreamProcessing) {
      return;
    }
    let inFlight = false;
    const tick = async () => {
      if (document.hidden || inFlight) return;
      inFlight = true;
      try {
        await pollUpstreamRef.current(false);
      } finally {
        inFlight = false;
      }
    };
    const interval = window.setInterval(() => {
      void tick();
    }, 2000);
    const onVisibilityChange = () => {
      if (!document.hidden) {
        void tick();
      }
    };
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      window.clearInterval(interval);
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [isUpstreamProcessing]);

  const handleMockComplete = async () => {
    const paymentNo = detail?.payment?.paymentNo;
    if (!paymentNo || mockPaying) {
      return;
    }
    setMockPaying(true);
    setSyncNotice(null);
    try {
      await completeMockPayment({ paymentNo });
      await loadDetail();
      setSyncNotice('演示付款已确认，订单已自动更新！');
    } catch (err) {
      setSyncNotice(err instanceof ApiError ? err.message : '演示付款触发失败，请稍后重试');
    } finally {
      setMockPaying(false);
    }
  };

  const handleCopyOrderNo = async () => {
    if (!detail?.orderNo) {
      return;
    }
    const ok = await copyToClipboard(detail.orderNo);
    if (ok) {
      setCopiedOrderNo(true);
      window.setTimeout(() => setCopiedOrderNo(false), 2000);
    }
  };

  const handleCopyAmount = async () => {
    if (!detail?.totalAmount) {
      return;
    }
    const ok = await copyToClipboard(detail.totalAmount);
    if (ok) {
      setCopiedAmount(true);
      window.setTimeout(() => setCopiedAmount(false), 2000);
    }
  };

  if (loading) {
    return (
      <section className="store-card store-card--narrow" aria-busy="true">
        <p style={{ margin: 0, color: 'var(--store-text-secondary)' }}>正在查询订单详情...</p>
      </section>
    );
  }

  if (authBlocked || !detail) {
    return (
      <section className="store-card store-card--narrow">
        <h2 className="store-brand-name" style={{ fontSize: 20 }}>
          需要验证收货邮箱后查看
        </h2>
        <p className="store-brand-desc" style={{ marginTop: 8 }}>
          {errorMsg || '当前设备暂无该订单的查看权限，或凭证已过期。您可以通过收货邮箱验证码快速找回订单。'}
        </p>
        <div className="store-action-bar">
          <Link
            to={`/orders?orderNo=${encodeURIComponent(orderNo)}`}
            className="store-btn store-btn--dark"
          >
            通过邮箱验证码找回订单
          </Link>
          <Link to="/" className="store-btn store-btn--ghost">
            返回首页选购
          </Link>
        </div>
      </section>
    );
  }

  const showMockPay = isPendingPayment && (isMockQuery || isMockPayUrl(detail.payment?.payUrl));
  const inSiteQrPayUrl =
    isPendingPayment &&
    !isExpired &&
    !showMockPay &&
    detail.payment?.payUrl &&
    isInSiteQrPayUrl(detail.payment.payUrl)
      ? detail.payment.payUrl
      : null;
  const externalPayUrl =
    isPendingPayment &&
    detail.payment?.payUrl &&
    !isMockPayUrl(detail.payment.payUrl) &&
    !isInSiteQrPayUrl(detail.payment.payUrl) &&
    (/^https?:\/\//i.test(detail.payment.payUrl) ||
      /^\/api\/shop\/payments\//i.test(detail.payment.payUrl))
      ? detail.payment.payUrl
      : null;
  const isManualQr = isPendingPayment && detail.payment?.channelType === 'MANUAL_QR';
  const isDelivered = detail.fulfillmentStatus === 'DELIVERED' || Boolean(detail.canRevealDelivery);
  const isOutOfStock =
    detail.paymentStatus === 'PAID' && detail.fulfillmentStatus === 'OUT_OF_STOCK';
  const isManualInProgress =
    detail.fulfillmentType === 'MANUAL' &&
    detail.paymentStatus === 'PAID' &&
    (detail.fulfillmentStatus === 'PENDING' || detail.fulfillmentStatus === 'PROCESSING');
  const isCancelled = detail.orderStatus === 'CANCELLED';
  const isRefundingOrRefunded =
    detail.orderStatus === 'REFUNDING' ||
    detail.orderStatus === 'REFUNDED' ||
    detail.paymentStatus === 'REFUNDING' ||
    detail.paymentStatus === 'REFUNDED';
  const isException =
    detail.orderStatus === 'EXCEPTION' ||
    detail.orderStatus === 'PAID_AFTER_CANCEL' ||
    detail.paymentStatus === 'PAYMENT_UNKNOWN' ||
    detail.fulfillmentStatus === 'FAILED' ||
    detail.fulfillmentStatus === 'FULFILL_FAILED';

  const contact = siteConfig.supportContact;

  return (
    <div className="store-card--narrow">
      <div style={{ marginBottom: 14, display: 'flex', justifyContent: 'space-between', gap: 10 }}>
        <Link to="/orders" className="store-btn store-btn--ghost store-btn--sm">
          ← 返回我的订单
        </Link>
        <Link to="/" className="store-btn store-btn--ghost store-btn--sm">
          继续选购
        </Link>
      </div>

      {/* Main Order Summary Card */}
      <section className="store-card">
        <div className="store-order-head">
          <div>
            <div className="store-order-no">
              <span>订单号：{detail.orderNo}</span>
              <button
                type="button"
                className="store-btn store-btn--ghost store-btn--sm"
                onClick={() => void handleCopyOrderNo()}
              >
                {copiedOrderNo ? '已复制 ✓' : '复制单号'}
              </button>
            </div>
            <p className="store-field-hint" style={{ marginTop: 6 }}>
              下单时间：{formatShanghaiTime(detail.createdAt, true)} · 收货邮箱：
              {detail.emailMasked ?? '--'}
            </p>
          </div>
          <OrderThreeStateBadges
            orderStatus={detail.orderStatus}
            paymentStatus={detail.paymentStatus}
            fulfillmentStatus={detail.fulfillmentStatus}
            fulfillmentType={detail.fulfillmentType}
          />
        </div>

        {isUpstreamProcessing ? (
          <div className="store-b-issuing-wrap" aria-live="polite">
            {/* 桌面端横向 3 步进度条 */}
            <div className="store-b-dsteps" aria-label="自动出卡进度">
              <div className="store-b-dstep">
                <span className="store-b-dot store-b-dot--done" aria-hidden="true">
                  ✓
                </span>
                <div>
                  <div className="store-b-dstep-title">1. 支付成功</div>
                  <div className="store-b-dstep-sub">
                    {formatShanghaiTime(detail.paidAt || detail.createdAt, true)} 已到账
                  </div>
                </div>
              </div>
              <div className="store-b-dstep">
                <span className="store-b-dot store-b-dot--active" aria-hidden="true">
                  2
                </span>
                <div>
                  <div className="store-b-dstep-title is-active">2. 提取卡密中</div>
                  <div className="store-b-dstep-sub">约 2~5 秒自动刷新</div>
                </div>
              </div>
              <div className="store-b-dstep is-wait">
                <span className="store-b-dot store-b-dot--wait" aria-hidden="true">
                  3
                </span>
                <div>
                  <div className="store-b-dstep-title">3. 出卡发邮件</div>
                  <div className="store-b-dstep-sub">同步备份收货邮箱</div>
                </div>
              </div>
            </div>

            <div className="store-b-dactive-card">
              <div className="store-b-active-box" style={{ marginTop: 0 }}>
                <div className="store-b-active-row">
                  <span>● 正在为您分配专属卡密，页面自动刷新中…</span>
                  <span className="store-b-mono">
                    {detail.orderNo} · {formatPrice(detail.totalAmount, detail.currency)}
                  </span>
                </div>
                <div className="store-b-active-sub">
                  出卡完成后将在此直接展开「第 1 步复制卡密 + 第 2 步直达兑换页」，同时发邮件至{' '}
                  {detail.emailMasked ?? '您的收货邮箱'}。
                </div>
              </div>
            </div>

            {/* 手机端竖向 3 步时间线 */}
            <div className="store-b-timeline" aria-label="出卡步骤时间线">
              <div className="store-b-tl-item">
                <div className="store-b-tl-axis">
                  <span className="store-b-dot store-b-dot--done" aria-hidden="true">
                    ✓
                  </span>
                  <span className="store-b-tl-line store-b-tl-line--done" aria-hidden="true" />
                </div>
                <div className="store-b-tl-content">
                  <div className="store-b-tl-title">
                    <span>1. 支付成功，已确认收款</span>
                    <span className="store-b-tl-time">
                      {formatShanghaiTime(detail.paidAt || detail.createdAt, true).slice(-8)}
                    </span>
                  </div>
                  <div className="store-b-tl-desc">
                    {getPaymentChannelLabel(detail.payment?.channelType, detail.payment?.subChannel)}
                    实付 {formatPrice(detail.totalAmount, detail.currency)} 已到账，订单已自动进入发卡队列。
                  </div>
                </div>
              </div>

              <div className="store-b-tl-item">
                <div className="store-b-tl-axis">
                  <span className="store-b-dot store-b-dot--active" aria-hidden="true">
                    2
                  </span>
                  <span className="store-b-tl-line" aria-hidden="true" />
                </div>
                <div className="store-b-tl-content">
                  <div className="store-b-tl-title">
                    <span className="is-active">2. 正在向仓库提取专属卡密</span>
                    <span className="store-b-tl-time is-active">进行中</span>
                  </div>
                  <div className="store-b-active-box">
                    <div className="store-b-active-row">
                      <span>● 正在自动出卡中…</span>
                      <span>约 2~5 秒</span>
                    </div>
                    <div className="store-b-active-sub">
                      页面每 2 秒自动刷新进度，请稍候片刻，无需重复付款。
                    </div>
                  </div>
                </div>
              </div>

              <div className="store-b-tl-item">
                <div className="store-b-tl-axis">
                  <span className="store-b-dot store-b-dot--wait" aria-hidden="true">
                    3
                  </span>
                </div>
                <div className="store-b-tl-content">
                  <div className="store-b-tl-title is-wait">
                    <span>3. 出卡完成并同步发送邮件</span>
                    <span className="store-b-tl-time">待完成</span>
                  </div>
                  <div className="store-b-tl-desc is-wait">
                    完成后本页立刻展示卡密，并自动备份至 {detail.emailMasked ?? '您的收货邮箱'}。
                  </div>
                </div>
              </div>
            </div>

            <div className="store-b-reassure-bar">
              <span>如页面超过 10 秒未跳转可手动刷新</span>
              <button
                type="button"
                className="store-b-reassure-btn"
                disabled={upstreamPolling}
                onClick={() => void pollUpstreamStatus(true)}
              >
                {upstreamPolling ? '刷新中...' : '刷新进度'}
              </button>
            </div>
          </div>
        ) : isUpstreamApi && isDelivered ? (
          <div className="store-b-hstepper" aria-label="订单已完成三步">
            <div className="store-b-hstep">
              <span className="store-b-hstep-dot" aria-hidden="true">
                ✓
              </span>
              <span className="store-b-hstep-label">支付成功</span>
            </div>
            <div className="store-b-hstep">
              <span className="store-b-hstep-dot" aria-hidden="true">
                ✓
              </span>
              <span className="store-b-hstep-label">已提取卡密</span>
            </div>
            <div className="store-b-hstep">
              <span className="store-b-hstep-dot" aria-hidden="true">
                ✓
              </span>
              <span className="store-b-hstep-label">已发卡+邮件</span>
            </div>
          </div>
        ) : (
          <OrderProgressSteps
            orderStatus={detail.orderStatus}
            paymentStatus={detail.paymentStatus}
            fulfillmentStatus={detail.fulfillmentStatus}
          />
        )}

        {/* Order Snapshot */}
        <div className="store-summary-box">
          <div className="store-summary-row">
            <span className="store-summary-label">商品与规格</span>
            <span className="store-summary-val">
              {detail.productNameSnapshot ?? '精选商品'} · {detail.specNameSnapshot ?? '--'}
            </span>
          </div>
          <div className="store-summary-row">
            <span className="store-summary-label">发货方式</span>
            <span className="store-summary-val">{detail.fulfillmentNameSnapshot ?? '--'}</span>
          </div>
          <div className="store-summary-row">
            <span className="store-summary-label">购买数量</span>
            <span className="store-summary-val" style={{ fontVariantNumeric: 'tabular-nums' }}>
              × 1
            </span>
          </div>
          <div className="store-summary-row">
            <span className="store-summary-label">支付渠道</span>
            <span className="store-summary-val">
              {getPaymentChannelLabel(detail.payment?.channelType, detail.payment?.subChannel)}
            </span>
          </div>
          <div className="store-summary-row store-summary-total">
            <span className="store-summary-label">实付金额</span>
            <span className="store-price store-price--lg">
              {formatPrice(detail.totalAmount, detail.currency)}
            </span>
          </div>
        </div>

        {/* Pending Payment State */}
        {isPendingPayment ? (
          <div>
            {!detail.proofSubmittedAt ? (
              inSiteQrPayUrl ? (
                <InSiteQrCashier
                  payUrl={inSiteQrPayUrl}
                  totalAmount={detail.totalAmount}
                  currency={detail.currency}
                  subChannel={detail.payment?.subChannel}
                  remainingMs={remainingMs}
                  copiedAmount={copiedAmount}
                  onCopyAmount={() => void handleCopyAmount()}
                />
              ) : (
                <div className="store-countdown-box">
                  <div>
                    <div style={{ fontWeight: 700, fontSize: 15 }}>等待完成付款</div>
                    <div style={{ fontSize: 12.5, color: 'var(--store-text-secondary)', marginTop: 2 }}>
                      请在倒计时结束前完成支付，超时订单将自动关闭
                    </div>
                  </div>
                  <div className="store-countdown-clock" aria-live="polite">
                    {remainingMs > 0 ? formatCountdown(remainingMs) : '已超时'}
                  </div>
                </div>
              )
            ) : (
              <div className="store-alert store-alert--accent">
                <div className="store-alert-title">已提交付款凭证 · 等待店主核对</div>
                提交时间：{formatShanghaiTime(detail.proofSubmittedAt)}。订单已挂起保护，不会因超时自动关闭。
              </div>
            )}

            {detail.payment?.latestProof?.reviewStatus === 'REJECTED' ? (
              <div className="store-alert store-alert--danger">
                <div className="store-alert-title">付款凭证未通过核对</div>
                原因：{detail.payment.latestProof.rejectReason || '请核对付款金额与截图清晰度后重新提交'}
              </div>
            ) : null}

            {/* Demo Mock Payment Box */}
            {showMockPay ? (
              <div className="store-alert store-alert--accent">
                <div className="store-alert-title">本地演示收银台</div>
                当前处于演示模式，点击下方按钮即可模拟完成付款并立即触发真实自动发货流程：
                <div className="store-action-bar">
                  <button
                    type="button"
                    className="store-btn store-btn--accent store-btn--lg"
                    disabled={mockPaying || remainingMs <= 0}
                    onClick={() => void handleMockComplete()}
                  >
                    {mockPaying ? '正在模拟付款与发货...' : '一键模拟完成付款（演示）'}
                  </button>
                </div>
              </div>
            ) : null}

            {/* External Payment Link */}
            {externalPayUrl ? (
              <div className="store-action-bar">
                <a href={externalPayUrl} className="store-btn store-btn--dark store-btn--lg">
                  前往{getPaymentChannelLabel(detail.payment?.channelType, detail.payment?.subChannel)}付款 ↗
                </a>
              </div>
            ) : null}

            {/* Manual QR Display */}
            {isManualQr && detail.payment?.qrCodePublicUrl ? (
              <div className="store-qr-box">
                <img
                  src={detail.payment.qrCodePublicUrl}
                  alt="收款二维码"
                  className="store-qr-img"
                />
                <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  <span>请精确转账：</span>
                  <strong className="store-price">
                    {formatPrice(detail.totalAmount, detail.currency)}
                  </strong>
                  <button
                    type="button"
                    className="store-btn store-btn--ghost store-btn--sm"
                    onClick={() => void handleCopyAmount()}
                  >
                    {copiedAmount ? '已复制 ✓' : '复制金额'}
                  </button>
                </div>
                {detail.payment.paymentDescription ? (
                  <p className="store-field-hint" style={{ textAlign: 'center' }}>
                    {detail.payment.paymentDescription}
                  </p>
                ) : null}
              </div>
            ) : null}

            {/* Cooldown-enforced Payment Status Sync Button */}
            <div className="store-action-bar">
              <button
                type="button"
                className="store-btn store-btn--ghost"
                disabled={syncing || syncCooldown > 0}
                onClick={() => void handleSyncStatus(true)}
              >
                {syncing
                  ? '正在核实支付结果...'
                  : syncCooldown > 0
                    ? `刷新冷却中 (${syncCooldown}s)`
                    : '我已完成支付，刷新状态'}
              </button>
            </div>

            {syncNotice ? (
              <p className="store-field-hint" style={{ marginTop: 10 }}>
                {syncNotice}
              </p>
            ) : null}
          </div>
        ) : null}

        {/* Paid + Out of Stock Reassurance */}
        {isOutOfStock ? (
          isUpstreamApi ? (
            <div className="store-alert store-alert--warn">
              <div className="store-alert-title">已确认收到您的付款 · 正在为您人工优先配货</div>
              您的款项已安全到账，订单已自动进入人工优先配货队列。配货完成后本页将自动展示卡密，并同步发送至您的收货邮箱（
              {detail.emailMasked ?? '已填写邮箱'}），请放心等待；如需加急或办理全额退款，请随时联系客服。
              {contact?.email || contact?.wechat || contact?.tg ? (
                <div style={{ marginTop: 6, fontSize: 12.5 }}>
                  客服联系方式：
                  {contact.wechat ? `微信 ${contact.wechat} ` : ''}
                  {contact.tg ? `Telegram ${contact.tg} ` : ''}
                  {contact.email ? `邮箱 ${contact.email}` : ''}
                </div>
              ) : null}
              <div className="store-action-bar">
                <button
                  type="button"
                  className="store-btn store-btn--ghost store-btn--sm"
                  disabled={upstreamPolling}
                  onClick={() => void pollUpstreamStatus(true)}
                >
                  {upstreamPolling ? '正在刷新...' : '刷新配货进度'}
                </button>
              </div>
            </div>
          ) : (
            <div className="store-alert store-alert--warn">
              <div className="store-alert-title">已确认收到您的付款 · 当前备货中</div>
              当前备货中，店主补货后将自动发卡并邮件通知。系统已按付款顺序为您排入优先补发队列；如您不愿等待，可联系客服为您办理全额退款。
            </div>
          )
        ) : null}

        {/* Manual Fulfillment In Progress */}
        {isManualInProgress ? (
          <div className="store-alert store-alert--accent">
            <div className="store-alert-title">
              {detail.fulfillmentStatus === 'PROCESSING'
                ? '店主正在为您加急充值中'
                : '已收款 · 等待店主接单办理'}
            </div>
            请保持收货邮箱畅通，充值完成后将同步邮件通知，您也可以随时回到本页查看进度。
          </div>
        ) : null}

        {/* Cancelled State */}
        {isCancelled ? (
          <div className="store-alert store-alert--warn">
            <div className="store-alert-title">订单已关闭</div>
            该订单因超时未支付或已取消而关闭。如需购买，请重新下单。
            <div className="store-action-bar">
              <button
                type="button"
                className="store-btn store-btn--dark store-btn--sm"
                onClick={() => navigate('/')}
              >
                重新购买
              </button>
            </div>
          </div>
        ) : null}

        {/* Exception / Payment Unknown State */}
        {isException ? (
          <div className="store-alert store-alert--danger">
            <div className="store-alert-title">支付结果核对中或订单存在异常</div>
            请勿重复付款！请保存您的订单号（{detail.orderNo}）并联系客服核实处理。
            {contact?.email || contact?.wechat || contact?.tg ? (
              <div style={{ marginTop: 6, fontSize: 12.5 }}>
                客服联系方式：
                {contact.wechat ? `微信 ${contact.wechat} ` : ''}
                {contact.tg ? `Telegram ${contact.tg} ` : ''}
                {contact.email ? `邮箱 ${contact.email}` : ''}
              </div>
            ) : null}
          </div>
        ) : null}

        {/* Refunding / Refunded State */}
        {isRefundingOrRefunded ? (
          <div className="store-alert store-alert--warn">
            <div className="store-alert-title">
              {detail.orderStatus === 'REFUNDED' || detail.paymentStatus === 'REFUNDED'
                ? '订单已完成退款'
                : '订单正在退款处理中'}
            </div>
            本订单已停止后续发货流程，退款将按原支付路径或与客服约定的方式退回。
          </div>
        ) : null}
      </section>

      {/* Delivery Reveal Section when Delivered */}
      {isDelivered ? (
        <DeliveryRevealSection detail={detail} onRevealed={() => void loadDetail()} />
      ) : null}
    </div>
  );
}
