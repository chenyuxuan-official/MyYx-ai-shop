import { useCallback, useEffect, useRef, useState } from 'react';
import type { OrderDetailVO, SiteConfigVO } from '@shop/api-types';
import { DeliveryRevealSection } from '../components/DeliveryRevealSection';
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

  syncStatusRef.current = handleSyncStatus;
  syncCooldownRef.current = syncCooldown;
  syncingRef.current = syncing;

  // Gentle background polling when pending payment (pauses when tab hidden, refreshes on return)
  useEffect(() => {
    if (!isPendingPayment || isExpired) {
      return;
    }
    const triggerIfReady = () => {
      if (!document.hidden && syncCooldownRef.current === 0 && !syncingRef.current) {
        void syncStatusRef.current(false);
      }
    };
    const interval = window.setInterval(triggerIfReady, 6000);
    const onVisibilityChange = () => {
      if (!document.hidden) {
        triggerIfReady();
      }
    };
    document.addEventListener('visibilitychange', onVisibilityChange);
    return () => {
      window.clearInterval(interval);
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [isPendingPayment, isExpired]);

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
  const externalPayUrl =
    isPendingPayment &&
    detail.payment?.payUrl &&
    !isMockPayUrl(detail.payment.payUrl) &&
    /^https?:\/\//i.test(detail.payment.payUrl)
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

        <OrderProgressSteps
          orderStatus={detail.orderStatus}
          paymentStatus={detail.paymentStatus}
          fulfillmentStatus={detail.fulfillmentStatus}
        />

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
          <div className="store-alert store-alert--warn">
            <div className="store-alert-title">已确认收到您的付款 · 正在优先排单补货</div>
            当前库存已售罄，系统已自动将您的订单排入优先补发队列。补货后将第一时间自动发放并发送邮件通知；如您不愿等待，可联系客服为您办理全额退款。
          </div>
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
