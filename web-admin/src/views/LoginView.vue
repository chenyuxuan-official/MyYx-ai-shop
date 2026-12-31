<script setup lang="ts">
import { nextTick, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { loginAdmin, verifyAdminTotp } from '../api/admin';
import { ApiError, getErrorMessage } from '../api/client';
import { currentRoute, navigateTo } from '../router';
import { authState, setAuthenticatedAdmin } from '../stores/auth';

const step = ref<'password' | 'totp'>('password');
const verifyMode = ref<'totp' | 'recovery'>('totp');
const loading = ref(false);
const errorBanner = ref('');
const lockedWarning = ref(false);

const form = reactive({
  username: '',
  password: '',
});

const totpDigits = ref<string[]>(['', '', '', '', '', '']);
const digitRefs = ref<Array<HTMLInputElement | null>>([null, null, null, null, null, null]);
const recoveryCodeInput = ref('');

function setDigitRef(el: unknown, index: number): void {
  digitRefs.value[index] = el instanceof HTMLInputElement ? el : null;
}

function syncStepFromState(): void {
  if (authState.totpRequired || currentRoute.value.query.step === 'totp') {
    step.value = 'totp';
    form.password = '';
    void nextTick(() => {
      digitRefs.value[0]?.focus();
    });
  }
}

onMounted(syncStepFromState);
watch(
  () => [authState.totpRequired, currentRoute.value.query.step],
  () => syncStepFromState(),
);

async function handlePasswordLogin(): Promise<void> {
  if (!form.username.trim() || !form.password) {
    errorBanner.value = '请输入管理员账号和密码';
    return;
  }
  loading.value = true;
  errorBanner.value = '';
  lockedWarning.value = false;
  try {
    const res = await loginAdmin({
      username: form.username.trim(),
      password: form.password,
    });
    if (res.totpRequired) {
      step.value = 'totp';
      verifyMode.value = 'totp';
      form.password = '';
      totpDigits.value = ['', '', '', '', '', ''];
      recoveryCodeInput.value = '';
      ElMessage.info('密码已通过验证，请输入 6 位 TOTP 动态验证码');
      await nextTick();
      digitRefs.value[0]?.focus();
      return;
    }
    if (res.admin) {
      setAuthenticatedAdmin(res.admin);
      ElMessage.success('登录成功');
      navigateTo('/dashboard', { replace: true });
    }
  } catch (err) {
    if (err instanceof ApiError) {
      if (err.code === 20004) {
        lockedWarning.value = true;
        errorBanner.value = err.message || '连续登录失败次数过多，账号已临时锁定，请稍后再试';
        return;
      }
      if (err.code === 20002 || (err.httpStatus === 403 && err.code === 20002)) {
        step.value = 'totp';
        verifyMode.value = 'totp';
        form.password = '';
        totpDigits.value = ['', '', '', '', '', ''];
        recoveryCodeInput.value = '';
        await nextTick();
        digitRefs.value[0]?.focus();
        return;
      }
    }
    errorBanner.value = getErrorMessage(err, '登录失败，请核对账号密码');
  } finally {
    loading.value = false;
  }
}

function handleDigitInput(index: number, event: Event): void {
  const target = event.target as HTMLInputElement;
  const cleaned = target.value.replace(/\D/g, '');
  if (!cleaned) {
    totpDigits.value[index] = '';
    return;
  }
  if (cleaned.length > 1) {
    applyPastedCode(cleaned);
    return;
  }
  totpDigits.value[index] = cleaned;
  if (index < 5) {
    digitRefs.value[index + 1]?.focus();
  }
  if (totpDigits.value.every((d) => d.length === 1)) {
    void handleVerifyTotp();
  }
}

function handleDigitKeydown(index: number, event: KeyboardEvent): void {
  if (event.key === 'Backspace' && !totpDigits.value[index] && index > 0) {
    digitRefs.value[index - 1]?.focus();
  }
}

function handleDigitPaste(event: ClipboardEvent): void {
  const pasted = event.clipboardData?.getData('text') ?? '';
  const digits = pasted.replace(/\D/g, '');
  if (!digits) return;
  event.preventDefault();
  applyPastedCode(digits);
}

function applyPastedCode(digits: string): void {
  const slice = digits.slice(0, 6).split('');
  for (let i = 0; i < 6; i += 1) {
    totpDigits.value[i] = slice[i] ?? '';
  }
  const focusIdx = Math.min(slice.length, 5);
  digitRefs.value[focusIdx]?.focus();
  if (slice.length === 6) {
    void handleVerifyTotp();
  }
}

function formatRecoveryCodeInput(raw: string): string {
  const alnum = raw.toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 8);
  if (alnum.length <= 4) return alnum;
  return `${alnum.slice(0, 4)}-${alnum.slice(4)}`;
}

