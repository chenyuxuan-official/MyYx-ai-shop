<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import QRCode from 'qrcode';
import type { TotpSetup, TotpStatus } from '@shop/api-types';
import {
  disableAdminTotp,
  enableAdminTotp,
  getAdminTotpStatus,
  resetAdminRecoveryCodes,
  resetAdminTotp,
  setupAdminTotp,
} from '../api/admin';
import { ApiError, getErrorMessage } from '../api/client';
import { authState, refreshAdminProfile } from '../stores/auth';
import { copyToClipboard, formatShanghaiTime } from '../utils/format';

const loading = ref(false);
const status = ref<TotpStatus>({
  enabled: false,
  boundAt: undefined,
  remainingRecoveryCodes: 0,
  pendingSetupActive: false,
});

// ==================== 首次绑定向导 ====================
const setupStep = ref<1 | 2>(1);
const setupLoading = ref(false);
const enableLoading = ref(false);
const setupError = ref('');
const setupLocked = ref(false);
const setupForm = reactive({
  currentPassword: '',
  confirmCode: '',
});
const pendingSetup = ref<TotpSetup | null>(null);
const qrDataUrl = ref('');
const remainingSeconds = ref(0);
let countdownTimer: ReturnType<typeof setInterval> | null = null;

// ==================== 重置恢复码弹窗 ====================
const resetCodesDialogVisible = ref(false);
const resetCodesLoading = ref(false);
const resetCodesError = ref('');
const resetCodesLocked = ref(false);
const resetCodesForm = reactive({
  currentPassword: '',
  currentCode: '',
});

// ==================== 更换验证器弹窗 ====================
const rebindDialogVisible = ref(false);
const rebindStep = ref<1 | 2>(1);
const rebindLoading = ref(false);
const rebindConfirmLoading = ref(false);
const rebindError = ref('');
const rebindLocked = ref(false);
const rebindForm = reactive({
  currentPassword: '',
  currentCode: '',
  newCode: '',
});
const rebindSetup = ref<TotpSetup | null>(null);
const rebindQrDataUrl = ref('');
const rebindRemainingSeconds = ref(0);
let rebindCountdownTimer: ReturnType<typeof setInterval> | null = null;

// ==================== 关闭 2FA 弹窗 ====================
const disableDialogVisible = ref(false);
const disableLoading = ref(false);
const disableError = ref('');
const disableLocked = ref(false);
const disableForm = reactive({
  currentPassword: '',
  code: '',
  confirmed: false,
});

// ==================== 一次性恢复码弹窗 ====================
const recoveryModalVisible = ref(false);
const recoveryModalTitle = ref('请妥善保存一次性恢复码');
const recoveryModalSubtitle = ref('');
const recoveryCodes = ref<string[]>([]);
const recoverySavedChecked = ref(false);
const recoveryCopied = ref(false);
const recoveryDownloaded = ref(false);

const isEnabled = computed(() => Boolean(status.value.enabled));
const remainingRecoveryCount = computed(() => status.value.remainingRecoveryCodes ?? 0);
const isLowRecoveryCodes = computed(() => isEnabled.value && remainingRecoveryCount.value <= 2);

const formattedSetupCountdown = computed(() => formatCountdown(remainingSeconds.value));
const formattedRebindCountdown = computed(() => formatCountdown(rebindRemainingSeconds.value));

function formatCountdown(totalSeconds: number): string {
  const safe = Math.max(0, totalSeconds);
  const mins = Math.floor(safe / 60);
  const secs = safe % 60;
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}

function formatSecretDisplay(secret?: string): string {
  if (!secret) return '-';
  return secret.replace(/(.{4})/g, '$1 ').trim();
}

function normalizeSixDigits(raw: string): string {
  return raw.replace(/\D/g, '').slice(0, 6);
}

function normalizeTotpOrRecoveryInput(raw: string): string {
  return raw.toUpperCase().replace(/[^A-Z0-9-]/g, '').slice(0, 12);
}

function stopSetupCountdown(): void {
  if (countdownTimer !== null) {
    clearInterval(countdownTimer);
    countdownTimer = null;
  }
}

function startSetupCountdown(seconds: number): void {
  stopSetupCountdown();
  remainingSeconds.value = Math.max(0, seconds);
  if (remainingSeconds.value <= 0) return;
  countdownTimer = setInterval(() => {
    if (remainingSeconds.value > 0) {
      remainingSeconds.value -= 1;
    } else {
      stopSetupCountdown();
    }
  }, 1000);
}

function stopRebindCountdown(): void {
  if (rebindCountdownTimer !== null) {
    clearInterval(rebindCountdownTimer);
    rebindCountdownTimer = null;
  }
}

function startRebindCountdown(seconds: number): void {
  stopRebindCountdown();
  rebindRemainingSeconds.value = Math.max(0, seconds);
  if (rebindRemainingSeconds.value <= 0) return;
  rebindCountdownTimer = setInterval(() => {
    if (rebindRemainingSeconds.value > 0) {
      rebindRemainingSeconds.value -= 1;
    } else {
      stopRebindCountdown();
    }
  }, 1000);
}

