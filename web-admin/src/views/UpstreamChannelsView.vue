<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type {
  UpstreamChannelDashboardVO,
  UpstreamChannelVO,
  UpstreamPingResultVO,
} from '@shop/api-types';
import {
  createUpstreamChannel,
  deleteUpstreamChannel,
  getUpstreamChannelDashboard,
  pingUpstreamChannel,
  syncUpstreamChannelSkus,
  updateUpstreamChannel,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { formatAmount, formatShanghaiTime, toSafeNumber } from '../utils/format';

type UpstreamRedeemMode = 'IN_SITE_PROXY' | 'EXTERNAL_WHITELABEL';
type UpstreamDeliveryMode = 'code_only' | 'whitelabel_link';

const loading = ref(false);
const dashboard = ref<UpstreamChannelDashboardVO | null>(null);
const pingingId = ref<string>('');
const syncingId = ref<string>('');
const deletingId = ref<string>('');

const channels = computed(() => dashboard.value?.channels ?? []);

async function loadDashboard(): Promise<void> {
  loading.value = true;
  try {
    dashboard.value = await getUpstreamChannelDashboard();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载上游渠道看板失败'));
  } finally {
    loading.value = false;
  }
}

function getBalancePercent(ch: UpstreamChannelVO): number {
  const bal = toSafeNumber(ch.lastBalance);
  const threshold = Math.max(1, toSafeNumber(ch.lowBalanceThreshold));
  if (bal <= 0) return 0;
  // 告警线视为 20% 基准，5 倍告警线满格
  const pct = Math.round((bal / (threshold * 5)) * 100);
  return Math.min(100, Math.max(6, pct));
}

function getPingTag(ch: UpstreamChannelVO): { label: string; cls: string } {
  if (ch.lastPingStatus === 'OK') {
    const ms = ch.lastPingLatencyMs !== null ? ` · ${ch.lastPingLatencyMs}ms` : '';
    return { label: `● 正常${ms}`, cls: 'is-ok' };
  }
  if (ch.lastPingStatus === 'FAIL') {
    return { label: '● 连接异常', cls: 'is-danger' };
  }
  return { label: '● 待检测', cls: 'is-muted' };
}

async function handlePing(ch: UpstreamChannelVO): Promise<void> {
  if (!ch.id || pingingId.value) return;
  pingingId.value = ch.id;
  try {
    const res = await pingUpstreamChannel(ch.id);
    if (res.ok) {
      ElMessage.success(
        `测试连接通过（${res.latencyMs ?? 0}ms），当前余额 ${formatAmount(res.balance, res.currency)}`,
      );
    } else {
      ElMessage.warning(res.message || '上游连通性测试未通过');
    }
    if (drawerVisible.value && editingChannelId.value === ch.id) {
      drawerPingResult.value = res;
    }
    await loadDashboard();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '测试连接失败'));
  } finally {
    pingingId.value = '';
  }
}

async function handleSyncSkus(ch: UpstreamChannelVO): Promise<void> {
  if (!ch.id || syncingId.value) return;
  syncingId.value = ch.id;
  try {
    const res = await syncUpstreamChannelSkus(ch.id);
    ElMessage.success(
      `SKU 同步完成：共同步 ${res.syncedCount} 款（可用 ${res.availableCount} / 下架 ${res.disabledCount}）`,
    );
    await loadDashboard();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '同步上游 SKU 失败'));
  } finally {
    syncingId.value = '';
  }
}

async function handleDelete(ch: UpstreamChannelVO): Promise<void> {
  if (!ch.id || deletingId.value) return;
  try {
    await ElMessageBox.confirm(
      `确认删除上游渠道「${ch.name}」？若仍有商品规格绑定此渠道，系统将自动拦截以防影响履约。`,
      '删除上游渠道',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      },
    );
  } catch {
    return;
  }
  deletingId.value = ch.id;
  try {
    await deleteUpstreamChannel(ch.id);
    ElMessage.success(`渠道「${ch.name}」已删除`);
    if (drawerVisible.value && editingChannelId.value === ch.id) {
      drawerVisible.value = false;
    }
    await loadDashboard();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '删除渠道失败（可能仍有商品绑定）'));
  } finally {
    deletingId.value = '';
  }
}

