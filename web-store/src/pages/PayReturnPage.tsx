import { useCallback, useEffect, useState } from 'react';
import type { OrderPaymentStatusVO } from '@shop/api-types';
import { OrderThreeStateBadges } from '../components/StatusBadges';
import { ApiError, getOrderPaymentStatus } from '../lib/api';
import { Link, useRouter } from '../lib/router';

export function PayReturnPage() {
  const { location, navigate } = useRouter();
  const params = new URLSearchParams(location.search);
  const orderNo = params.get('orderNo')?.trim() ?? '';

  const [status, setStatus] = useState<OrderPaymentStatusVO | null>(null);
  const [checking, setChecking] = useState<boolean>(Boolean(orderNo));
  const [cooldown, setCooldown] = useState<number>(0);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  useEffect(() => {
    const timer = window.setInterval(() => {
      setCooldown((prev) => (prev > 0 ? prev - 1 : 0));
    }, 1000);
    return () => window.clearInterval(timer);
  }, []);

  const checkStatus = useCallback(async () => {
    if (!orderNo) {
      return;
    }
    setChecking(true);
    setErrorMsg(null);
    try {
      const res = await getOrderPaymentStatus(orderNo, true);
      setStatus(res);
      const cd = res.syncCooldownRemainingSec ?? 5;
      setCooldown(cd > 0 ? cd : 5);

      if (
        res.paymentStatus === 'PAID' ||
        res.orderStatus === 'COMPLETED' ||
        res.fulfillmentStatus === 'DELIVERED'
      ) {
        navigate(`/orders/${encodeURIComponent(orderNo)}`, { replace: true });
      }
    } catch (err) {
      setErrorMsg(err instanceof ApiError ? err.message : '暂时无法核实支付结果，请稍后重试');
    } finally {
      setChecking(false);
    }
  }, [orderNo, navigate]);

  useEffect(() => {
    if (orderNo) {
      void checkStatus();
    }
  }, [orderNo, checkStatus]);

  if (!orderNo) {
    return (
      <section className="store-card store-card--narrow">
        <h2 className="store-brand-name" style={{ fontSize: 20 }}>
          未识别到订单号
        </h2>
        <p className="store-brand-desc" style={{ marginTop: 8 }}>
          您可以前往「我的订单」查看本机近期订单，或通过收货邮箱验证码找回。
        </p>
        <div className="store-action-bar">
          <Link to="/orders" className="store-btn store-btn--dark">
            前往我的订单
          </Link>
        </div>
      </section>
    );
  }

  return (
    <section className="store-card store-card--narrow">
      <h2 className="store-brand-name" style={{ fontSize: 21 }}>
        {checking ? '正在核实您的支付结果...' : '支付结果确认中'}
      </h2>
      <p className="store-brand-desc" style={{ marginTop: 6 }}>
        订单号：<strong style={{ fontFamily: 'var(--store-font-mono)' }}>{orderNo}</strong>
      </p>

      {status ? (
        <div style={{ marginTop: 14 }}>
          <OrderThreeStateBadges
            orderStatus={status.orderStatus}
            paymentStatus={status.paymentStatus}
            fulfillmentStatus={status.fulfillmentStatus}
          />
        </div>
      ) : null}

      <div className="store-alert store-alert--accent" style={{ marginTop: 16 }}>
        支付平台到账通知通常在数秒内完成。若您已成功扣款，请稍候点击重新核实，切勿重复付款。
      </div>

      {errorMsg ? (
        <div className="store-alert store-alert--danger" role="alert">
          {errorMsg}
        </div>
      ) : null}

      <div className="store-action-bar">
        <button
          type="button"
          className="store-btn store-btn--dark"
          disabled={checking || cooldown > 0}
          onClick={() => void checkStatus()}
        >
          {checking
            ? '核实中...'
            : cooldown > 0
              ? `重新核实 (${cooldown}s)`
              : '重新核实支付状态'}
        </button>
        <Link to={`/orders/${encodeURIComponent(orderNo)}`} className="store-btn store-btn--ghost">
          进入订单详情页
        </Link>
      </div>
    </section>
  );
}
