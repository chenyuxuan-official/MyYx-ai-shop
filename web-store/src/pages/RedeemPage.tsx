import { useCallback, useEffect, useRef, useState } from 'react';
import type { RedeemLookupVO, RedeemPollVO, SiteConfigVO } from '@shop/api-types';
import {
  ApiError,
  getGoogleExtensionDownloadUrl,
  redeemLookup,
  redeemPoll,
  redeemSubmit,
} from '../lib/api';
import { formatCountdown, formatShanghaiTime, getSafeHttpUrl, isInternalPath } from '../lib/format';
import { Link, useRouter } from '../lib/router';

interface RedeemPageProps {
  siteConfig: SiteConfigVO;
}

type WizardStep = 1 | 2 | 3;

function getSafeDownloadHref(rawUrl: string | undefined, code: string): string {
  const trimmed = (rawUrl ?? '').trim();
  if (trimmed && (isInternalPath(trimmed) || /^https?:\/\//i.test(trimmed))) {
    return trimmed;
  }
  return getGoogleExtensionDownloadUrl(code);
}

function getCodeStatusLabel(status?: string): string {
  const lower = (status || '').toLowerCase();
  if (lower === 'unused' || lower === 'valid' || lower === 'available') return '卡密有效';
  if (lower === 'redeemed' || lower === 'redeemed_succeeded' || lower === 'used') return '已使用';
  if (lower === 'redeeming' || lower === 'processing') return '充值中';
  return '卡密不可用';
}

export function RedeemPage({ siteConfig }: RedeemPageProps) {
  const { location } = useRouter();
  const initialQueryCode = (new URLSearchParams(location.search).get('code') ?? '').trim();

  const [step, setStep] = useState<WizardStep>(1);
  const [codeInput, setCodeInput] = useState<string>(initialQueryCode);
  const [autoFilled, setAutoFilled] = useState<boolean>(Boolean(initialQueryCode));

  // Step 1: Lookup
  const [lookupLoading, setLookupLoading] = useState<boolean>(false);
  const [lookupData, setLookupData] = useState<RedeemLookupVO | null>(null);
  const [lookupError, setLookupError] = useState<string | null>(null);

  // Step 2: Submit Session
  const [sessionInput, setSessionInput] = useState<string>('');
  const [submitting, setSubmitting] = useState<boolean>(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [pasteNotice, setPasteNotice] = useState<string | null>(null);

  // Step 3: Poll
  const [redeemOrderNo, setRedeemOrderNo] = useState<string>('');
  const [pollData, setPollData] = useState<RedeemPollVO | null>(null);
  const [pollError, setPollError] = useState<string | null>(null);
  const [startedAtMs, setStartedAtMs] = useState<number>(0);
  const [verifiedAtStr, setVerifiedAtStr] = useState<string>('');
  const [submittedAtStr, setSubmittedAtStr] = useState<string>('');
  const [nowMs, setNowMs] = useState<number>(() => Date.now());

  const autoLookupDoneRef = useRef<string>('');

  const runLookup = useCallback(async (rawCode: string, fromAuto = false) => {
    const trimmed = rawCode.trim();
    if (!trimmed) {
      setLookupError('请先输入或粘贴您的卡密');
      setLookupData(null);
      return;
    }
    setLookupLoading(true);
    setLookupError(null);
    if (!fromAuto) {
      setAutoFilled(false);
    }
    try {
      const data = await redeemLookup(trimmed);
      setLookupData(data);
      setVerifiedAtStr(formatShanghaiTime(new Date().toISOString(), true).slice(-8));
      if (!data.valid) {
        setLookupError(data.message || '该卡密无效或已核销，请核对后重试');
      }
    } catch (err) {
      setLookupData(null);
      setLookupError(err instanceof ApiError ? err.message : '卡密核验失败，请稍后重试');
    } finally {
      setLookupLoading(false);
    }
  }, []);

  // 自动带入 ?code= 并自动 lookup
  useEffect(() => {
    const params = new URLSearchParams(location.search);
    const qCode = (params.get('code') ?? '').trim();
    if (qCode && autoLookupDoneRef.current !== qCode) {
      autoLookupDoneRef.current = qCode;
      setCodeInput(qCode);
      setAutoFilled(true);
      void runLookup(qCode, true);
    }
  }, [location.search, runLookup]);

  // Step 3 秒级时钟（用于已耗时与人机验证倒计时）
  useEffect(() => {
    if (step !== 3) return;
    const isTerminal = pollData?.status === 'succeeded' || pollData?.status === 'failed';
    if (isTerminal) return;
    const timer = window.setInterval(() => {
      setNowMs(Date.now());
    }, 1000);
    return () => window.clearInterval(timer);
  }, [step, pollData?.status]);

  const executePoll = useCallback(async (code: string, orderNo?: string) => {
    if (!code.trim()) return;
    try {
      const data = await redeemPoll(code.trim(), orderNo || undefined);
      setPollData(data);
      setPollError(null);
      if (data.orderNo) {
        setRedeemOrderNo(data.orderNo);
      }
    } catch (err) {
      setPollError(err instanceof ApiError ? err.message : '同步进度暂遇波动，系统将继续重试');
    }
  }, []);

  const executePollRef = useRef(executePoll);
  executePollRef.current = executePoll;

  // Step 3 每 3 秒轮询 redeem_poll
  useEffect(() => {
    if (step !== 3) return;
    const activeCode = (lookupData?.code || codeInput).trim();
    if (!activeCode) return;
    const isTerminal = pollData?.status === 'succeeded' || pollData?.status === 'failed';
    if (isTerminal) return;

    let inFlight = false;
    const tick = async () => {
      if (document.hidden || inFlight) return;
      inFlight = true;
      try {
        await executePollRef.current(activeCode, redeemOrderNo);
      } finally {
        inFlight = false;
      }
    };

    const interval = window.setInterval(() => {
      void tick();
    }, 3000);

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
  }, [step, lookupData?.code, codeInput, redeemOrderNo, pollData?.status]);

  const handlePasteFromClipboard = async () => {
    setPasteNotice(null);
    try {
      if (navigator.clipboard && typeof navigator.clipboard.readText === 'function') {
        const text = await navigator.clipboard.readText();
        if (text && text.trim()) {
          setSessionInput(text.trim());
          setPasteNotice('已从剪贴板粘贴凭证');
          return;
        }
      }
      setPasteNotice('未读取到剪贴板文本，请手动长按输入框粘贴');
    } catch {
      setPasteNotice('浏览器限制自动读取剪贴板，请手动长按输入框粘贴');
    }
  };

  const handleSubmitRedeem = async () => {
    const activeCode = (lookupData?.code || codeInput).trim();
    const trimmedSession = sessionInput.trim();
    if (!activeCode) {
      setSubmitError('卡密信息缺失，请返回第 1 步重新核验');
      return;
    }
    if (!trimmedSession) {
      setSubmitError('请先按左侧指引复制并粘贴一次性凭证文本');
      return;
    }
    setSubmitting(true);
    setSubmitError(null);
    try {
      const res = await redeemSubmit(activeCode, trimmedSession);
      // 充完即焚：提交成功后立刻清空前端内存中的凭证文本
      setSessionInput('');
      setRedeemOrderNo(res.orderNo || '');
      const now = Date.now();
      setStartedAtMs(now);
      setNowMs(now);
      setSubmittedAtStr(formatShanghaiTime(new Date(now).toISOString(), true).slice(-8));
      setPollData({
        orderNo: res.orderNo || '',
        code: activeCode,
        status: 'processing',
        codeStatus: 'redeeming',
        progress: 25,
        stageText: res.message || '已接收一次性凭证，正在对接官网直充通道…',
        message: '',
        accountMasked: '',
        planName: lookupData?.planName || '',
        autoRenewDisabled: false,
        codeReturned: false,
        captcha: undefined,
        completedAt: undefined,
      });
      setPollError(null);
      setStep(3);
      // 立即执行一次首轮轮询
      void executePoll(activeCode, res.orderNo);
    } catch (err) {
      setSubmitError(err instanceof ApiError ? err.message : '提交直充失败，请检查凭证格式后重试');
    } finally {
      setSubmitting(false);
    }
  };

  const handleChangeCode = () => {
    setCodeInput('');
    setAutoFilled(false);
    setLookupData(null);
    setLookupError(null);
    setSessionInput('');
    setSubmitError(null);
    setPollData(null);
    setRedeemOrderNo('');
    setStep(1);
  };

  const handleRetryFromStep2 = () => {
    setSessionInput('');
    setSubmitError(null);
    setPollData(null);
    setPollError(null);
    setStep(2);
  };

  const activeCode = (lookupData?.code || codeInput).trim();
  const guide = lookupData?.activationGuide;
  const safeSessionUrl = getSafeHttpUrl(guide?.sessionUrl);
  const safeCaptchaUrl = getSafeHttpUrl(pollData?.captcha?.url);

  const captchaRemainingMs =
    pollData?.captcha?.expiresAt
      ? Math.max(0, new Date(pollData.captcha.expiresAt).getTime() - nowMs)
      : 0;
  const elapsedSec = startedAtMs > 0 ? Math.max(0, Math.floor((nowMs - startedAtMs) / 1000)) : 0;
  const progressPct = Math.min(100, Math.max(5, pollData?.progress ?? 35));
  const isCodeReturned = Boolean(
    pollData?.codeReturned || (pollData?.codeStatus || '').toLowerCase() === 'unused_returned',
  );
  const contact = siteConfig.supportContact;

  return (
    <div className="redeem-shell">
      {/* 顶部 3 步向导栏（桌面带副标题 / 手机紧凑三列） */}
      <div className="redeem-wizard-bar" aria-label="站内直充步骤">
        <div className="redeem-w-step">
          <span
            className={`redeem-w-dot ${
              step > 1 ? 'is-done' : step === 1 ? 'is-active' : 'is-wait'
            }`}
            aria-hidden="true"
          >
            {step > 1 ? '✓' : '1'}
          </span>
          <div className="redeem-w-text">
            <div
              className={`redeem-w-label ${
                step > 1 ? 'is-done' : step === 1 ? 'is-active' : ''
              }`}
            >
              {step > 1 ? '已验卡' : '核验卡密'}
            </div>
            <div className="redeem-w-sub">
              {lookupData?.valid ? lookupData.planName || '套餐已识别' : '自动带入或粘贴卡密'}
            </div>
          </div>
        </div>

        <div className={`redeem-w-conn ${step > 1 ? 'is-done' : ''}`} aria-hidden="true" />

        <div className="redeem-w-step">
          <span
            className={`redeem-w-dot ${
              step > 2 ? 'is-done' : step === 2 ? 'is-active' : 'is-wait'
            }`}
            aria-hidden="true"
          >
            {step > 2 ? '✓' : '2'}
          </span>
          <div className="redeem-w-text">
            <div
              className={`redeem-w-label ${
                step > 2 ? 'is-done' : step === 2 ? 'is-active' : ''
              }`}
            >
              {step > 2 ? '已提交' : '粘贴凭证'}
            </div>
            <div className="redeem-w-sub">按指引获取 · 充完即焚</div>
          </div>
        </div>

        <div className={`redeem-w-conn ${step > 2 ? 'is-done' : ''}`} aria-hidden="true" />

        <div className="redeem-w-step">
          <span
            className={`redeem-w-dot ${
              pollData?.status === 'succeeded'
                ? 'is-done'
                : step === 3
                  ? 'is-active'
                  : 'is-wait'
            }`}
            aria-hidden="true"
          >
            {pollData?.status === 'succeeded' ? '✓' : '3'}
          </span>
          <div className="redeem-w-text">
            <div
              className={`redeem-w-label ${
                pollData?.status === 'succeeded'
                  ? 'is-done'
                  : step === 3
                    ? 'is-active'
                    : ''
              }`}
            >
              {pollData?.status === 'succeeded' ? '直充完成' : step === 3 ? '直充中' : '实时直充'}
            </div>
            <div className="redeem-w-sub">约 30~60 秒完成</div>
          </div>
        </div>
      </div>

      {/* ==================== STEP 1: 核验卡密 ==================== */}
      {step === 1 ? (
        <div className="redeem-step1-stack">
          <section className="redeem-card redeem-card--gold">
            <div className="redeem-eyebrow">STEP 1 / 3 · 卡密识别</div>
            <h1 className="redeem-title">输入或核对您的专属卡密</h1>
            <p className="redeem-sub">
              从订单页点「直达站内直充页」会自动带入卡密，也支持手动粘贴其他卡密进行核验。
            </p>

            {autoFilled && lookupData?.valid ? (
              <div className="redeem-autofill-tag">✓ 已从订单自动带入卡密 · 可直接下一步</div>
            ) : null}

            <div className="redeem-code-input-row">
              <input
                type="text"
                className="redeem-code-input"
                value={codeInput}
                placeholder="请粘贴您的卡密，如 CODE-XXXX-XXXX"
                aria-label="卡密输入框"
                onChange={(e) => {
                  setCodeInput(e.target.value);
                  setAutoFilled(false);
                }}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') {
                    void runLookup(codeInput, false);
                  }
                }}
              />
              {codeInput ? (
                <button type="button" className="redeem-clear-btn" onClick={handleChangeCode}>
                  换一张卡
                </button>
              ) : null}
              <button
                type="button"
                className="store-btn store-btn--dark store-btn--sm"
                disabled={lookupLoading || !codeInput.trim()}
                onClick={() => void runLookup(codeInput, false)}
              >
                {lookupLoading ? '核验中...' : '核验卡密'}
              </button>
            </div>

            {lookupError ? (
              <div className="store-alert store-alert--danger" role="alert" style={{ marginTop: 12 }}>
                {lookupError}
              </div>
            ) : null}

            {lookupData ? (
              <div className={`redeem-plan-box ${lookupData.valid ? '' : 'is-invalid'}`}>
                <div className="redeem-plan-top">
                  <div className="redeem-plan-name">
                    {lookupData.planName || lookupData.brandName || '数字权益套餐'}
                    {lookupData.region ? ` · ${lookupData.region}` : ''}
                  </div>
                  <span className={`redeem-plan-badge ${lookupData.valid ? 'is-ok' : 'is-err'}`}>
                    {lookupData.valid ? '卡密有效' : getCodeStatusLabel(lookupData.status)}
                  </span>
                </div>
                <div className="redeem-plan-meta">
                  {lookupData.brandName ? (
                    <span className="redeem-plan-chip">品牌：{lookupData.brandName}</span>
                  ) : null}
                  <span className="redeem-plan-chip">站内自动直充</span>
                  <span className="redeem-plan-chip">支持失败自动退卡</span>
                </div>
              </div>
            ) : null}

            <button
              type="button"
              className="redeem-btn-gold"
              disabled={lookupLoading || !lookupData?.valid}
              onClick={() => {
                setSubmitError(null);
                setStep(2);
              }}
            >
              确认套餐，下一步获取凭证 →
            </button>
          </section>

          <section className="redeem-trust-strip" aria-label="安全与服务保障">
            <div className="redeem-trust-item">
              <span className="redeem-trust-ic" aria-hidden="true">
                🔒
              </span>
              <div>
                <strong>零密码 · 充完即焚</strong>
                ：全程无需提供账号密码，一次性 Session 凭证仅内存瞬时转发，不落库。
              </div>
            </div>
            <div className="redeem-trust-item">
              <span className="redeem-trust-ic" aria-hidden="true">
                🛡
              </span>
              <div>
                <strong>失败不扣卡密</strong>
                ：若凭证过期或风控中止，卡密自动退回可用状态，可原卡重试。
              </div>
            </div>
            <div className="redeem-trust-item">
              <span className="redeem-trust-ic" aria-hidden="true">
                ⚡
              </span>
              <div>
                <strong>全程约 30~60 秒</strong>
                ：充值成功后自动关闭次月续费，彻底无自动扣款隐患。
              </div>
            </div>
          </section>
        </div>
      ) : null}

      {/* ==================== STEP 2: 动态指引与粘贴凭证 ==================== */}
      {step === 2 && lookupData ? (
        <section className="redeem-card redeem-card--gold">
          <div className="redeem-step2-head">
            <div>
              <h1 className="redeem-title">第 2 步：按指引获取并粘贴 Session 凭证</h1>
              <p className="redeem-sub">
                系统已根据卡密动态加载 {lookupData.brandName || '专属'} 激活步骤，全程在本站内直充完成。
              </p>
            </div>
            <div className="redeem-step2-head-right">
              <span className="redeem-code-pill">已验卡 · {activeCode}</span>
              <button
                type="button"
                className="store-btn store-btn--ghost store-btn--sm"
                onClick={() => setStep(1)}
              >
                ← 上一步
              </button>
            </div>
          </div>

          <div className="redeem-step2-grid">
            {/* 左侧动态指引 */}
            <div className="redeem-guide-panel">
              <div className="redeem-guide-head">
                <strong className="redeem-guide-title">
                  {guide?.title || '如何获取 Session 凭证'}
                </strong>
                {guide?.brandTag || lookupData.brandName ? (
                  <span className="redeem-guide-tag">
                    {guide?.brandTag || lookupData.brandName}
                  </span>
                ) : null}
              </div>

              <div className="redeem-guide-steps">
                {(guide?.steps && guide.steps.length > 0
                  ? guide.steps
                  : [
                      '在当前浏览器登录您要充值的目标官网账号（无需退登）。',
                      '点击下方按钮打开官网凭证页，全选并复制完整 JSON / Cookie 文本。',
                      '回到本页粘贴到右侧输入框，点击「提交凭证，立即开始直充」。',
                    ]
                ).map((stepText, idx) => (
                  <div key={idx} className="redeem-g-row">
                    <span className="redeem-g-num">{idx + 1}</span>
                    <span>{stepText}</span>
                  </div>
                ))}
              </div>

              {guide?.notes ? <div className="redeem-guide-notes">{guide.notes}</div> : null}

              <div className="redeem-guide-actions">
                {safeSessionUrl ? (
                  <a
                    href={safeSessionUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="redeem-btn-dark"
                  >
                    {guide?.sessionButtonText || '一键跳转官网获取 Session'} ↗
                  </a>
                ) : null}

                {guide?.showExtensionDownload ? (
                  <a
                    href={getSafeDownloadHref(guide.extensionDownloadUrl, activeCode)}
                    className="redeem-btn-plugin"
                    download
                  >
                    Google One 辅助插件下载 ⬇
                  </a>
                ) : null}
              </div>
            </div>

            {/* 右侧粘贴凭证与提交 */}
            <div className="redeem-submit-panel">
              <div className="redeem-submit-label-row">
                <span>一次性凭证输入框（Session JSON / Cookie）</span>
                <div className="redeem-submit-tools">
                  <button
                    type="button"
                    className="redeem-text-link"
                    onClick={() => void handlePasteFromClipboard()}
                  >
                    一键粘贴
                  </button>
                  {sessionInput ? (
                    <button
                      type="button"
                      className="redeem-text-link is-muted"
                      onClick={() => setSessionInput('')}
                    >
                      清空重写
                    </button>
                  ) : null}
                </div>
              </div>

              <textarea
                className="redeem-textarea"
                rows={5}
                value={sessionInput}
                placeholder='请粘贴完整凭证文本，例如：{"user":{"email":"buyer@example.com"},"expires":"2027-01-15T09:12:00Z"}'
                aria-label="一次性凭证输入框"
                onChange={(e) => {
                  setSessionInput(e.target.value);
                  setSubmitError(null);
                }}
              />

              {pasteNotice ? <div className="redeem-paste-hint">{pasteNotice}</div> : null}

              <div className="redeem-privacy-box">
                <span className="redeem-privacy-ic" aria-hidden="true">
                  ✓
                </span>
                <span className="redeem-privacy-text">
                  隐私承诺：凭证仅内存瞬时转发直充，充完即焚，绝不保存或记录日志。
                </span>
              </div>

              {submitError ? (
                <div className="store-alert store-alert--danger" role="alert" style={{ margin: 0 }}>
                  {submitError}
                </div>
              ) : null}

              <button
                type="button"
                className="redeem-btn-gold"
                disabled={submitting || !sessionInput.trim()}
                onClick={() => void handleSubmitRedeem()}
              >
                {submitting ? '正在加密转发并启动直充...' : '提交凭证，立即开始直充 →'}
              </button>
            </div>
          </div>
        </section>
      ) : null}

      {/* ==================== STEP 3: 每 3 秒轮询 4 态 ==================== */}
      {step === 3 && pollData ? (
        <div className="redeem-step3-stack" aria-live="polite">
          {/* 1. processing 态 */}
          {pollData.status === 'processing' ? (
            <section className="redeem-state-card">
              <div className="redeem-st-head">
                <span className="redeem-st-tag is-run">● 正在直充</span>
                <span className="redeem-st-code">每 3 秒自动同步 · 已耗时 {elapsedSec}s</span>
              </div>

              <div className="redeem-poll-hero">
                <div className="redeem-spinner-ring">{progressPct}%</div>
                <h2 className="redeem-st-title">
                  正在为您的账号直充 {pollData.planName || lookupData?.planName || '会员权益'}
                </h2>
                <p className="redeem-st-desc">
                  {pollData.stageText ||
                    '已接收一次性凭证并完成内存瞬时转发（本地已销毁）。预计 20~40 秒完成，请勿关闭页面或重复提交。'}
                </p>
                <div className="redeem-prog-track">
                  <div className="redeem-prog-fill" style={{ width: `${progressPct}%` }} />
                </div>
              </div>

              <div className="redeem-poll-log">
                <div className="redeem-log-row">
                  <span>
                    <span className="redeem-log-ok">✓</span>卡密核验通过（
                    {pollData.planName || lookupData?.planName || activeCode}）
                  </span>
                  <span className="redeem-log-time">{verifiedAtStr || '--:--:--'}</span>
                </div>
                <div className="redeem-log-row">
                  <span>
                    <span className="redeem-log-ok">✓</span>凭证瞬时加密转发，本地已销毁
                  </span>
                  <span className="redeem-log-time">{submittedAtStr || '--:--:--'}</span>
                </div>
                <div className="redeem-log-row">
                  <span>
                    <span className="redeem-log-run">●</span>
                    {pollData.stageText || '正在对接官网结算通道…'}
                  </span>
                  <span className="redeem-log-time">进行中</span>
                </div>
              </div>
            </section>
          ) : null}

          {/* 2. awaiting_captcha 态（高亮置顶 + expiresAt 倒计时 + 外跳按钮） */}
          {pollData.status === 'awaiting_captcha' ? (
            <section className="redeem-state-card is-warn">
              <div className="redeem-st-head">
                <span className="redeem-st-tag is-warn">⚠ 需完成人机验证</span>
                {pollData.captcha?.expiresAt ? (
                  <span className="redeem-countdown-chip">
                    剩余 {formatCountdown(captchaRemainingMs)}
                  </span>
                ) : (
                  <span className="redeem-st-code">每 3 秒自动同步</span>
                )}
              </div>

              <h2 className="redeem-st-title">触发官网安全风控，请点击新窗口完成人机验证</h2>
              <p className="redeem-st-desc">
                {pollData.message ||
                  '这是官网正常的反机器人核验。请点击下方按钮在新窗口通过验证，完成后切回本页即可，系统会继续自动轮询直充。'}
              </p>

              <div className="redeem-st-actions">
                {safeCaptchaUrl ? (
                  <a
                    href={safeCaptchaUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="redeem-btn-cap"
                  >
                    点击完成官网人机验证 ↗
                  </a>
                ) : null}
                <span className="redeem-cap-hint">验证后自动继续，无需手动刷新</span>
              </div>
            </section>
          ) : null}

          {/* 3. succeeded 态 */}
          {pollData.status === 'succeeded' ? (
            <section className="redeem-state-card is-ok">
              <div className="redeem-st-head">
                <span className="redeem-st-tag is-ok">✓ 充值成功</span>
                <span className="redeem-st-code">
                  {pollData.completedAt
                    ? `${formatShanghaiTime(pollData.completedAt, true)} 完成`
                    : '已到账'}
                </span>
              </div>

              <h2 className="redeem-st-title">
                恭喜！{pollData.planName || lookupData?.planName || '会员权益'} 已成功到账
              </h2>

              <div className="redeem-kv-box">
                <div>
                  <div className="redeem-kv-label">充值账号（已脱敏）</div>
                  <div className="redeem-kv-val">{pollData.accountMasked || '已核销到账'}</div>
                </div>
                <div>
                  <div className="redeem-kv-label">生效套餐</div>
                  <div className="redeem-kv-val">
                    {pollData.planName || lookupData?.planName || '--'}
                  </div>
                </div>
              </div>

              {pollData.autoRenewDisabled ? (
                <div className="redeem-reassure-ok">
                  <span>✓ 已自动关闭次月续费，无自动扣款风险</span>
                  <span>刷新官网即可使用</span>
                </div>
              ) : (
                <div className="redeem-reassure-ok">
                  <span>✓ 会员权益已生效，请刷新目标官网查看最新状态</span>
                </div>
              )}

              <div className="redeem-st-actions">
                <Link to="/orders" className="store-btn store-btn--dark">
                  查看我的订单
                </Link>
                <Link to="/" className="store-btn store-btn--ghost">
                  返回首页选购
                </Link>
              </div>
            </section>
          ) : null}

          {/* 4. failed 态（支持 unused_returned 退卡重试） */}
          {pollData.status === 'failed' ? (
            <section className="redeem-state-card is-err">
              <div className="redeem-st-head">
                <span className="redeem-st-tag is-err">
                  ✕ 直充未完成{isCodeReturned ? ' · 卡密已退回' : ''}
                </span>
                <span className="redeem-st-code">{activeCode}</span>
              </div>

              <h2 className="redeem-st-title">
                {pollData.message || '直充未完成：Session 凭证可能已过期或复制不完整'}
              </h2>

              {isCodeReturned ? (
                <div className="redeem-return-ok">
                  🛡 卡密未消耗，已自动退回可用状态！修正凭证后可用同一张卡密（{activeCode}
                  ）直接重试。
                </div>
              ) : (
                <p className="redeem-st-desc">
                  如您确认未到账或需要人工核查，请保存卡密与订单号联系客服处理。
                </p>
              )}

              <div className="redeem-st-actions">
                {isCodeReturned ? (
                  <button type="button" className="redeem-btn-retry" onClick={handleRetryFromStep2}>
                    返回第 2 步修正凭证重试 →
                  </button>
                ) : (
                  <button type="button" className="redeem-btn-retry" onClick={handleChangeCode}>
                    重新核验卡密
                  </button>
                )}
                {contact?.wechat || contact?.tg || contact?.email ? (
                  <span className="redeem-help-text">
                    客服：
                    {contact.wechat ? `微信 ${contact.wechat} ` : ''}
                    {contact.tg ? `TG ${contact.tg} ` : ''}
                    {contact.email ? contact.email : ''}
                  </span>
                ) : null}
              </div>
            </section>
          ) : null}

          {pollError ? <div className="store-field-hint">{pollError}</div> : null}

          {/* 底部卡密信息条 */}
          <div className="redeem-mini-bar">
            <span>
              当前卡密：<strong className="store-b-mono">{activeCode}</strong>
            </span>
            <span className="redeem-mini-bar-ok">失败自动退卡</span>
          </div>
        </div>
      ) : null}
    </div>
  );
}
