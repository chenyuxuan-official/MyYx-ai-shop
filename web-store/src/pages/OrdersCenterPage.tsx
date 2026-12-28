import { useEffect, useState } from 'react';
import type { OrderSummaryVO } from '@shop/api-types';
import { OrderThreeStateBadges } from '../components/StatusBadges';
import { ApiError, getRecentOrders, sendRecoveryCode, verifyRecoveryCode } from '../lib/api';
import { formatPrice, formatShanghaiTime } from '../lib/format';
import { Link, useRouter } from '../lib/router';

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

function OrderSummaryRow({ item }: { item: OrderSummaryVO }) {
  const orderNo = item.orderNo ?? '';
  const isPending = item.orderStatus === 'PENDING_PAYMENT';
  const canReveal = item.fulfillmentStatus === 'DELIVERED' || Boolean(item.canRevealDelivery);

  const actionText = isPending ? '去支付' : canReveal ? '查看卡密' : '查看详情';

  return (
    <article className="store-order-row">
      <div className="store-order-row-info">
        <div className="store-order-row-title">
          {item.productNameSnapshot ?? '精选商品'} · {item.specNameSnapshot ?? '标准规格'}
        </div>
        <div className="store-order-row-meta">
          <span style={{ fontFamily: 'var(--store-font-mono)' }}>{orderNo}</span>
          <span>{item.fulfillmentNameSnapshot ?? ''}</span>
          <span>下单：{formatShanghaiTime(item.createdAt)}</span>
        </div>
        <OrderThreeStateBadges
          orderStatus={item.orderStatus}
          paymentStatus={item.paymentStatus}
          fulfillmentStatus={item.fulfillmentStatus}
          fulfillmentType={item.fulfillmentType}
          compact
        />
      </div>

      <div className="store-order-row-right">
        <span className="store-price">{formatPrice(item.totalAmount, item.currency)}</span>
        {orderNo ? (
          <Link
            to={`/orders/${encodeURIComponent(orderNo)}`}
            className={`store-btn store-btn--sm ${isPending || canReveal ? 'store-btn--dark' : 'store-btn--ghost'}`}
          >
            {actionText}
          </Link>
        ) : null}
      </div>
    </article>
  );
}