async function generateLocalQrCode(otpauthUri: string): Promise<string> {
  return QRCode.toDataURL(otpauthUri, {
    width: 224,
    margin: 2,
    errorCorrectionLevel: 'M',
    color: {
      dark: '#1c1917',
      light: '#ffffff',
    },
  });
}

async function loadStatus(): Promise<void> {
  loading.value = true;
  try {
    status.value = await getAdminTotpStatus();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '获取两步验证状态失败'));
  } finally {
    loading.value = false;
  }
}

async function syncAdminAndStatus(): Promise<void> {
  await Promise.all([loadStatus(), refreshAdminProfile()]);
}

function openRecoveryCodesModal(codes: string[], title: string, subtitle: string): void {
  recoveryCodes.value = [...codes];
  recoveryModalTitle.value = title;
  recoveryModalSubtitle.value = subtitle;
  recoverySavedChecked.value = false;
  recoveryCopied.value = false;
  recoveryDownloaded.value = false;
  recoveryModalVisible.value = true;
}

function closeRecoveryCodesModal(): void {
  if (!recoverySavedChecked.value) {
    ElMessage.warning('请先勾选确认您已妥善保存这 8 个恢复码');
    return;
  }
  recoveryModalVisible.value = false;
  recoveryCodes.value = [];
  recoverySavedChecked.value = false;
}

async function handleCopySecret(secret?: string): Promise<void> {
  if (!secret) return;
  const ok = await copyToClipboard(secret);
  if (ok) {
    ElMessage.success('Base32 手动密钥已复制到剪贴板');
  } else {
    ElMessage.error('复制失败，请手动选中复制');
  }
}

async function handleCopyAllRecoveryCodes(): Promise<void> {
  if (!recoveryCodes.value.length) return;
  const text = recoveryCodes.value.join('\n');
  const ok = await copyToClipboard(text);
  if (ok) {
    recoveryCopied.value = true;
    ElMessage.success('已复制全部 8 个一次性恢复码');
  } else {
    ElMessage.error('复制失败，请尝试下载 .txt 备份');
  }
}