function handleRecoveryInput(val: string): void {
  recoveryCodeInput.value = formatRecoveryCodeInput(val);
}

function toggleVerifyMode(): void {
  verifyMode.value = verifyMode.value === 'totp' ? 'recovery' : 'totp';
  errorBanner.value = '';
  lockedWarning.value = false;
  if (verifyMode.value === 'totp') {
    totpDigits.value = ['', '', '', '', '', ''];
    void nextTick(() => {
      digitRefs.value[0]?.focus();
    });
  } else {
    recoveryCodeInput.value = '';
  }
}

async function handleVerifyTotp(): Promise<void> {
  const isRecovery = verifyMode.value === 'recovery';
  const code = isRecovery
    ? formatRecoveryCodeInput(recoveryCodeInput.value)
    : totpDigits.value.join('');

  if (isRecovery) {
    const pure = code.replace(/-/g, '');
    if (pure.length !== 8) {
      errorBanner.value = '请输入完整的 8 位一次性恢复码（格式 XXXX-XXXX）';
      lockedWarning.value = false;
      return;
    }
  } else if (code.length !== 6) {
    errorBanner.value = '请输入完整的 6 位 TOTP 验证码';
    lockedWarning.value = false;
    return;
  }

  loading.value = true;
  errorBanner.value = '';
  lockedWarning.value = false;
  try {
    const profile = await verifyAdminTotp({ code });
    setAuthenticatedAdmin(profile);
    if (isRecovery) {
      const left = profile.remainingRecoveryCodes ?? 0;
      if (left <= 2) {
        ElMessage.warning(`恢复码登录成功！当前仅剩 ${left} 个恢复码，请尽快前往安全设置重置`);
      } else {
        ElMessage.success(`恢复码验证通过，剩余 ${left} 个可用恢复码`);
      }
    } else {
      ElMessage.success('TOTP 验证通过，欢迎回来');
    }
    navigateTo('/dashboard', { replace: true });
  } catch (err) {
    if (err instanceof ApiError && err.code === 20004) {
      lockedWarning.value = true;
      errorBanner.value = err.message || '连续验证失败次数过多，账号已临时锁定，请稍后再试';
    } else {
      errorBanner.value = getErrorMessage(
        err,
        isRecovery ? '恢复码无效或已被使用' : 'TOTP 验证码无效或已过期',
      );
    }
    if (!isRecovery) {
      totpDigits.value = ['', '', '', '', '', ''];
      await nextTick();
      digitRefs.value[0]?.focus();
    }
  } finally {
    loading.value = false;
  }
}