export function OrdersCenterPage() {
  const { location } = useRouter();
  const initialOrderNo = new URLSearchParams(location.search).get('orderNo') ?? '';

  const [recentOrders, setRecentOrders] = useState<OrderSummaryVO[]>([]);
  const [loadingRecent, setLoadingRecent] = useState<boolean>(true);

  const [email, setEmail] = useState<string>('');
  const [orderNoFilter, setOrderNoFilter] = useState<string>(initialOrderNo);
  const [code, setCode] = useState<string>('');

  const [sendingCode, setSendingCode] = useState<boolean>(false);
  const [sendCooldown, setSendCooldown] = useState<number>(0);
  const [sendNotice, setSendNotice] = useState<string | null>(null);
  const [sendError, setSendError] = useState<string | null>(null);

  const [verifying, setVerifying] = useState<boolean>(false);
  const [verifyError, setVerifyError] = useState<string | null>(null);
  const [lockedNotice, setLockedNotice] = useState<boolean>(false);
  const [recoveredOrders, setRecoveredOrders] = useState<OrderSummaryVO[] | null>(null);

  const loadRecent = async () => {
    setLoadingRecent(true);
    try {
      const list = await getRecentOrders();
      setRecentOrders(list);
    } catch {
      setRecentOrders([]);
    } finally {
      setLoadingRecent(false);
    }
  };

  useEffect(() => {
    void loadRecent();
  }, []);

  useEffect(() => {
    if (sendCooldown <= 0) {
      return;
    }
    const timer = window.setInterval(() => {
      setSendCooldown((prev) => (prev > 0 ? prev - 1 : 0));
    }, 1000);
    return () => window.clearInterval(timer);
  }, [sendCooldown]);

  const handleSendCode = async () => {
    setSendError(null);
    setSendNotice(null);
    setVerifyError(null);
    setLockedNotice(false);

    const normalizedEmail = email.trim().toLowerCase();
    if (!EMAIL_PATTERN.test(normalizedEmail)) {
      setSendError('请输入正确的收货邮箱地址');
      return;
    }

    setSendingCode(true);
    try {
      await sendRecoveryCode({
        email: normalizedEmail,
        ...(orderNoFilter.trim() ? { orderNo: orderNoFilter.trim() } : {}),
      });
      setSendCooldown(60);
      setSendNotice(
        '若该邮箱存在订单记录，6 位验证码已发送至您的收货邮箱（10 分钟内有效，请留意收件箱及垃圾箱）。',
      );
    } catch (err) {
      if (err instanceof ApiError) {
        setSendError(err.message);
        if (err.httpStatus === 429 || err.code === 10002) {
          setSendCooldown((prev) => (prev > 0 ? prev : 60));
        }
      } else {
        setSendError('发送验证码失败，请稍后重试');
      }
    } finally {
      setSendingCode(false);
    }
  };

  const handleVerify = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setVerifyError(null);
    setLockedNotice(false);

    const normalizedEmail = email.trim().toLowerCase();
    const cleanedCode = code.trim();

    if (!EMAIL_PATTERN.test(normalizedEmail)) {
      setVerifyError('请输入正确的收货邮箱地址');
      return;
    }
    if (!/^\d{6}$/.test(cleanedCode)) {
      setVerifyError('请输入邮箱中收到的 6 位数字验证码');
      return;
    }

    setVerifying(true);
    try {
      const list = await verifyRecoveryCode({
        email: normalizedEmail,
        code: cleanedCode,
        ...(orderNoFilter.trim() ? { orderNo: orderNoFilter.trim() } : {}),
      });
      setRecoveredOrders(list);
      void loadRecent();
    } catch (err) {
      if (err instanceof ApiError) {
        setVerifyError(err.message);
        if (err.httpStatus === 429 || err.code === 10002 || /锁|上限|5/.test(err.message)) {
          setLockedNotice(true);
        }
      } else {
        setVerifyError('验证失败，请核对验证码后重试');
      }
    } finally {
      setVerifying(false);
    }
  };

  return (
    <div className="store-orders-stack">
      {/* Top: 本机最近 5 笔订单（零表单直达） */}
      <section className="store-card" aria-label="本机最近订单">
        <div className="store-checkout-head">
          <div>
            <h2 className="store-checkout-title">本机最近订单</h2>
            <p className="store-field-hint" style={{ marginTop: 4 }}>
              无需填写表单，自动展示本设备最近 5 笔下单记录，点击即可继续支付或查看卡密。
            </p>
          </div>
          <Link to="/" className="store-btn store-btn--ghost store-btn--sm">
            去逛逛
          </Link>
        </div>

        {loadingRecent ? (
          <p className="store-field-hint">正在读取本机订单记录...</p>
        ) : recentOrders.length > 0 ? (
          <div className="store-order-list">
            {recentOrders.map((item) => (
              <OrderSummaryRow key={item.orderNo ?? item.createdAt} item={item} />
            ))}
          </div>
        ) : (
          <div className="store-alert store-alert--accent" style={{ marginBottom: 0 }}>
            当前设备暂无近期下单记录。若您在其他设备下过单或清理过浏览器记录，可使用下方「邮箱验证码找回」快速查看。
          </div>
        )}
      </section>

      {/* Bottom: 跨设备邮箱 6 位验证码找回 */}
      <section className="store-card" aria-label="跨设备邮箱验证码找回订单">
        <div className="store-checkout-head">
          <div>
            <h2 className="store-checkout-title">跨设备找回订单</h2>
            <p className="store-field-hint" style={{ marginTop: 4 }}>
              通过下单时填写的收货邮箱获取 6 位一次性验证码，验证通过后即可查看历史订单与卡密。
            </p>
          </div>
        </div>

        <form onSubmit={handleVerify} noValidate>
          <div className="store-field">
            <label htmlFor="recover-email" className="store-label">
              <span>
                收货邮箱<span className="store-required-star">*</span>
              </span>
            </label>
            <div className="store-inline-row">
              <input
                id="recover-email"
                type="email"
                autoComplete="email"
                className="store-input"
                placeholder="请输入下单时填写的收货邮箱"
                value={email}
                onChange={(e) => {
                  setEmail(e.target.value);
                  setSendError(null);
                  setVerifyError(null);
                }}
                required
              />
              <button
                type="button"
                className="store-btn store-btn--soft"
                disabled={sendingCode || sendCooldown > 0}
                onClick={() => void handleSendCode()}
              >
                {sendingCode
                  ? '发送中...'
                  : sendCooldown > 0
                    ? `${sendCooldown}s 后重发`
                    : '获取验证码'}
              </button>
            </div>
          </div>

          <div className="store-field">
            <label htmlFor="recover-order-no" className="store-label">
              <span>订单号（选填，留空则查找该邮箱全部近期订单）</span>
            </label>
            <input
              id="recover-order-no"
              type="text"
              className="store-input"
              placeholder="例如：ORD2026..."
              value={orderNoFilter}
              onChange={(e) => setOrderNoFilter(e.target.value)}
            />
          </div>

          <div className="store-field">
            <label htmlFor="recover-code" className="store-label">
              <span>
                6 位邮箱验证码<span className="store-required-star">*</span>
              </span>
            </label>
            <input
              id="recover-code"
              type="text"
              inputMode="numeric"
              maxLength={6}
              autoComplete="one-time-code"
              className="store-input"
              placeholder="请输入 6 位数字验证码"
              value={code}
              onChange={(e) => {
                setCode(e.target.value.replace(/\D/g, '').slice(0, 6));
                setVerifyError(null);
              }}
              required
            />
            <p className="store-field-hint">
              为保障账户安全，连续输错 5 次验证码将触发临时锁定保护，请核对后再提交。
            </p>
          </div>

          {sendNotice ? (
            <div className="store-alert store-alert--ok" role="status">
              {sendNotice}
            </div>
          ) : null}

          {sendError ? (
            <div className="store-alert store-alert--danger" role="alert">
              {sendError}
            </div>
          ) : null}

          {verifyError ? (
            <div className="store-alert store-alert--danger" role="alert">
              <div>{verifyError}</div>
              {lockedNotice ? (
                <div style={{ marginTop: 4, fontSize: 12.5 }}>
                  连续验证失败已触发安全锁定，请等待冷却结束后重新获取验证码再试。
                </div>
              ) : null}
            </div>
          ) : null}

          <button
            type="submit"
            className="store-btn store-btn--dark store-btn--lg"
            disabled={verifying}
          >
            {verifying ? '正在验证...' : '验证并查看订单'}
          </button>
        </form>

        {recoveredOrders !== null ? (
          <div style={{ marginTop: 22 }}>
            <div className="store-section-title">
              <span>找回结果（共 {recoveredOrders.length} 笔）</span>
            </div>
            {recoveredOrders.length > 0 ? (
              <div className="store-order-list">
                {recoveredOrders.map((item) => (
                  <OrderSummaryRow key={item.orderNo ?? item.createdAt} item={item} />
                ))}
              </div>
            ) : (
              <div className="store-alert store-alert--warn">
                验证已通过，但未查询到符合条件的订单记录，请检查邮箱或订单号是否正确。
              </div>
            )}
          </div>
        ) : null}
      </section>
    </div>
  );
}