// ==================== 右侧配置抽屉 ====================
const drawerVisible = ref(false);
const drawerSaving = ref(false);
const editingChannelId = ref<string | null>(null);
const editingChannelMeta = ref<UpstreamChannelVO | null>(null);
const showCredentialReset = ref(false);
const drawerPingResult = ref<UpstreamPingResultVO | null>(null);

const form = reactive({
  name: '',
  protocolType: 'DUJIAO_NEXT',
  baseUrl: '',
  apiKey: '',
  apiSecret: '',
  redeemMode: 'IN_SITE_PROXY' as UpstreamRedeemMode,
  externalRedeemUrl: '',
  deliveryMode: 'code_only' as UpstreamDeliveryMode,
  lowBalanceThreshold: 200,
  active: true,
});

function openCreateDrawer(): void {
  editingChannelId.value = null;
  editingChannelMeta.value = null;
  showCredentialReset.value = true;
  drawerPingResult.value = null;
  form.name = '';
  form.protocolType = 'DUJIAO_NEXT';
  form.baseUrl = '';
  form.apiKey = '';
  form.apiSecret = '';
  form.redeemMode = 'IN_SITE_PROXY';
  form.externalRedeemUrl = '';
  form.deliveryMode = 'code_only';
  form.lowBalanceThreshold = 200;
  form.active = true;
  drawerVisible.value = true;
}

function openEditDrawer(ch: UpstreamChannelVO): void {
  editingChannelId.value = ch.id ?? null;
  editingChannelMeta.value = ch;
  showCredentialReset.value = false;
  drawerPingResult.value = null;
  form.name = ch.name ?? '';
  form.protocolType = ch.protocolType || 'DUJIAO_NEXT';
  form.baseUrl = ch.baseUrl ?? '';
  form.apiKey = '';
  form.apiSecret = '';
  form.redeemMode =
    ch.redeemMode === 'EXTERNAL_WHITELABEL' ? 'EXTERNAL_WHITELABEL' : 'IN_SITE_PROXY';
  form.externalRedeemUrl = ch.externalRedeemUrl || '';
  form.deliveryMode = ch.deliveryMode === 'whitelabel_link' ? 'whitelabel_link' : 'code_only';
  form.lowBalanceThreshold = toSafeNumber(ch.lowBalanceThreshold ?? 200);
  form.active = ch.active !== false;
  drawerVisible.value = true;
}

async function handleSaveDrawer(): Promise<void> {
  if (!form.name.trim()) {
    ElMessage.warning('请填写渠道名称');
    return;
  }
  if (!form.baseUrl.trim() || !/^https?:\/\//i.test(form.baseUrl.trim())) {
    ElMessage.warning('请填写合法的接口地址（以 http:// 或 https:// 开头）');
    return;
  }
  if (!editingChannelId.value && (!form.apiKey.trim() || !form.apiSecret.trim())) {
    ElMessage.warning('新建渠道时必须填写 API Key 与 API Secret');
    return;
  }
  if (form.redeemMode === 'EXTERNAL_WHITELABEL') {
    if (!form.externalRedeemUrl.trim()) {
      ElMessage.warning('外部白标页模式下必须填写默认白标兑换网址');
      return;
    }
    if (!/^https?:\/\//i.test(form.externalRedeemUrl.trim())) {
      ElMessage.warning('外部白标兑换网址需以 http:// 或 https:// 开头');
      return;
    }
  }

  drawerSaving.value = true;
  try {
    const payload = {
      name: form.name.trim(),
      protocolType: form.protocolType,
      baseUrl: form.baseUrl.trim().replace(/\/+$/, ''),
      apiKey: form.apiKey.trim() || undefined,
      apiSecret: form.apiSecret.trim() || undefined,
      redeemMode: form.redeemMode,
      externalRedeemUrl: form.externalRedeemUrl.trim(),
      deliveryMode: form.deliveryMode,
      lowBalanceThreshold: Number(form.lowBalanceThreshold || 0),
      active: form.active,
    };

    if (editingChannelId.value) {
      const updated = await updateUpstreamChannel(editingChannelId.value, payload);
      editingChannelMeta.value = updated;
      ElMessage.success(`渠道「${updated.name}」配置已加密保存`);
    } else {
      const created = await createUpstreamChannel(payload);
      ElMessage.success(`渠道「${created.name}」已创建`);
    }
    drawerVisible.value = false;
    await loadDashboard();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存上游渠道配置失败'));
  } finally {
    drawerSaving.value = false;
  }
}

