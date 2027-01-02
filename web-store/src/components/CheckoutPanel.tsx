import { useEffect, useMemo, useRef, useState } from 'react';
import type {
  FulfillmentOptionVO,
  OrderCreateBody,
  PaymentOptionVO,
  ProductBrandVO,
  ProductSpecSummaryVO,
  SpecOptionsVO,
} from '@shop/api-types';
import { ApiError, createOrder, sendCheckoutEmailCode } from '../lib/api';
import {
  formatPrice,
  formatPriceDelta,
  generateIdempotencyKey,
  getPaymentChannelLabel,
  isInSiteQrPayUrl,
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
const VERIFY_CODE_PATTERN = /^\d{6}$/;
const COOLDOWN_STORAGE_KEY = 'mayou_checkout_email_cooldown_v1';
const DEFAULT_COOLDOWN_SECONDS = 60;

function normalizeEmail(raw: string): string {
  return raw.trim().toLowerCase();
}

function readCooldownMap(): Record<string, number> {
  try {
    const raw = window.sessionStorage.getItem(COOLDOWN_STORAGE_KEY);
    if (!raw) {
      return {};
    }
    const parsed = JSON.parse(raw) as unknown;
    if (!parsed || typeof parsed !== 'object') {
      return {};
    }
    const now = Date.now();
    const cleaned: Record<string, number> = {};
    for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
      if (typeof v === 'number' && Number.isFinite(v) && v > now) {
        cleaned[k] = v;
      }
    }
    return cleaned;
  } catch {
    return {};
  }
}

function getEmailCooldownRemaining(normalizedEmail: string): number {
  if (!normalizedEmail) {
    return 0;
  }
  const map = readCooldownMap();
  const expireAt = map[normalizedEmail];
  if (!expireAt) {
    return 0;
  }
  return Math.max(0, Math.ceil((expireAt - Date.now()) / 1000));
}

function saveEmailCooldown(normalizedEmail: string, seconds: number): void {
  if (!normalizedEmail || seconds <= 0) {
    return;
  }
  try {
    const map = readCooldownMap();
    map[normalizedEmail] = Date.now() + seconds * 1000;
    window.sessionStorage.setItem(COOLDOWN_STORAGE_KEY, JSON.stringify(map));
  } catch {
    // Ignore storage errors in restricted environments
  }
}

