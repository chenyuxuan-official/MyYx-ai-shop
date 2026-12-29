import { useEffect, useMemo, useRef, useState } from 'react';
import type {
  FulfillmentOptionVO,
  OrderCreateBody,
  PaymentOptionVO,
  ProductBrandVO,
  ProductSpecSummaryVO,
  SpecOptionsVO,
} from '@shop/api-types';
import { ApiError, createOrder } from '../lib/api';
import {
  formatPrice,
  formatPriceDelta,
  generateIdempotencyKey,
  getPaymentChannelLabel,
  isInternalPath,
  isMockPayUrl,
} from '../lib/format';
import { Link, useRouter } from '../lib/router';

interface CheckoutPanelProps {
  brand: ProductBrandVO;
  spec: ProductSpecSummaryVO | null;
  options: SpecOptionsVO | null;
  optionsLoading: boolean;
  selectedFulfillment: FulfillmentOptionVO | null;
  selectedPayment: PaymentOptionVO | null;
  onSelectPayment: (paymentMethodId: string) => void;
  embedded?: boolean;
}

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export function CheckoutPanel({
  brand,
  spec,
  options,
  optionsLoading,
  selectedFulfillment,
  selectedPayment,
  onSelectPayment,
  embedded = false,
}: CheckoutPanelProps) {
  const { navigate } = useRouter();
  const [email, setEmail] = useState<string>('');
  const [customerFields, setCustomerFields] = useState<Record<string, string>>({});
  const [visibleSecrets, setVisibleSecrets] = useState<Record<string, boolean>>({});
  const [mustReadChecked, setMustReadChecked] = useState<boolean>(false);
  const [mustReadHighlight, setMustReadHighlight] = useState<boolean>(false);
  const [submitting, setSubmitting] = useState<boolean>(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [tooManyUnpaid, setTooManyUnpaid] = useState<boolean>(false);

  const idempotencyKeyRef = useRef<string>(generateIdempotencyKey());
  const mustReadBoxRef = useRef<HTMLDivElement | null>(null);

  const requiredFields = useMemo(
    () => selectedFulfillment?.requiredFields ?? [],
    [selectedFulfillment],
  );
  const paymentMethods = useMemo(() => options?.paymentMethods ?? [], [options]);

  // Reset dynamic fields when switching spec or fulfillment method
  useEffect(() => {
    setCustomerFields({});
    setVisibleSecrets({});
    setMustReadChecked(false);
    setMustReadHighlight(false);
    setErrorMsg(null);
    setTooManyUnpaid(false);
    idempotencyKeyRef.current = generateIdempotencyKey();
  }, [spec?.id, selectedFulfillment?.methodId]);

  const refreshIdempotencyKey = () => {
    idempotencyKeyRef.current = generateIdempotencyKey();
  };

  const payableAmount =
    selectedFulfillment?.effectivePrice ?? options?.basePrice ?? spec?.price ?? '--';
  const currency = brand.currency ?? 'CNY';
  const deltaText = formatPriceDelta(selectedFulfillment?.priceDelta);
  const isAvailable =
    Boolean(spec) &&
    Boolean(selectedFulfillment) &&
    selectedFulfillment?.available !== false &&
    selectedFulfillment?.stockStatus !== 'OUT_OF_STOCK' &&
    Boolean(selectedPayment);

  const handleFieldChange = (key: string, value: string) => {
    setCustomerFields((prev) => ({ ...prev, [key]: value }));
    refreshIdempotencyKey();
    setErrorMsg(null);
  };

  const toggleSecret = (key: string) => {
    setVisibleSecrets((prev) => ({ ...prev, [key]: !prev[key] }));
  };

  const handleSubmit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (submitting || !spec?.id || !selectedFulfillment?.methodId || !selectedPayment?.paymentMethodId) {
      return;
    }

    setErrorMsg(null);
    setTooManyUnpaid(false);

    const normalizedEmail = email.trim().toLowerCase();
    if (!EMAIL_PATTERN.test(normalizedEmail)) {
      setErrorMsg('请输入正确的收货邮箱地址，用于接收订单号与卡密备份');
      return;
    }

    for (const field of requiredFields) {
      const key = field.key ?? '';
      if (!key) {
        continue;
      }
      const val = (customerFields[key] ?? '').trim();
      if (field.required && val.length === 0) {
        setErrorMsg(`请填写「${field.label ?? '必填项'}」`);
        return;
      }
    }

    if (options?.mustReadAck && !mustReadChecked) {
      setMustReadHighlight(true);
      setErrorMsg('请先阅读并勾选同意购买须知');
      mustReadBoxRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      return;
    }

    const cleanedFields: Record<string, string> = {};
    for (const field of requiredFields) {
      if (field.key) {
        const val = (customerFields[field.key] ?? '').trim();
        if (val.length > 0) {
          cleanedFields[field.key] = val;
        }
      }
    }

    const body: OrderCreateBody = {
      specId: spec.id,
      fulfillmentMethodId: selectedFulfillment.methodId,
      paymentMethodId: selectedPayment.paymentMethodId,
      quantity: 1,
      email: normalizedEmail,
      mustReadAck: options?.mustReadAck ? mustReadChecked : true,
      ...(Object.keys(cleanedFields).length > 0 ? { customerFields: cleanedFields } : {}),
    };

    setSubmitting(true);
    try {
      const created = await createOrder(body, idempotencyKeyRef.current);
      const orderNo = created.orderNo;
      if (!orderNo) {
        setErrorMsg('订单创建异常，请稍后重试');
        return;
      }

      const payUrl = created.payment?.payUrl;
      if (payUrl) {
        if (isMockPayUrl(payUrl)) {
          if (isInternalPath(payUrl)) {
            navigate(payUrl);
          } else {
            navigate(`/orders/${encodeURIComponent(orderNo)}?mockPay=1`);
          }
          return;
        }
        if (isInternalPath(payUrl)) {
          navigate(payUrl);
          return;
        }
        window.location.href = payUrl;
        return;
      }

      navigate(`/orders/${encodeURIComponent(orderNo)}`);
    } catch (err) {
      if (err instanceof ApiError) {
        setErrorMsg(err.message);
        if (err.code === 40004) {
          setTooManyUnpaid(true);
        }
      } else {
        setErrorMsg('提交订单失败，请稍后重试');
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <section
      id="checkout-panel"
      className={embedded ? 'store-checkout-embedded' : 'store-card'}
      aria-label="极速下单"
    >
      {!embedded ? (
        <div className="store-checkout-head">
          <h3 className="store-checkout-title">确认下单</h3>
          <span className="store-qty-pill" aria-label="固定购买数量 1 件">
            数量 × 1
          </span>
        </div>
      ) : null}

      {!embedded ? (
        <div className="store-summary-box">
          <div className="store-summary-row">
            <span className="store-summary-label">商品规格</span>
            <span className="store-summary-val">
              {brand.name ?? '精选商品'} · {spec?.name ?? '请选择规格'}
            </span>
          </div>
          {selectedFulfillment ? (
            <div className="store-summary-row">
              <span className="store-summary-label">发货方式</span>
              <span className="store-summary-val">
                {selectedFulfillment.name ?? '标准发货'}
                {deltaText ? ` (${deltaText})` : ''}
              </span>
            </div>
          ) : null}
          <div className="store-summary-row store-summary-total">
            <span className="store-summary-label">应付总额</span>
            <span className="store-price store-price--lg">
              {formatPrice(payableAmount, currency)}
            </span>
          </div>
        </div>
      ) : null}

      <form onSubmit={handleSubmit} noValidate>
        {/* Payment Method Selector */}
        {paymentMethods.length > 0 ? (
          <div className="store-field">
            <label className="store-label">支付方式</label>
            <div className="store-pay-grid">
              {paymentMethods.map((pm) => {
                const selected = pm.paymentMethodId === selectedPayment?.paymentMethodId;
                return (
                  <button
                    key={pm.paymentMethodId ?? pm.name}
                    type="button"
                    className={`store-pay-chip ${selected ? 'is-selected' : ''}`}
                    onClick={() => {
                      if (pm.paymentMethodId) {
                        onSelectPayment(pm.paymentMethodId);
                        refreshIdempotencyKey();
                      }
                    }}
                  >
                    <span className="store-pay-chip-name">
                      {pm.name || getPaymentChannelLabel(pm.channelType, pm.subChannel)}
                    </span>
                    {pm.description ? (
                      <span className="store-pay-chip-desc">{pm.description}</span>
                    ) : null}
                  </button>
                );
              })}
            </div>
          </div>
        ) : null}

        {/* Single Receiver Email (v0.3: no second email, no lookup password) */}
        <div className="store-field">
          <label htmlFor="buyer-email" className="store-label">
            <span>
              收货邮箱<span className="store-required-star">*</span>
            </span>
          </label>
          <input
            id="buyer-email"
            type="email"
            autoComplete="email"
            className="store-input"
            placeholder="例如：name@example.com"
            value={email}
            onChange={(e) => {
              setEmail(e.target.value);
              refreshIdempotencyKey();
              setErrorMsg(null);
            }}
            required
          />
          <p className="store-field-hint">
            免注册直买：付款后自动发货，并将订单号与发货内容同步备份至该邮箱。
          </p>
        </div>

        {/* Dynamic requiredFields for MANUAL fulfillment */}
        {requiredFields.length > 0 ? (
          <div>
            {requiredFields.map((field) => {
              const key = field.key ?? '';
              if (!key) {
                return null;
              }
              const isSecret = Boolean(field.secret);
              const isVisible = Boolean(visibleSecrets[key]);
              return (
                <div key={key} className="store-field">
                  <label htmlFor={`cf-${key}`} className="store-label">
                    <span>
                      {field.label ?? key}
                      {field.required ? <span className="store-required-star">*</span> : null}
                    </span>
                  </label>
                  <div className="store-input-wrap">
                    <input
                      id={`cf-${key}`}
                      type={isSecret && !isVisible ? 'password' : 'text'}
                      autoComplete="off"
                      className={`store-input ${isSecret ? 'store-input--with-toggle' : ''}`}
                      placeholder={field.placeholder ?? `请输入${field.label ?? ''}`}
                      value={customerFields[key] ?? ''}
                      onChange={(e) => handleFieldChange(key, e.target.value)}
                      required={Boolean(field.required)}
                    />
                    {isSecret ? (
                      <button
                        type="button"
                        className="store-input-toggle"
                        onClick={() => toggleSecret(key)}
                      >
                        {isVisible ? '隐藏' : '显示'}
                      </button>
                    ) : null}
                  </div>
                  {isSecret ? (
                    <p className="store-secret-note">
                      敏感资料全程加密保护，仅用于本次代充，完成后支持安全清理。
                    </p>
                  ) : null}
                </div>
              );
            })}
          </div>
        ) : null}

        {/* Purchase Notice / Must-Read Ack */}
        {options?.mustRead || options?.mustReadAck ? (
          <div
            ref={mustReadBoxRef}
            className={`store-mustread ${mustReadHighlight ? 'is-highlight' : ''}`}
          >
            {options.mustRead ? (
              <p className="store-mustread-body">{options.mustRead}</p>
            ) : null}
            {options.mustReadAck ? (
              <label className="store-checkbox-label">
                <input
                  type="checkbox"
                  checked={mustReadChecked}
                  onChange={(e) => {
                    setMustReadChecked(e.target.checked);
                    if (e.target.checked) {
                      setMustReadHighlight(false);
                      setErrorMsg(null);
                    }
                  }}
                />
                <span>我已阅读并知晓上述购买须知，理解数字商品发货后的售后规则</span>
              </label>
            ) : null}
          </div>
        ) : null}

        {errorMsg ? (
          <div className="store-alert store-alert--danger" role="alert">
            <div>{errorMsg}</div>
            {tooManyUnpaid ? (
              <div style={{ marginTop: 8 }}>
                <Link to="/orders" className="store-btn store-btn--ghost store-btn--sm">
                  前往「我的订单」继续支付
                </Link>
              </div>
            ) : null}
          </div>
        ) : null}

        <button
          type="submit"
          className="store-btn store-btn--dark store-btn--lg store-btn--full"
          disabled={optionsLoading || !isAvailable || submitting}
        >
          {submitting
            ? '正在创建订单...'
            : optionsLoading
              ? '正在加载购买选项...'
              : !isAvailable
                ? '当前规格暂不可购买'
                : `立即支付 ${formatPrice(payableAmount, currency)}`}
        </button>
      </form>
    </section>
  );
}
