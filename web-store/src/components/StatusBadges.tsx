import {
  getFulfillmentStatusMeta,
  getOrderStatusMeta,
  getPaymentStatusMeta,
} from '../lib/format';
import type { BadgeTone } from '../lib/format';

export function StatusPill({ label, tone }: { label: string; tone: BadgeTone }) {
  return <span className={`store-badge store-badge--${tone}`}>{label}</span>;
}

interface OrderThreeStateProps {
  orderStatus?: string;
  paymentStatus?: string;
  fulfillmentStatus?: string;
  fulfillmentType?: string;
  compact?: boolean;
}

export function OrderThreeStateBadges({
  orderStatus,
  paymentStatus,
  fulfillmentStatus,
  fulfillmentType,
  compact = false,
}: OrderThreeStateProps) {
  const oMeta = getOrderStatusMeta(orderStatus);
  const pMeta = getPaymentStatusMeta(paymentStatus);
  const fMeta = getFulfillmentStatusMeta(fulfillmentStatus, fulfillmentType);

  return (
    <div className={`store-state-row ${compact ? 'store-state-row--compact' : ''}`}>
      <StatusPill label={compact ? oMeta.label : `订单：${oMeta.label}`} tone={oMeta.tone} />
      <StatusPill label={compact ? pMeta.label : `支付：${pMeta.label}`} tone={pMeta.tone} />
      <StatusPill label={compact ? fMeta.label : `发货：${fMeta.label}`} tone={fMeta.tone} />
    </div>
  );
}

interface OrderStepperProps {
  orderStatus?: string;
  paymentStatus?: string;
  fulfillmentStatus?: string;
}

export function OrderProgressSteps({
  orderStatus,
  paymentStatus,
  fulfillmentStatus,
}: OrderStepperProps) {
  const isPaid = paymentStatus === 'PAID' || orderStatus === 'PAID' || orderStatus === 'COMPLETED';
  const isDelivered = fulfillmentStatus === 'DELIVERED' || orderStatus === 'COMPLETED';
  const isClosed =
    orderStatus === 'CANCELLED' ||
    orderStatus === 'REFUNDED' ||
    orderStatus === 'EXCEPTION' ||
    orderStatus === 'PAID_AFTER_CANCEL';

  const steps = [
    { key: 'created', title: '1. 已提交订单', done: true, active: !isPaid && !isClosed },
    { key: 'paid', title: '2. 确认收款', done: isPaid, active: isPaid && !isDelivered && !isClosed },
    { key: 'delivered', title: '3. 发货完成', done: isDelivered, active: isDelivered },
  ];

  return (
    <ol className="store-stepper" aria-label="订单进度">
      {steps.map((step) => (
        <li
          key={step.key}
          className={`store-step ${step.done ? 'is-done' : ''} ${step.active ? 'is-active' : ''}`}
        >
          <span className="store-step-dot" aria-hidden="true">
            {step.done ? '✓' : '·'}
          </span>
          <span className="store-step-label">{step.title}</span>
        </li>
      ))}
    </ol>
  );
}