function parseRetrySeconds(message: string): number {
  const match = message.match(/(\d+)\s*秒/);
  if (!match) {
    return DEFAULT_COOLDOWN_SECONDS;
  }
  const sec = Number.parseInt(match[1], 10);
  return Number.isFinite(sec) && sec > 0 ? sec : DEFAULT_COOLDOWN_SECONDS;
}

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
  const [emailVerifyCode, setEmailVerifyCode] = useState<string>('');
  const [sendingCode, setSendingCode] = useState<boolean>(false);
  const [sendCooldown, setSendCooldown] = useState<number>(0);
  const [codeNotice, setCodeNotice] = useState<string | null>(null);
  const [codeError, setCodeError] = useState<string | null>(null);
  const [customerFields, setCustomerFields] = useState<Record<string, string>>({});
  const [visibleSecrets, setVisibleSecrets] = useState<Record<string, boolean>>({});
  const [mustReadChecked, setMustReadChecked] = useState<boolean>(false);
  const [mustReadHighlight, setMustReadHighlight] = useState<boolean>(false);
  const [mustReadExpanded, setMustReadExpanded] = useState<boolean>(false);
  const [invalidFieldKey, setInvalidFieldKey] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState<boolean>(false);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [tooManyUnpaid, setTooManyUnpaid] = useState<boolean>(false);

  const idempotencyKeyRef = useRef<string>(generateIdempotencyKey());
  const emailInputRef = useRef<HTMLInputElement | null>(null);
  const codeInputRef = useRef<HTMLInputElement | null>(null);
  const dynamicFieldRefs = useRef<Record<string, HTMLInputElement | null>>({});
  const mustReadBoxRef = useRef<HTMLDivElement | null>(null);
  const normalizedEmailRef = useRef<string>('');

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
    setMustReadExpanded(false);
    setInvalidFieldKey(null);
    setErrorMsg(null);
    setTooManyUnpaid(false);
    idempotencyKeyRef.current = generateIdempotencyKey();
  }, [spec?.id, selectedFulfillment?.methodId]);

  const focusInvalidElement = (fieldKey: string, el: HTMLElement | null) => {
    setInvalidFieldKey(fieldKey);
    if (!el) {
      return;
    }
    el.scrollIntoView({ behavior: 'smooth', block: 'center' });
    if (el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement) {
      try {
        el.focus({ preventScroll: true });
      } catch {
        el.focus();
      }
    }
  };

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
    if (invalidFieldKey === `cf:${key}`) {
      setInvalidFieldKey(null);
    }
  };

  const toggleSecret = (key: string) => {
    setVisibleSecrets((prev) => ({ ...prev, [key]: !prev[key] }));
  };

  // Keep per-email cooldown ticker aligned with sessionStorage deadline
  useEffect(() => {
    const normalized = normalizeEmail(email);
    normalizedEmailRef.current = normalized;
    const remaining = getEmailCooldownRemaining(normalized);
    setSendCooldown(remaining);
    if (remaining <= 0) {
      return;
    }
    const timer = window.setInterval(() => {
      const next = getEmailCooldownRemaining(normalized);
      setSendCooldown(next);
      if (next <= 0) {
        window.clearInterval(timer);
      }
    }, 1000);
    return () => window.clearInterval(timer);
  }, [email, sendCooldown > 0]);

  const handleEmailChange = (nextRawEmail: string) => {
    const prevNormalized = normalizeEmail(email);
    const nextNormalized = normalizeEmail(nextRawEmail);
    setEmail(nextRawEmail);
    refreshIdempotencyKey();
    setErrorMsg(null);
    setCodeError(null);
    if (invalidFieldKey === 'email') {
      setInvalidFieldKey(null);
    }
    if (nextNormalized !== prevNormalized) {
      setEmailVerifyCode('');
      setCodeNotice(null);
      setSendCooldown(getEmailCooldownRemaining(nextNormalized));
    }
  };

  const handleSendEmailCode = async () => {
    if (sendingCode) {
      return;
    }
    setCodeError(null);
    setCodeNotice(null);
    setErrorMsg(null);

    const normalized = normalizeEmail(email);
    if (!EMAIL_PATTERN.test(normalized)) {
      setCodeError('请输入正确的收货邮箱地址后再获取验证码');
      focusInvalidElement('email', emailInputRef.current);
      return;
    }

    const existingCooldown = getEmailCooldownRemaining(normalized);
    if (existingCooldown > 0) {
      setSendCooldown(existingCooldown);
      setCodeError(`该邮箱验证码发送过于频繁，请 ${existingCooldown} 秒后重试`);
      return;
    }

    setSendingCode(true);
    try {
      const res = await sendCheckoutEmailCode({ email: normalized });
      const cooldownSec =
        typeof res.cooldownSeconds === 'number' && res.cooldownSeconds > 0
          ? res.cooldownSeconds
          : DEFAULT_COOLDOWN_SECONDS;
      const expiresMin = Math.max(
        1,
        Math.round(
          (typeof res.expiresInSeconds === 'number' && res.expiresInSeconds > 0
            ? res.expiresInSeconds
            : 600) / 60,
        ),
      );
      saveEmailCooldown(normalized, cooldownSec);
      if (normalizedEmailRef.current === normalized) {
        setSendCooldown(cooldownSec);
        setCodeNotice(
          `6 位验证码已发送至您的收货邮箱（${expiresMin} 分钟内有效，请留意收件箱及垃圾箱）。`,
        );
      }
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.httpStatus === 429 || err.code === 10002) {
          const retrySec = parseRetrySeconds(err.message);
          saveEmailCooldown(normalized, retrySec);
          if (normalizedEmailRef.current === normalized) {
            setSendCooldown(retrySec);
            setCodeError(err.message);
          }
        } else if (normalizedEmailRef.current === normalized) {
          setCodeError(err.message);
        }
      } else if (normalizedEmailRef.current === normalized) {
        setCodeError('验证码发送失败，请稍后重试');
      }
    } finally {
      setSendingCode(false);
    }
  };

  const handleSubmit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (submitting || !spec?.id || !selectedFulfillment?.methodId || !selectedPayment?.paymentMethodId) {
      return;
    }

    setErrorMsg(null);
    setCodeError(null);
    setTooManyUnpaid(false);
    setInvalidFieldKey(null);
    setMustReadHighlight(false);

    const normalizedEmail = normalizeEmail(email);
    if (!EMAIL_PATTERN.test(normalizedEmail)) {
      setErrorMsg('请输入正确的收货邮箱地址，用于接收订单号与卡密备份');
      focusInvalidElement('email', emailInputRef.current);
      return;
    }

    const cleanedVerifyCode = emailVerifyCode.trim();
    if (!VERIFY_CODE_PATTERN.test(cleanedVerifyCode)) {
      setErrorMsg('请输入邮箱中收到的 6 位数字验证码');
      focusInvalidElement('code', codeInputRef.current);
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
        focusInvalidElement(`cf:${key}`, dynamicFieldRefs.current[key] ?? null);
        return;
      }
    }

    if (options?.mustReadAck && !mustReadChecked) {
      setMustReadHighlight(true);
      setInvalidFieldKey('mustRead');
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
      emailVerifyCode: cleanedVerifyCode,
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
        if (isInSiteQrPayUrl(payUrl)) {
          navigate(`/orders/${encodeURIComponent(orderNo)}`);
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

      <form id="store-checkout-form" onSubmit={handleSubmit} noValidate>
        {selectedFulfillment?.stockStatus === 'BACKORDER' ? (
          <div className="store-alert store-alert--warn" role="status">
            <div className="store-alert-title">缺货可订 · 补货后自动发卡</div>
            当前备货中，店主补货后将自动发卡并邮件通知。
          </div>
        ) : null}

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

        {/* Single Receiver Email (standalone full-width row) */}
        <div className="store-field">
          <label htmlFor="buyer-email" className="store-label">
            <span>
              收货邮箱<span className="store-required-star">*</span>
            </span>
            <span className="store-label-note">免注册 · 同步发卡密</span>
          </label>
          <input
            ref={emailInputRef}
            id="buyer-email"
            type="email"
            autoComplete="email"
            className={`store-input${invalidFieldKey === 'email' ? ' is-invalid' : ''}`}
            placeholder="例如：name@example.com"
            value={email}
            onChange={(e) => handleEmailChange(e.target.value)}
            aria-invalid={invalidFieldKey === 'email'}
            required
          />
          <p className="store-field-hint store-field-hint--desktop">
            免注册直买：付款后自动发货，并将订单号与发货内容同步备份至该邮箱。
          </p>
        </div>

        {/* 6-digit Email Verification Code + Send Code Button in the same row (v0.3.2) */}
        <div className="store-field">
          <label htmlFor="buyer-email-code" className="store-label">
            <span>
              6 位邮箱验证码<span className="store-required-star">*</span>
            </span>
            <span className="store-label-note">60s 冷却 · 10分钟有效</span>
          </label>
          <div className="store-code-row">
            <input
              ref={codeInputRef}
              id="buyer-email-code"
              type="text"
              inputMode="numeric"
              maxLength={6}
              autoComplete="one-time-code"
              className={`store-input store-input--code${invalidFieldKey === 'code' ? ' is-invalid' : ''}`}
              placeholder="6 位数字验证码"
              value={emailVerifyCode}
              onChange={(e) => {
                setEmailVerifyCode(e.target.value.replace(/\D/g, '').slice(0, 6));
                refreshIdempotencyKey();
                setErrorMsg(null);
                if (invalidFieldKey === 'code') {
                  setInvalidFieldKey(null);
                }
              }}
              aria-invalid={invalidFieldKey === 'code'}
              required
            />
            <button
              type="button"
              className="store-btn store-btn--soft store-code-send-btn"
              disabled={sendingCode || sendCooldown > 0}
              onClick={() => void handleSendEmailCode()}
            >
              {sendingCode
                ? '发送中...'
                : sendCooldown > 0
                  ? `${sendCooldown}s 后重发`
                  : '获取验证码'}
            </button>
          </div>
          <p className="store-field-hint store-field-hint--desktop">
            验证码 10 分钟内有效，同一邮箱每分钟限发 1 次。
          </p>
        </div>

        {codeNotice ? (
          <div className="store-alert store-alert--ok" role="status">
            {codeNotice}
          </div>
        ) : null}

        {codeError ? (
          <div className="store-alert store-alert--danger" role="alert">
            {codeError}
          </div>
        ) : null}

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
                      ref={(node) => {
                        dynamicFieldRefs.current[key] = node;
                      }}
                      id={`cf-${key}`}
                      type={isSecret && !isVisible ? 'password' : 'text'}
                      autoComplete="off"
                      className={`store-input ${isSecret ? 'store-input--with-toggle' : ''}${
                        invalidFieldKey === `cf:${key}` ? ' is-invalid' : ''
                      }`}
                      placeholder={field.placeholder ?? `请输入${field.label ?? ''}`}
                      value={customerFields[key] ?? ''}
                      onChange={(e) => handleFieldChange(key, e.target.value)}
                      aria-invalid={invalidFieldKey === `cf:${key}`}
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

        {/* Purchase Notice / Must-Read Ack (collapsible on mobile, always expanded on desktop) */}
        {options?.mustRead || options?.mustReadAck ? (
          <div
            ref={mustReadBoxRef}
            className={`store-mustread${mustReadHighlight || invalidFieldKey === 'mustRead' ? ' is-highlight' : ''}${
              mustReadExpanded ? ' is-expanded' : ''
            }`}
          >
            {options.mustRead ? (
              <>
                <button
                  type="button"
                  className="store-mustread-toggle"
                  aria-expanded={mustReadExpanded}
                  onClick={() => setMustReadExpanded((prev) => !prev)}
                >
                  <span className="store-mustread-preview">
                    购买须知：{options.mustRead.replace(/\s+/g, ' ').trim()}
                  </span>
                  <span className="store-mustread-toggle-text">
                    {mustReadExpanded ? '收起 ▴' : '展开全文 ▾'}
                  </span>
                </button>
                <p className="store-mustread-body">{options.mustRead}</p>
              </>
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
                      if (invalidFieldKey === 'mustRead') {
                        setInvalidFieldKey(null);
                      }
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
          className="store-btn store-btn--dark store-btn--lg store-btn--full store-checkout-submit-desktop"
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

      {/* Mobile sticky warm-gold checkout bar */}
      <div className="store-mobile-checkout-bar" role="region" aria-label="底部结算栏">
        <div className="store-mobile-checkout-price">
          <span className="store-mobile-checkout-label">
            {selectedPayment?.name ? `${selectedPayment.name}实付` : '实付金额'}
          </span>
          <span className="store-mobile-checkout-val">
            {formatPrice(payableAmount, currency)}
          </span>
        </div>
        <button
          type="submit"
          form="store-checkout-form"
          className="store-btn store-btn--accent store-mobile-checkout-cta"
          disabled={optionsLoading || !isAvailable || submitting}
        >
          {submitting
            ? '创建中...'
            : optionsLoading
              ? '加载中...'
              : !isAvailable
                ? '暂不可购'
                : `立即支付 ${formatPrice(payableAmount, currency)}`}
        </button>
      </div>
    </section>
  );
}