function handleDownloadRecoveryCodes(): void {
  if (!recoveryCodes.value.length) return;
  const username = authState.admin?.username ?? 'admin';
  const nowStr = formatShanghaiTime(new Date().toISOString());
  const dateTag = new Date().toISOString().slice(0, 10).replace(/-/g, '');
  const lines = [
    '麻油夜宵AI小铺 · 管理后台两步验证（2FA）一次性恢复码',
    `管理员账号：${username}`,
    `生成时间：${nowStr} (UTC+8)`,
    '',
    '重要提示：',
    '1. 以下 8 个恢复码仅在生成时展示一次，每个恢复码仅可使用一次。',
    '2. 请妥善离线保管（如密码管理器或打印存放），切勿泄露给他人。',
    '',
    '恢复码列表：',
    ...recoveryCodes.value.map((code, idx) => `${idx + 1}. ${code}`),
    '',
  ];
  const blob = new Blob([lines.join('\n')], { type: 'text/plain;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = `admin-2fa-recovery-codes-${username}-${dateTag}.txt`;
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  URL.revokeObjectURL(url);
  recoveryDownloaded.value = true;
  ElMessage.success('已开始下载恢复码 .txt 备份文件');
}

// ==================== 开启绑定逻辑 ====================
async function handleStartSetup(): Promise<void> {
  if (!setupForm.currentPassword) {
    setupError.value = '请输入当前管理员登录密码';
    setupLocked.value = false;
    return;
  }
  setupLoading.value = true;
  setupError.value = '';
  setupLocked.value = false;
  try {
    const res = await setupAdminTotp({ currentPassword: setupForm.currentPassword });
    if (!res.otpauthUri) {
      throw new Error('服务端未返回有效的 otpauthUri');
    }
    qrDataUrl.value = await generateLocalQrCode(res.otpauthUri);
    pendingSetup.value = res;
    setupForm.currentPassword = '';
    setupForm.confirmCode = '';
    setupStep.value = 2;
    startSetupCountdown(res.expiresInSeconds ?? 600);
    await loadStatus();
  } catch (err) {
    if (err instanceof ApiError && err.code === 20004) {
      setupLocked.value = true;
    }
    setupError.value = getErrorMessage(err, '初始化两步验证失败，请检查当前密码');
  } finally {
    setupLoading.value = false;
  }
}

function handleCancelSetup(): void {
  stopSetupCountdown();
  setupStep.value = 1;
  pendingSetup.value = null;
  qrDataUrl.value = '';
  setupForm.currentPassword = '';
  setupForm.confirmCode = '';
  setupError.value = '';
  setupLocked.value = false;
}

async function handleConfirmEnable(): Promise<void> {
  const code = normalizeSixDigits(setupForm.confirmCode);
  setupForm.confirmCode = code;
  if (code.length !== 6) {
    setupError.value = '请输入验证器 App 生成的 6 位数字动态码';
    setupLocked.value = false;
    return;
  }
  enableLoading.value = true;
  setupError.value = '';
  setupLocked.value = false;
  try {
    const res = await enableAdminTotp({ code });
    stopSetupCountdown();
    pendingSetup.value = null;
    qrDataUrl.value = '';
    setupStep.value = 1;
    setupForm.confirmCode = '';
    if (res.admin) {
      authState.admin = res.admin;
    }
    await syncAdminAndStatus();
    const revoked = res.revokedOtherSessions ?? 0;
    const subtitle =
      revoked > 0
        ? `两步验证已开启，已自动下线其他 ${revoked} 台设备的历史会话。`
        : '两步验证已开启，后续登录管理后台均需进行二次验证。';
    ElMessage.success('谷歌验证器（TOTP 2FA）已成功启用');
    openRecoveryCodesModal(res.recoveryCodes ?? [], '两步验证已启用 · 保存一次性恢复码', subtitle);
  } catch (err) {
    if (err instanceof ApiError && err.code === 20004) {
      setupLocked.value = true;
    }
    setupError.value = getErrorMessage(err, '动态码校验失败，请确认设备时间同步后重试');
  } finally {
    enableLoading.value = false;
  }
}

// ==================== 重置恢复码逻辑 ====================
function openResetCodesDialog(): void {
  resetCodesForm.currentPassword = '';
  resetCodesForm.currentCode = '';
  resetCodesError.value = '';
  resetCodesLocked.value = false;
  resetCodesDialogVisible.value = true;
}

async function handleResetRecoveryCodes(): Promise<void> {
  const code = normalizeSixDigits(resetCodesForm.currentCode);
  resetCodesForm.currentCode = code;
  if (!resetCodesForm.currentPassword) {
    resetCodesError.value = '请输入当前登录密码';
    resetCodesLocked.value = false;
    return;
  }
  if (code.length !== 6) {
    resetCodesError.value = '请输入当前验证器的 6 位数字动态码（不支持使用恢复码重置）';
    resetCodesLocked.value = false;
    return;
  }
  resetCodesLoading.value = true;
  resetCodesError.value = '';
  resetCodesLocked.value = false;
  try {
    const codes = await resetAdminRecoveryCodes({
      currentPassword: resetCodesForm.currentPassword,
      currentCode: code,
    });
    resetCodesDialogVisible.value = false;
    resetCodesForm.currentPassword = '';
    resetCodesForm.currentCode = '';
    await syncAdminAndStatus();
    ElMessage.success('已作废旧恢复码并生成 8 个新恢复码');
    openRecoveryCodesModal(
      codes,
      '新一次性恢复码已生成',
      '原有恢复码已全部作废，请立即备份以下 8 个新恢复码。',
    );
  } catch (err) {
    if (err instanceof ApiError && err.code === 20004) {
      resetCodesLocked.value = true;
    }
    resetCodesError.value = getErrorMessage(err, '重置恢复码失败，请核对密码与 6 位动态码');
  } finally {
    resetCodesLoading.value = false;
  }
}

// ==================== 更换验证器逻辑 ====================
function openRebindDialog(): void {
  stopRebindCountdown();
  rebindStep.value = 1;
  rebindForm.currentPassword = '';
  rebindForm.currentCode = '';
  rebindForm.newCode = '';
  rebindSetup.value = null;
  rebindQrDataUrl.value = '';
  rebindError.value = '';
  rebindLocked.value = false;
  rebindDialogVisible.value = true;
}

function handleCloseRebindDialog(): void {
  stopRebindCountdown();
  rebindDialogVisible.value = false;
  rebindSetup.value = null;
  rebindQrDataUrl.value = '';
  rebindForm.currentPassword = '';
  rebindForm.currentCode = '';
  rebindForm.newCode = '';
  rebindError.value = '';
  rebindLocked.value = false;
}

async function handleStartRebind(): Promise<void> {
  const currentCode = normalizeTotpOrRecoveryInput(rebindForm.currentCode);
  rebindForm.currentCode = currentCode;
  if (!rebindForm.currentPassword || !currentCode) {
    rebindError.value = '请输入当前密码以及当前 6 位动态码或恢复码';
    rebindLocked.value = false;
    return;
  }
  rebindLoading.value = true;
  rebindError.value = '';
  rebindLocked.value = false;
  try {
    const res = await resetAdminTotp({
      currentPassword: rebindForm.currentPassword,
      currentCode,
    });
    if (!res.otpauthUri) {
      throw new Error('服务端未返回新的 otpauthUri');
    }
    rebindQrDataUrl.value = await generateLocalQrCode(res.otpauthUri);
    rebindSetup.value = res;
    rebindForm.currentPassword = '';
    rebindForm.currentCode = '';
    rebindForm.newCode = '';
    rebindStep.value = 2;
    startRebindCountdown(res.expiresInSeconds ?? 600);
    await loadStatus();
  } catch (err) {
    if (err instanceof ApiError && err.code === 20004) {
      rebindLocked.value = true;
    }
    rebindError.value = getErrorMessage(err, '身份核验失败，请检查当前密码与验证码');
  } finally {
    rebindLoading.value = false;
  }
}

async function handleConfirmRebind(): Promise<void> {
  const code = normalizeSixDigits(rebindForm.newCode);
  rebindForm.newCode = code;
  if (code.length !== 6) {
    rebindError.value = '请输入新验证器生成的 6 位数字动态码';
    rebindLocked.value = false;
    return;
  }
  rebindConfirmLoading.value = true;
  rebindError.value = '';
  rebindLocked.value = false;
  try {
    const res = await enableAdminTotp({ code });
    handleCloseRebindDialog();
    if (res.admin) {
      authState.admin = res.admin;
    }
    await syncAdminAndStatus();
    const revoked = res.revokedOtherSessions ?? 0;
    const subtitle =
      revoked > 0
        ? `验证器已更换生效，已吊销其他 ${revoked} 个设备会话并作废旧恢复码。`
        : '新验证器已绑定生效，原密钥与旧恢复码已全部作废。';
    ElMessage.success('验证器更换成功');
    openRecoveryCodesModal(res.recoveryCodes ?? [], '验证器已更换 · 保存新恢复码', subtitle);
  } catch (err) {
    if (err instanceof ApiError && err.code === 20004) {
      rebindLocked.value = true;
    }
    rebindError.value = getErrorMessage(err, '新动态码校验失败，请重试');
  } finally {
    rebindConfirmLoading.value = false;
  }
}

// ==================== 关闭 2FA 逻辑 ====================
function openDisableDialog(): void {
  disableForm.currentPassword = '';
  disableForm.code = '';
  disableForm.confirmed = false;
  disableError.value = '';
  disableLocked.value = false;
  disableDialogVisible.value = true;
}

async function handleDisableTotp(): Promise<void> {
  const code = normalizeTotpOrRecoveryInput(disableForm.code);
  disableForm.code = code;
  if (!disableForm.confirmed) {
    disableError.value = '请先勾选确认关闭两步验证的安全风险';
    disableLocked.value = false;
    return;
  }
  if (!disableForm.currentPassword || !code) {
    disableError.value = '请输入当前密码以及 6 位动态码或一次性恢复码';
    disableLocked.value = false;
    return;
  }
  disableLoading.value = true;
  disableError.value = '';
  disableLocked.value = false;
  try {
    await disableAdminTotp({
      currentPassword: disableForm.currentPassword,
      code,
    });
    disableDialogVisible.value = false;
    disableForm.currentPassword = '';
    disableForm.code = '';
    disableForm.confirmed = false;
    await syncAdminAndStatus();
    ElMessage.success('已关闭两步验证，所有旧恢复码已清空');
  } catch (err) {
    if (err instanceof ApiError && err.code === 20004) {
      disableLocked.value = true;
    }
    disableError.value = getErrorMessage(err, '关闭两步验证失败，请核对密码与验证码');
  } finally {
    disableLoading.value = false;
  }
}

onMounted(() => {
  void loadStatus();
});

onBeforeUnmount(() => {
  stopSetupCountdown();
  stopRebindCountdown();
});
</script>

<template>
  <div class="page-stack security-page">
    <!-- 状态总览卡片 -->
    <el-card v-loading="loading" shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <div class="title-with-badge">
            <span class="card-title">谷歌验证器（TOTP 两步验证）</span>
            <el-tag :type="isEnabled ? 'success' : 'warning'" effect="light" round>
              {{ isEnabled ? '已启用保护' : '未启用' }}
            </el-tag>
          </div>
          <el-button size="small" :loading="loading" @click="loadStatus">刷新状态</el-button>
        </div>
      </template>

      <div class="status-overview-grid">
        <div class="status-metric-box">
          <div class="metric-label">当前管理员账号</div>
          <div class="metric-value">{{ authState.admin?.username ?? '-' }}</div>
          <div class="metric-sub">支持 Google Authenticator / 1Password / Authy 等 TOTP 应用</div>
        </div>

        <div class="status-metric-box">
          <div class="metric-label">绑定时间</div>
          <div class="metric-value mono-text">
            {{ isEnabled ? formatShanghaiTime(status.boundAt) : '尚未绑定' }}
          </div>
          <div class="metric-sub">
            {{ isEnabled ? '登录需通过账号密码 + 6 位动态码双重校验' : '建议尽快开启以防止后台账号被盗用' }}
          </div>
        </div>

        <div class="status-metric-box" :class="{ 'is-warning-box': isLowRecoveryCodes }">
          <div class="metric-label">剩余一次性恢复码</div>
          <div class="metric-value mono-text">
            <template v-if="isEnabled">
              <span :class="{ 'low-count-text': isLowRecoveryCodes }">
                {{ remainingRecoveryCount }}
              </span>
              <span class="metric-unit">/ 8 个</span>
            </template>
            <template v-else>-</template>
          </div>
          <div class="metric-sub">
            {{
              isLowRecoveryCodes
                ? '剩余恢复码不足 3 个，请尽快重新生成并妥善备份'
                : '当手机丢失或无法获取动态码时可用于紧急登录'
            }}
          </div>
        </div>
      </div>

      <div v-if="isLowRecoveryCodes" class="low-recovery-banner">
        <div>
          <div class="low-recovery-title">恢复码余额预警（仅剩 {{ remainingRecoveryCount }} 个）</div>
          <div class="low-recovery-desc">
            建议立即重置恢复码并下载离线备份，避免验证器设备丢失后无法找回后台访问权限。
          </div>
        </div>
        <el-button type="warning" size="small" @click="openResetCodesDialog">
          立即重置恢复码
        </el-button>
      </div>

      <el-alert
        v-if="status.pendingSetupActive && setupStep === 1 && !rebindDialogVisible"
        type="info"
        show-icon
        :closable="false"
        style="margin-top: 14px"
        title="检测到存在未完成的待确认密钥"
        description="您此前发起过一次未确认的验证器绑定或换绑流程（10 分钟内有效）。重新发起流程将自动生成新密钥并覆盖旧的待确认状态。"
      />
    </el-card>

    <!-- 未启用：开启绑定向导 -->
    <el-card v-if="!isEnabled" shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <span class="card-title">开启两步验证（2FA）</span>
          <span class="muted-text">纯本地生成二维码 · 密钥绝不经由第三方服务</span>
        </div>
      </template>

      <div class="wizard-steps">
        <div class="wizard-step" :class="{ 'is-active': setupStep === 1, 'is-done': setupStep === 2 }">
          <span class="step-num">1</span>
          <span>验证当前密码</span>
        </div>
        <div class="wizard-step-line" />
        <div class="wizard-step" :class="{ 'is-active': setupStep === 2 }">
          <span class="step-num">2</span>
          <span>扫码并确认 6 位动态码</span>
        </div>
        <div class="wizard-step-line" />
        <div class="wizard-step">
          <span class="step-num">3</span>
          <span>备份 8 个一次性恢复码</span>
        </div>
      </div>

      <el-alert
        v-if="setupError"
        :title="setupLocked ? '触发安全锁定（20004）' : '操作提示'"
        :description="setupError"
        :type="setupLocked ? 'error' : 'warning'"
        show-icon
        :closable="false"
        style="margin-bottom: 16px"
      />

      <!-- Step 1 -->
      <div v-if="setupStep === 1" class="setup-step-body">
        <p class="step-lead">
          开启谷歌验证器前，请先验证当前管理员登录密码。开启成功后，除本设备外的其他在线会话将被自动下线。
        </p>
        <el-form label-position="top" class="narrow-form" @submit.prevent="handleStartSetup">
          <el-form-item label="当前管理员密码" required>
            <el-input
              v-model="setupForm.currentPassword"
              type="password"
              show-password
              autocomplete="current-password"
              placeholder="请输入当前登录密码"
              size="large"
            />
          </el-form-item>
          <el-button
            type="primary"
            size="large"
            native-type="submit"
            :loading="setupLoading"
          >
            验证密码并生成绑定二维码
          </el-button>
        </el-form>
      </div>

      <!-- Step 2 -->
      <div v-else class="setup-bind-grid">
        <div class="qr-panel">
          <div class="qr-frame">
            <img
              v-if="qrDataUrl"
              :src="qrDataUrl"
              alt="TOTP 二维码（本地生成）"
              class="qr-image"
            />
          </div>
          <div class="qr-meta">
            <span class="qr-local-tag">本地离线渲染</span>
            <span class="mono-text" :class="{ 'expired-text': remainingSeconds === 0 }">
              {{ remainingSeconds > 0 ? `有效期剩余 ${formattedSetupCountdown}` : '二维码已过期，请重新生成' }}
            </span>
          </div>
          <div class="qr-account-info muted-text">
            <div>发行方：{{ pendingSetup?.issuer || '-' }}</div>
            <div>账号标识：{{ pendingSetup?.accountName || '-' }}</div>
          </div>
        </div>

        <div class="bind-right-panel">
          <div class="bind-block">
            <div class="bind-block-title">1. 使用身份验证器 App 扫描左侧二维码</div>
            <p class="bind-block-desc">
              若无法扫码，可在验证器中选择「手动输入设置密钥」，填入下方 Base32 密钥（基于时间 TOTP，30 秒刷新）：
            </p>
            <div class="secret-copy-box">
              <code class="secret-code mono-text">{{ formatSecretDisplay(pendingSetup?.secret) }}</code>
              <el-button size="small" @click="handleCopySecret(pendingSetup?.secret)">
                一键复制密钥
              </el-button>
            </div>
          </div>

          <div class="bind-block">
            <div class="bind-block-title">2. 输入验证器显示的 6 位动态码确认开启</div>
            <el-form label-position="top" @submit.prevent="handleConfirmEnable">
              <el-form-item label="6 位 TOTP 动态码" required>
                <el-input
                  :model-value="setupForm.confirmCode"
                  placeholder="请输入 6 位数字验证码"
                  maxlength="6"
                  inputmode="numeric"
                  size="large"
                  class="code-input-mono"
                  @update:model-value="(val: string) => (setupForm.confirmCode = normalizeSixDigits(val))"
                />
              </el-form-item>
              <div class="action-row">
                <el-button
                  type="primary"
                  size="large"
                  native-type="submit"
                  :loading="enableLoading"
                  :disabled="remainingSeconds === 0"
                >
                  确认开启两步验证
                </el-button>
                <el-button size="large" @click="handleCancelSetup">取消并返回</el-button>
              </div>
            </el-form>
          </div>
        </div>
      </div>
    </el-card>

    <!-- 已启用：安全管理操作区 -->
    <template v-else>
      <div class="ops-cards-grid">
        <el-card shadow="never" class="section-card op-card">
          <div class="op-card-head">
            <div class="op-card-title">重置一次性恢复码</div>
            <el-tag size="small" :type="isLowRecoveryCodes ? 'danger' : 'info'" effect="plain">
              剩余 {{ remainingRecoveryCount }} 个
            </el-tag>
          </div>
          <p class="op-card-desc">
            作废当前全部未使用的恢复码，并重新生成 8 个新的一次性恢复码。需验证当前密码与 6 位 TOTP 动态码。
          </p>
          <el-button type="primary" plain @click="openResetCodesDialog">
            重置恢复码
          </el-button>
        </el-card>

        <el-card shadow="never" class="section-card op-card">
          <div class="op-card-head">
            <div class="op-card-title">更换身份验证器</div>
            <el-tag size="small" type="warning" effect="plain">换绑设备</el-tag>
          </div>
          <p class="op-card-desc">
            更换手机或迁移验证器 App 时使用。需校验当前密码与旧动态码/恢复码，扫码确认后旧密钥与旧恢复码立即作废。
          </p>
          <el-button type="primary" @click="openRebindDialog">
            开始更换验证器
          </el-button>
        </el-card>
      </div>

      <el-card shadow="never" class="section-card danger-zone-card">
        <template #header>
          <div class="card-toolbar">
            <span class="card-title danger-title">危险操作区 · 关闭两步验证</span>
            <el-tag type="danger" effect="plain" size="small">降低账号安全等级</el-tag>
          </div>
        </template>
        <div class="high-risk-banner" style="margin-bottom: 14px">
          <div class="high-risk-banner-title">关闭两步验证后，后台登录将仅校验账号与密码</div>
          <div style="font-size: 13px">
            关闭操作会立即清除已绑定的 TOTP 密钥并销毁全部剩余恢复码。仅在确需停用或排查异常时执行。
          </div>
        </div>
        <el-button type="danger" plain @click="openDisableDialog">
          关闭两步验证（2FA）
        </el-button>
      </el-card>
    </template>

    <!-- 弹窗 1：重置恢复码 -->
    <el-dialog
      v-model="resetCodesDialogVisible"
      title="重置一次性恢复码"
      width="460px"
      destroy-on-close
    >
      <el-alert
        v-if="resetCodesError"
        :title="resetCodesLocked ? '触发安全锁定（20004）' : '校验失败'"
        :description="resetCodesError"
        :type="resetCodesLocked ? 'error' : 'warning'"
        show-icon
        :closable="false"
        style="margin-bottom: 14px"
      />
      <p class="dialog-lead">
        重置后，原有的 {{ remainingRecoveryCount }} 个未使用恢复码将立即失效，并签发全新的 8 个恢复码。
      </p>
      <el-form label-position="top" @submit.prevent="handleResetRecoveryCodes">
        <el-form-item label="当前管理员密码" required>
          <el-input
            v-model="resetCodesForm.currentPassword"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="请输入当前登录密码"
          />
        </el-form-item>
        <el-form-item label="当前 6 位 TOTP 动态码" required>
          <el-input
            :model-value="resetCodesForm.currentCode"
            maxlength="6"
            inputmode="numeric"
            placeholder="请输入验证器中的 6 位数字"
            class="code-input-mono"
            @update:model-value="(val: string) => (resetCodesForm.currentCode = normalizeSixDigits(val))"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resetCodesDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="resetCodesLoading" @click="handleResetRecoveryCodes">
          确认重置并生成新码
        </el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 2：更换验证器（两步） -->
    <el-dialog
      v-model="rebindDialogVisible"
      title="更换身份验证器"
      :width="rebindStep === 2 ? '680px' : '480px'"
      :before-close="() => handleCloseRebindDialog()"
      destroy-on-close
    >
      <el-alert
        v-if="rebindError"
        :title="rebindLocked ? '触发安全锁定（20004）' : '校验失败'"
        :description="rebindError"
        :type="rebindLocked ? 'error' : 'warning'"
        show-icon
        :closable="false"
        style="margin-bottom: 14px"
      />

      <div v-if="rebindStep === 1">
        <p class="dialog-lead">
          第 1 步（共 2 步）：先核验当前密码与现有验证器的 6 位动态码（或未使用的恢复码 <code class="mono-text">XXXX-XXXX</code>）。
        </p>
        <el-form label-position="top" @submit.prevent="handleStartRebind">
          <el-form-item label="当前管理员密码" required>
            <el-input
              v-model="rebindForm.currentPassword"
              type="password"
              show-password
              autocomplete="current-password"
              placeholder="请输入当前登录密码"
            />
          </el-form-item>
          <el-form-item label="当前 6 位动态码或一次性恢复码" required>
            <el-input
              :model-value="rebindForm.currentCode"
              placeholder="如 123456 或 XXXX-XXXX"
              class="code-input-mono"
              @update:model-value="(val: string) => (rebindForm.currentCode = normalizeTotpOrRecoveryInput(val))"
            />
          </el-form-item>
        </el-form>
      </div>

      <div v-else class="setup-bind-grid is-compact">
        <div class="qr-panel">
          <div class="qr-frame">
            <img
              v-if="rebindQrDataUrl"
              :src="rebindQrDataUrl"
              alt="新 TOTP 二维码（本地生成）"
              class="qr-image"
            />
          </div>
          <div class="qr-meta">
            <span class="qr-local-tag">本地离线渲染</span>
            <span class="mono-text" :class="{ 'expired-text': rebindRemainingSeconds === 0 }">
              {{ rebindRemainingSeconds > 0 ? `剩余 ${formattedRebindCountdown}` : '已过期，请关闭重试' }}
            </span>
          </div>
        </div>

        <div class="bind-right-panel">
          <div class="bind-block">
            <div class="bind-block-title">新验证器 Base32 手动密钥</div>
            <div class="secret-copy-box">
              <code class="secret-code mono-text">{{ formatSecretDisplay(rebindSetup?.secret) }}</code>
              <el-button size="small" @click="handleCopySecret(rebindSetup?.secret)">复制</el-button>
            </div>
          </div>

          <div class="bind-block">
            <div class="bind-block-title">输入新验证器生成的 6 位动态码</div>
            <el-input
              :model-value="rebindForm.newCode"
              maxlength="6"
              inputmode="numeric"
              placeholder="6 位数字动态码"
              size="large"
              class="code-input-mono"
              @update:model-value="(val: string) => (rebindForm.newCode = normalizeSixDigits(val))"
              @keyup.enter="handleConfirmRebind"
            />
          </div>
        </div>
      </div>

      <template #footer>
        <el-button @click="handleCloseRebindDialog">取消</el-button>
        <el-button
          v-if="rebindStep === 1"
          type="primary"
          :loading="rebindLoading"
          @click="handleStartRebind"
        >
          下一步：生成新二维码
        </el-button>
        <el-button
          v-else
          type="primary"
          :loading="rebindConfirmLoading"
          :disabled="rebindRemainingSeconds === 0"
          @click="handleConfirmRebind"
        >
          确认完成换绑
        </el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 3：关闭 2FA（危险确认） -->
    <el-dialog
      v-model="disableDialogVisible"
      title="确认关闭两步验证（2FA）"
      width="480px"
      destroy-on-close
    >
      <div class="high-risk-banner" style="margin-bottom: 14px">
        <div class="high-risk-banner-title">高危操作确认</div>
        <div style="font-size: 12px">
          关闭后系统将清除 TOTP 密钥与所有恢复码，后台登录将失去二次验证保护。
        </div>
      </div>

      <el-alert
        v-if="disableError"
        :title="disableLocked ? '触发安全锁定（20004）' : '操作失败'"
        :description="disableError"
        :type="disableLocked ? 'error' : 'warning'"
        show-icon
        :closable="false"
        style="margin-bottom: 14px"
      />

      <el-form label-position="top" @submit.prevent="handleDisableTotp">
        <el-form-item label="当前管理员密码" required>
          <el-input
            v-model="disableForm.currentPassword"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="请输入当前登录密码"
          />
        </el-form-item>
        <el-form-item label="当前 6 位动态码或一次性恢复码" required>
          <el-input
            :model-value="disableForm.code"
            placeholder="如 123456 或 XXXX-XXXX"
            class="code-input-mono"
            @update:model-value="(val: string) => (disableForm.code = normalizeTotpOrRecoveryInput(val))"
          />
        </el-form-item>
        <el-checkbox v-model="disableForm.confirmed">
          我已知晓关闭两步验证会降低管理员账号安全性，确认继续关闭
        </el-checkbox>
      </el-form>

      <template #footer>
        <el-button @click="disableDialogVisible = false">取消</el-button>
        <el-button
          type="danger"
          :loading="disableLoading"
          :disabled="!disableForm.confirmed"
          @click="handleDisableTotp"
        >
          确认关闭两步验证
        </el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 4：一次性恢复码强提醒弹窗 -->
    <el-dialog
      v-model="recoveryModalVisible"
      :title="recoveryModalTitle"
      width="540px"
      :close-on-click-modal="false"
      :close-on-press-escape="false"
      :show-close="false"
    >
      <div class="high-risk-banner" style="margin-bottom: 14px">
        <div class="high-risk-banner-title">仅展示一次！关闭窗口后将无法再次查看</div>
        <div style="font-size: 12px">
          {{ recoveryModalSubtitle || '请立即复制或下载以下 8 个一次性恢复码并离线保存，每个恢复码仅可使用一次。' }}
        </div>
      </div>

      <div class="recovery-grid">
        <div v-for="(code, idx) in recoveryCodes" :key="code" class="recovery-code-item">
          <span class="recovery-idx">{{ idx + 1 }}</span>
          <code class="recovery-code mono-text">{{ code }}</code>
        </div>
      </div>

      <div class="recovery-actions">
        <el-button type="primary" plain @click="handleCopyAllRecoveryCodes">
          {{ recoveryCopied ? '已复制全部（可再次复制）' : '一键复制全部' }}
        </el-button>
        <el-button @click="handleDownloadRecoveryCodes">
          {{ recoveryDownloaded ? '已下载 .txt（可再次下载）' : '下载 .txt 备份' }}
        </el-button>
      </div>

      <div class="recovery-confirm-row">
        <el-checkbox v-model="recoverySavedChecked">
          我已妥善保存这 8 个一次性恢复码，并知晓关闭后无法再次查看
        </el-checkbox>
      </div>

      <template #footer>
        <el-button
          type="primary"
          :disabled="!recoverySavedChecked"
          @click="closeRecoveryCodesModal"
        >
          完成并关闭
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.security-page {
  max-width: 980px;
}

.title-with-badge {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.status-overview-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}

.status-metric-box {
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  padding: 14px 16px;
}

.status-metric-box.is-warning-box {
  background: #fffbeb;
  border-color: #fcd34d;
}

.metric-label {
  font-size: 12px;
  color: var(--admin-text-muted);
  margin-bottom: 6px;
}

.metric-value {
  font-size: 18px;
  font-weight: 700;
  color: var(--admin-text-primary);
  line-height: 1.3;
}

.metric-unit {
  font-size: 12px;
  font-weight: 500;
  color: var(--admin-text-muted);
  margin-left: 4px;
}

.low-count-text {
  color: #dc2626;
}

.metric-sub {
  margin-top: 6px;
  font-size: 12px;
  color: var(--admin-text-secondary);
  line-height: 1.45;
}

.low-recovery-banner {
  margin-top: 14px;
  padding: 12px 16px;
  border-radius: 10px;
  background: #fffbeb;
  border: 1px solid #f59e0b;
  border-left: 4px solid #d97706;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.low-recovery-title {
  font-size: 13px;
  font-weight: 700;
  color: #92400e;
}

.low-recovery-desc {
  margin-top: 3px;
  font-size: 12px;
  color: #78350f;
}

.wizard-steps {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 20px;
  padding: 12px 16px;
  border-radius: 10px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
  flex-wrap: wrap;
}

.wizard-step {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--admin-text-muted);
  font-weight: 500;
}

.wizard-step.is-active {
  color: var(--admin-text-primary);
  font-weight: 700;
}

.wizard-step.is-done {
  color: #15803d;
}

.step-num {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  border: 1px solid var(--admin-border-strong);
  background: var(--admin-bg-surface);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 700;
}

.wizard-step.is-active .step-num {
  background: var(--admin-accent);
  border-color: var(--admin-accent);
  color: #ffffff;
}

.wizard-step.is-done .step-num {
  background: #15803d;
  border-color: #15803d;
  color: #ffffff;
}

.wizard-step-line {
  flex: 1;
  min-width: 24px;
  height: 1px;
  background: var(--admin-border-strong);
}

.step-lead,
.dialog-lead {
  margin: 0 0 14px;
  font-size: 13px;
  color: var(--admin-text-secondary);
  line-height: 1.6;
}

.narrow-form {
  max-width: 400px;
}

.setup-bind-grid {
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
  gap: 24px;
  align-items: start;
}

.setup-bind-grid.is-compact {
  grid-template-columns: 236px minmax(0, 1fr);
  gap: 18px;
}

.qr-panel {
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  padding: 16px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.qr-frame {
  background: #ffffff;
  padding: 10px;
  border-radius: 10px;
  border: 1px solid var(--admin-border);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.qr-image {
  display: block;
  width: 204px;
  height: 204px;
}

.qr-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: center;
}

.qr-local-tag {
  font-size: 11px;
  font-weight: 600;
  color: #15803d;
  background: #dcfce7;
  padding: 2px 8px;
  border-radius: 999px;
}

.expired-text {
  color: #dc2626;
  font-weight: 600;
}

.qr-account-info {
  width: 100%;
  text-align: center;
  line-height: 1.5;
  word-break: break-all;
}

.bind-right-panel {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.bind-block-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--admin-text-primary);
  margin-bottom: 6px;
}

.bind-block-desc {
  margin: 0 0 10px;
  font-size: 12px;
  color: var(--admin-text-secondary);
  line-height: 1.55;
}

.secret-copy-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border-strong);
  flex-wrap: wrap;
}