onMounted(() => {
  void loadDashboard();
});
</script>

<template>
  <div v-loading="loading" class="upstream-page">
    <!-- 顶部操作栏 -->
    <div class="upstream-head-bar">
      <div>
        <div class="upstream-page-title">上游渠道看板</div>
        <div class="muted-text">
          支持标准 Dujiao-Next 协议货源，可视化监控余额健康度，点击卡片右侧滑出抽屉配置。
        </div>
      </div>
      <div class="upstream-head-actions">
        <el-button :loading="loading" @click="loadDashboard">刷新看板</el-button>
        <button type="button" class="cta-dark-btn" @click="openCreateDrawer">
          <span class="plus-gold">+</span>
          <span>新增上游渠道</span>
        </button>
      </div>
    </div>

    <!-- 3 张 KPI 卡片 -->
    <div class="kpi-strip">
      <div class="kpi-card">
        <div class="kpi-label">上游总可用余额</div>
        <div class="kpi-val is-ok mono-text">
          {{ formatAmount(dashboard?.totalBalance ?? '0.00') }}
        </div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">活跃渠道 / 已同步商品</div>
        <div class="kpi-val mono-text">
          {{ dashboard?.activeChannelCount ?? 0 }}
          <span class="kpi-sub">家 · {{ dashboard?.syncedSkuCount ?? 0 }} 款</span>
        </div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">今日上游自动发卡</div>
        <div class="kpi-val is-accent mono-text">
          {{ dashboard?.todayFulfilledCount ?? 0 }}
          <span class="kpi-sub">单 ({{ dashboard?.todaySuccessRate ?? 100 }}%)</span>
        </div>
      </div>
    </div>

    <!-- 渠道余额看板卡片网格 -->
    <div class="channel-cards-grid">
      <div
        v-for="ch in channels"
        :key="ch.id"
        class="ch-card"
        :class="{ 'is-low': ch.isLowBalance, 'is-inactive': !ch.active }"
      >
        <div class="ch-card-head">
          <div class="ch-title-wrap" @click="openEditDrawer(ch)">
            <div class="ch-name-row">
              <span class="ch-name">{{ ch.name }}</span>
              <span v-if="!ch.active" class="ch-pill is-muted">已停用</span>
              <span v-else class="ch-pill is-mode">
                {{ ch.redeemMode === 'IN_SITE_PROXY' ? '站内直充' : '外部白标' }}
              </span>
            </div>
            <div class="ch-proto">标准 {{ ch.protocolType || 'DUJIAO_NEXT' }} 协议</div>
          </div>

          <span class="ch-ping-tag" :class="getPingTag(ch).cls">
            {{ getPingTag(ch).label }}
          </span>
        </div>

        <div class="ch-balance-block">
          <div class="ch-balance-row">
            <span class="mono-text ch-balance-num">
              {{
                ch.lastBalance !== null
                  ? formatAmount(ch.lastBalance, ch.balanceCurrency)
                  : '--'
              }}
            </span>
            <span class="ch-threshold" :class="{ 'is-low': ch.isLowBalance }">
              {{ ch.isLowBalance ? '⚠ 低于告警线 ' : '告警线 ' }}
              {{ formatAmount(ch.lowBalanceThreshold, ch.balanceCurrency) }}
            </span>
          </div>
          <div class="balance-meter">
            <div
              class="balance-fill"
              :class="{ 'is-low': ch.isLowBalance }"
              :style="{ width: `${getBalancePercent(ch)}%` }"
            />
          </div>
        </div>

        <div class="ch-meta-row">
          <span>
            已同步商品：<strong>{{ ch.syncedSkuCount ?? 0 }} 款</strong>
          </span>
          <span class="muted-text">
            {{ ch.lastSyncedAt ? `同步于 ${formatShanghaiTime(ch.lastSyncedAt, false)}` : '尚未同步 SKU' }}
          </span>
        </div>

        <div v-if="ch.lastPingStatus === 'FAIL' && ch.lastPingError" class="ch-error-tip">
          最近异常：{{ ch.lastPingError }}
        </div>

        <div class="ch-actions-grid">
          <el-button
            size="small"
            :loading="pingingId === ch.id"
            @click="handlePing(ch)"
          >
            测试连接
          </el-button>
          <el-button
            size="small"
            type="primary"
            :loading="syncingId === ch.id"
            @click="handleSyncSkus(ch)"
          >
            一键同步 SKU
          </el-button>
        </div>

        <div class="ch-card-foot">
          <span class="mono-text ch-url-clip" :title="ch.baseUrl">{{ ch.baseUrl }}</span>
          <div class="ch-foot-links">
            <button type="button" class="inline-link" @click="openEditDrawer(ch)">配置抽屉</button>
            <button
              type="button"
              class="inline-link is-danger"
              :disabled="deletingId === ch.id"
              @click="handleDelete(ch)"
            >
              删除
            </button>
          </div>
        </div>
      </div>

      <!-- 虚线新增卡片 -->
      <button type="button" class="ch-card ch-card--add" @click="openCreateDrawer">
        <div class="add-plus-icon">+</div>
        <div class="add-title">接入更多上游渠道</div>
        <div class="add-desc">
          支持任意标准 Dujiao-Next 协议货源，多渠道并存、按商品自由切换
        </div>
      </button>
    </div>

    <!-- 右侧滑出配置抽屉 -->
    <el-drawer
      v-model="drawerVisible"
      size="480px"
      destroy-on-close
      class="channel-drawer"
    >
      <template #header>
        <div>
          <div class="drawer-heading">
            {{ editingChannelId ? `渠道配置 · ${form.name || '编辑渠道'}` : '新增上游渠道' }}
          </div>
          <div class="drawer-sub">
            标准 Dujiao-Next 协议 · 密钥使用 AES-256 加密存储，即时生效
          </div>
        </div>
      </template>

      <el-form label-position="top">
        <el-form-item label="渠道名称" required>
          <el-input
            v-model="form.name"
            placeholder="如：主卡密上游渠道"
            maxlength="64"
          />
        </el-form-item>

        <el-form-item label="接口地址（Base URL）" required>
          <el-input
            v-model="form.baseUrl"
            placeholder="https://upstream.example.com"
          />
        </el-form-item>

        <!-- 密钥区 -->
        <div v-if="editingChannelId && !showCredentialReset" class="cred-saved-box">
          <div>
            <div class="cred-saved-title">接口密钥（已加密存储）</div>
            <div class="mono-text muted-text" style="margin-top: 3px">
              Key: {{ editingChannelMeta?.apiKeyMasked || '已配置' }} · Secret:
              {{ editingChannelMeta?.apiSecretConfigured ? '已加密' : '未配置' }}
            </div>
          </div>
          <button
            type="button"
            class="inline-link"
            @click="showCredentialReset = true"
          >
            重置密钥
          </button>
        </div>

        <template v-else>
          <el-form-item :label="editingChannelId ? '新 API Key（留空保留原值）' : 'API Key'" :required="!editingChannelId">
            <el-input
              v-model="form.apiKey"
              placeholder="输入上游分配的 API Key"
              autocomplete="off"
            />
          </el-form-item>
          <el-form-item :label="editingChannelId ? '新 API Secret（留空保留原值）' : 'API Secret'" :required="!editingChannelId">
            <el-input
              v-model="form.apiSecret"
              type="password"
              show-password
              placeholder="输入上游分配的 API Secret"
              autocomplete="new-password"
            />
          </el-form-item>
        </template>

        <el-form-item label="买家核销模式">
          <el-radio-group v-model="form.redeemMode" class="mode-radio-group">
            <el-radio value="IN_SITE_PROXY">
              站内直充代理（IN_SITE_PROXY · 零跳转 /redeem）
            </el-radio>
            <el-radio value="EXTERNAL_WHITELABEL">
              外部白标页跳转（EXTERNAL_WHITELABEL）
            </el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item
          v-if="form.redeemMode === 'EXTERNAL_WHITELABEL'"
          label="默认外部白标兑换网址"
          required
        >
          <el-input
            v-model="form.externalRedeemUrl"
            placeholder="https://redeem.example.com"
          />
        </el-form-item>

        <div class="drawer-grid-2">
          <el-form-item label="低余额告警线（元）">
            <el-input-number
              v-model="form.lowBalanceThreshold"
              :min="0"
              :max="999999"
              :precision="2"
              :step="50"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>

          <el-form-item label="上游出卡模式">
            <el-select v-model="form.deliveryMode" style="width: 100%">
              <el-option label="纯卡密（code_only）" value="code_only" />
              <el-option label="白标链接（whitelabel_link）" value="whitelabel_link" />
            </el-select>
          </el-form-item>
        </div>

        <el-form-item label="渠道状态">
          <el-switch
            v-model="form.active"
            active-text="启用渠道"
            inactive-text="暂停使用"
          />
        </el-form-item>

        <div
          v-if="drawerPingResult"
          class="ping-feedback-box"
          :class="drawerPingResult.ok ? 'is-ok' : 'is-err'"
        >
          <template v-if="drawerPingResult.ok">
            ✓ 测试连接通过（{{ drawerPingResult.latencyMs ?? 0 }}ms），当前余额
            <strong>{{ formatAmount(drawerPingResult.balance, drawerPingResult.currency) }}</strong>。
          </template>
          <template v-else>
            ✕ 测试连接失败：{{ drawerPingResult.message || '请核对地址与密钥' }}
          </template>
        </div>
        <div
          v-else-if="editingChannelMeta && editingChannelMeta.lastPingStatus === 'OK'"
          class="ping-feedback-box is-ok"
        >
          ✓ 最近测试连接通过（{{ editingChannelMeta.lastPingLatencyMs ?? 0 }}ms），余额与商品目录接口均正常响应。
        </div>
      </el-form>

      <template #footer>
        <div class="drawer-foot-bar">
          <el-button
            v-if="editingChannelId && editingChannelMeta"
            size="small"
            :loading="pingingId === editingChannelId"
            @click="handlePing(editingChannelMeta)"
          >
            测试连接
          </el-button>
          <span v-else />
          <div style="display: flex; gap: 8px">
            <el-button size="small" @click="drawerVisible = false">取消</el-button>
            <el-button
              size="small"
              type="primary"
              :loading="drawerSaving"
              @click="handleSaveDrawer"
            >
              保存配置
            </el-button>
          </div>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.upstream-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.upstream-head-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.upstream-page-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.upstream-head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.cta-dark-btn {
  height: 32px;
  padding: 0 14px;
  border-radius: 8px;
  border: none;
  background: var(--admin-cta-bg);
  color: var(--admin-cta-text);
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}