function backToPassword(): void {
  authState.totpRequired = false;
  step.value = 'password';
  verifyMode.value = 'totp';
  errorBanner.value = '';
  lockedWarning.value = false;
  totpDigits.value = ['', '', '', '', '', ''];
  recoveryCodeInput.value = '';
  if (currentRoute.value.query.step === 'totp') {
    navigateTo('/login', { replace: true });
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-header">
        <div class="login-badge">宵</div>
        <div>
          <h1 class="login-title">麻油夜宵AI小铺 · 管理后台</h1>
          <p class="login-subtitle">
            {{
              step === 'password'
                ? '管理员安全登录（HttpOnly Cookie 会话）'
                : verifyMode === 'totp'
                  ? '二次身份验证（TOTP 6 位动态码）'
                  : '二次身份验证（一次性恢复码）'
            }}
          </p>
        </div>
      </div>

      <el-alert
        v-if="errorBanner"
        :title="lockedWarning ? '账号已触发防爆破锁定（20004）' : '登录提示'"
        :description="errorBanner"
        :type="lockedWarning ? 'error' : 'warning'"
        show-icon
        :closable="false"
        style="margin-bottom: 16px"
      />

      <el-form
        v-if="step === 'password'"
        label-position="top"
        @submit.prevent="handlePasswordLogin"
      >
        <el-form-item label="管理员账号">
          <el-input
            v-model="form.username"
            placeholder="请输入管理员用户名"
            autocomplete="username"
            size="large"
          />
        </el-form-item>

        <el-form-item label="登录密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入登录密码"
            autocomplete="current-password"
            size="large"
          />
        </el-form-item>

        <el-button
          type="primary"
          size="large"
          native-type="submit"
          :loading="loading"
          style="width: 100%; margin-top: 8px"
        >
          登录管理后台
        </el-button>
      </el-form>

      <div v-else class="totp-box">
        <template v-if="verifyMode === 'totp'">
          <p class="totp-hint">
            请打开身份验证器 App，输入或直接粘贴 6 位动态验证码：
          </p>

          <div class="totp-grid" @paste="handleDigitPaste">
            <input
              v-for="(_, index) in totpDigits"
              :key="index"
              :ref="(el) => setDigitRef(el, index)"
              v-model="totpDigits[index]"
              type="text"
              inputmode="numeric"
              maxlength="6"
              class="totp-cell"
              :disabled="loading"
              @input="handleDigitInput(index, $event)"
              @keydown="handleDigitKeydown(index, $event)"
            />
          </div>
        </template>

        <template v-else>
          <p class="totp-hint">
            请输入或粘贴您备份的 8 位一次性恢复码（格式 <code class="mono-text">XXXX-XXXX</code>，自动转大写）：
          </p>

          <el-input
            :model-value="recoveryCodeInput"
            size="large"
            maxlength="9"
            placeholder="例如 ABCD-2345"
            class="recovery-login-input"
            :disabled="loading"
            @update:model-value="handleRecoveryInput"
            @keyup.enter="handleVerifyTotp"
          />
          <p class="recovery-login-tip">
            每个恢复码仅可使用一次，使用后立即作废。
          </p>
        </template>

        <el-button
          type="primary"
          size="large"
          :loading="loading"
          style="width: 100%; margin-top: 20px"
          @click="handleVerifyTotp"
        >
          {{ verifyMode === 'totp' ? '验证并进入后台' : '使用恢复码登录' }}
        </el-button>

        <div class="totp-footer-actions">
          <el-button text type="primary" @click="toggleVerifyMode">
            {{ verifyMode === 'totp' ? '改用一次性恢复码登录' : '返回 6 位动态码' }}
          </el-button>
          <el-button text @click="backToPassword">
            返回账号密码登录
          </el-button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  background: radial-gradient(circle at top right, #f3ede2, #faf7f2 62%);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.login-card {
  width: 100%;
  max-width: 420px;
  background: #ffffff;
  border: 1px solid #e7dfd3;
  border-radius: 16px;
  padding: 32px 28px;
  box-shadow: 0 18px 42px rgba(28, 25, 23, 0.08);
}

.login-header {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 24px;
}

.login-badge {
  width: 44px;
  height: 44px;
  border-radius: 12px;
  background: linear-gradient(145deg, #26221e, #141210);
  border: 1px solid rgba(229, 169, 60, 0.35);
  color: #f0b854;
  font-size: 20px;
  font-weight: 800;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  box-shadow: 0 4px 12px rgba(28, 25, 23, 0.18);
}

.login-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: #1c1917;
}

.login-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  color: #8c8275;
}

.totp-hint {
  margin: 0 0 14px;
  font-size: 13px;
  color: #575049;
}

.totp-grid {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 8px;
}

.totp-cell {
  height: 48px;
  width: 100%;
  text-align: center;
  font-size: 22px;
  font-weight: 700;
  border: 1px solid #d5c8b3;
  border-radius: 8px;
  outline: none;
  color: #1c1917;
  background: #faf7f2;
}

.totp-cell:focus {
  border-color: #c67d24;
  background: #ffffff;
  box-shadow: 0 0 0 3px rgba(198, 125, 36, 0.16);
}

.recovery-login-input :deep(input) {
  text-align: center;
  font-family: 'Cascadia Mono', ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 20px;
  font-weight: 700;
  letter-spacing: 0.14em;
}

.recovery-login-tip {
  margin: 8px 0 0;
  font-size: 12px;
  color: #8c8275;
}

.totp-footer-actions {
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.totp-footer-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