.secret-code {
  font-size: 13px;
  font-weight: 700;
  color: var(--admin-text-primary);
  letter-spacing: 0.06em;
  word-break: break-all;
}

.code-input-mono :deep(input) {
  font-family: 'Cascadia Mono', ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  letter-spacing: 0.14em;
  font-weight: 700;
}

.action-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}

.ops-cards-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.op-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.op-card-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.op-card-desc {
  margin: 0 0 16px;
  font-size: 13px;
  color: var(--admin-text-secondary);
  line-height: 1.6;
}

.danger-zone-card {
  border-color: #fecaca !important;
}

.danger-title {
  color: #b91c1c;
}

.recovery-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 16px;
}

.recovery-code-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 9px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border-strong);
}

.recovery-idx {
  width: 20px;
  height: 20px;
  border-radius: 999px;
  background: var(--admin-accent-soft);
  color: var(--admin-accent-dark);
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.recovery-code {
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 0.08em;
  color: var(--admin-text-primary);
}

.recovery-actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.recovery-confirm-row {
  padding: 10px 12px;
  border-radius: 8px;
  background: #faf6ef;
  border: 1px solid var(--admin-accent-border);
}

@media (max-width: 820px) {
  .status-overview-grid,
  .ops-cards-grid,
  .setup-bind-grid,
  .setup-bind-grid.is-compact {
    grid-template-columns: 1fr;
  }

  .recovery-grid {
    grid-template-columns: 1fr;
  }
}
</style>