.plus-gold {
  color: #f0b854;
  font-weight: 800;
}

.kpi-strip {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.kpi-card {
  background: var(--admin-bg-surface);
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  padding: 14px 16px;
}

.kpi-label {
  font-size: 12px;
  color: var(--admin-text-muted);
}

.kpi-val {
  font-size: 22px;
  font-weight: 800;
  color: var(--admin-text-primary);
  margin-top: 4px;
}

.kpi-val.is-ok {
  color: #15803d;
}

.kpi-val.is-accent {
  color: var(--admin-accent);
}

.kpi-sub {
  font-size: 13px;
  color: var(--admin-text-muted);
  font-weight: 600;
}

.channel-cards-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 330px), 1fr));
  gap: 16px;
}

.ch-card {
  min-width: 0;
  background: var(--admin-bg-surface);
  border: 1.5px solid var(--admin-accent-border);
  border-radius: 16px;
  padding: 18px;
  box-shadow: 0 8px 22px rgba(198, 125, 36, 0.07);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ch-card.is-low {
  border-color: #fca5a5;
  box-shadow: 0 8px 22px rgba(220, 38, 38, 0.07);
}

.ch-card.is-inactive {
  border-color: var(--admin-border);
  opacity: 0.78;
}

.ch-card--add {
  border: 1.5px dashed var(--admin-border-strong);
  background: #fbf8f3;
  box-shadow: none;
  align-items: center;
  justify-content: center;
  text-align: center;
  min-height: 220px;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.ch-card--add:hover {
  border-color: var(--admin-accent);
  background: #fdf6ea;
}

.add-plus-icon {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  background: #efe8db;
  color: var(--admin-accent-dark);
  font-size: 22px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
}

.add-title {
  font-size: 14.5px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.add-desc {
  font-size: 12px;
  color: var(--admin-text-muted);
  line-height: 1.5;
  max-width: 230px;
}

.ch-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 10px;
}

.ch-title-wrap {
  cursor: pointer;
  min-width: 0;
}

.ch-name-row {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.ch-name {
  font-size: 15.5px;
  font-weight: 800;
  color: var(--admin-text-primary);
}

.ch-pill {
  font-size: 11px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: 999px;
}

.ch-pill.is-mode {
  background: var(--admin-accent-soft);
  color: var(--admin-accent-dark);
  border: 1px solid var(--admin-accent-border);
}

.ch-pill.is-muted {
  background: var(--admin-bg-subtle);
  color: var(--admin-text-muted);
  border: 1px solid var(--admin-border);
}

.ch-proto {
  font-size: 11.5px;
  color: var(--admin-text-muted);
  margin-top: 2px;
}

.ch-ping-tag {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 6px;
  white-space: nowrap;
}

.ch-ping-tag.is-ok {
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

.ch-ping-tag.is-danger {
  background: #fef2f2;
  color: #dc2626;
  border: 1px solid #fecaca;
}

.ch-ping-tag.is-muted {
  background: var(--admin-bg-subtle);
  color: var(--admin-text-muted);
  border: 1px solid var(--admin-border);
}

.ch-balance-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ch-balance-row {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 8px;
}

.ch-balance-num {
  font-size: 26px;
  font-weight: 800;
  color: var(--admin-text-primary);
}

.ch-threshold {
  font-size: 11.5px;
  color: var(--admin-text-muted);
}

.ch-threshold.is-low {
  color: #dc2626;
  font-weight: 700;
}

.balance-meter {
  height: 7px;
  border-radius: 999px;
  background: #f2ebe0;
  overflow: hidden;
}

.balance-fill {
  height: 100%;
  background: linear-gradient(90deg, #16a34a, #22c55e);
  border-radius: 999px;
  transition: width 0.3s ease;
}

.balance-fill.is-low {
  background: linear-gradient(90deg, #dc2626, #f59e0b);
}

.ch-meta-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--admin-text-secondary);
}

.ch-error-tip {
  font-size: 11.5px;
  color: #b91c1c;
  background: #fef2f2;
  border: 1px solid #fecaca;
  border-radius: 8px;
  padding: 6px 9px;
  word-break: break-word;
}

.ch-actions-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.ch-actions-grid :deep(.el-button) {
  margin-left: 0;
  width: 100%;
}

.ch-card-foot {
  border-top: 1px solid var(--admin-border);
  padding-top: 10px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.ch-url-clip {
  color: var(--admin-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 210px;
}

.ch-foot-links {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.inline-link {
  border: none;
  background: transparent;
  color: var(--admin-accent-dark);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 0;
}

.inline-link:hover {
  text-decoration: underline;
}

.inline-link.is-danger {
  color: #dc2626;
}

.drawer-heading {
  font-size: 15.5px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.drawer-sub {
  font-size: 12px;
  color: var(--admin-text-muted);
  margin-top: 2px;
  font-weight: 400;
}

.cred-saved-box {
  background: #fcfaf6;
  border: 1px solid var(--admin-border-strong);
  border-radius: 10px;
  padding: 10px 12px;
  margin-bottom: 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.cred-saved-title {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.mode-radio-group {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}

.drawer-grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.ping-feedback-box {
  padding: 10px 12px;
  border-radius: 10px;
  font-size: 12px;
  line-height: 1.5;
}

.ping-feedback-box.is-ok {
  background: #ecfdf5;
  border: 1px solid #bbf7d0;
  color: #166534;
}

.ping-feedback-box.is-err {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
}

.drawer-foot-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}

@media (max-width: 900px) {
  .kpi-strip,
  .drawer-grid-2 {
    grid-template-columns: 1fr;
  }
}
</style>
