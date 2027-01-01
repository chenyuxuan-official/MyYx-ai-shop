<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import type {
  ExportRequest,
  UpstreamCardRecordVO,
  UpstreamCardRevealVO,
  UpstreamCardVaultSummaryVO,
  UpstreamChannelVO,
  VoucherPoolVO,
} from '@shop/api-types';
import {
  exportUpstreamCardsCsv,
  getUpstreamChannelDashboard,
  listUpstreamCards,
  recycleUpstreamCard,
  revealUpstreamCard,
  syncUpstreamCardStatus,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { authState } from '../stores/auth';
import { copyToClipboard, formatAmount, formatShanghaiTime, toSafeNumber } from '../utils/format';

const props = defineProps<{
  pools: VoucherPoolVO[];
}>();

const emit = defineEmits<{
  (e: 'recycled'): void;
  (e: 'summary-change', safeRecyclableCount: number): void;
}>();

const loading = ref(false);
const syncingBatch = ref(false);
const syncingRowId = ref('');
const revealingRowId = ref('');

const channels = ref<UpstreamChannelVO[]>([]);
const summary = ref<UpstreamCardVaultSummaryVO | null>(null);
const items = ref<UpstreamCardRecordVO[]>([]);
const total = ref(0);
const page = ref(1);
const pageSize = ref(20);

const filters = reactive({
  channelId: '',
  deliveryCategory: 'ALL',
  redeemStage: '',
  keyword: '',
  recyclableOnly: false,
});

const safeRecyclableCount = computed(() => toSafeNumber(summary.value?.safeRecyclableCount));
const totalCards = computed(() => toSafeNumber(summary.value?.totalCards));
const redeemRateText = computed(() => {
  const rate = toSafeNumber(summary.value?.redeemRate);
  return `${rate.toFixed(1)}%`;
});

async function loadChannels(): Promise<void> {
  try {
    const res = await getUpstreamChannelDashboard();
    channels.value = res.channels ?? [];
  } catch {
    // 渠道下拉非阻塞，静默降级
  }
}

async function loadCards(): Promise<void> {
  loading.value = true;
  try {
    const res = await listUpstreamCards({
      channelId: filters.channelId || undefined,
      deliveryCategory: filters.deliveryCategory !== 'ALL' ? filters.deliveryCategory : undefined,
      redeemStage: filters.redeemStage || undefined,
      recyclableOnly: filters.recyclableOnly || undefined,
      keyword: filters.keyword.trim() || undefined,
      page: page.value,
      pageSize: pageSize.value,
    });
    summary.value = res.summary ?? null;
    items.value = res.items ?? [];
    total.value = toSafeNumber(res.total);
    emit('summary-change', toSafeNumber(res.summary?.safeRecyclableCount));
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载上游出卡台账失败'));
  } finally {
    loading.value = false;
  }
}

function handleFilterChange(): void {
  page.value = 1;
  void loadCards();
}

function handleClickRecyclableKpi(): void {
  filters.recyclableOnly = !filters.recyclableOnly;
  if (filters.recyclableOnly) {
    filters.deliveryCategory = 'ALL';
  }
  handleFilterChange();
}

function getSourceLabel(sourceType?: string): string {
  if (sourceType === 'MANUAL_RESCUE') return '人工救急';
  return '自动拉卡';
}

function getVaultRowClass({ row }: { row: UpstreamCardRecordVO }): string {
  if (row.recycleEligibility === 'SAFE_RECYCLABLE') return 'vault-row-safe';
  if (row.recycleEligibility === 'RECYCLED') return 'vault-row-recycled';
  return '';
}

function handleExportCommand(cmd: string | number | object): void {
  openExportDialog(cmd === 'PLAINTEXT_UNDELIVERED' ? 'PLAINTEXT_UNDELIVERED' : 'MASKED_RECON');
}

function getDeliveryMeta(row: UpstreamCardRecordVO): {
  label: string;
  cls: string;
  sub: string;
  subColor?: string;
} {
  if (row.deliveryCategory === 'RECYCLED' || row.recycleEligibility === 'RECYCLED') {
    const pool = row.recycledPoolName || (row.recycledPoolId ? `池 #${row.recycledPoolId}` : '本地池');
    const time = row.recycledAt ? formatShanghaiTime(row.recycledAt, false).slice(5) : '';
    return {
      label: '已回收进本地库',
      cls: 'is-gray',
      sub: time ? `${pool} · ${time}` : pool,
    };
  }
  if (row.deliveryCategory === 'UNDELIVERED_SAFE' || !row.exposedToBuyer) {
    return {
      label: '退款拦截留存',
      cls: 'is-green',
      sub: row.exposureNote || '从未显密 · 未发邮 · 安全',
      subColor: '#15803d',
    };
  }
  if (row.recycleEligibility === 'CAUTION_EXPOSED') {
    return {
      label: '已发买家 · 曾显密',
      cls: 'is-orange',
      sub: row.exposureNote || '含抢兑风险 · 需强确认',
      subColor: '#c2410c',
    };
  }
  return {
    label: '已发买家',
    cls: 'is-gray',
    sub: row.exposureNote || '已发卡密邮件 · 正常履约',
  };
}

function getStageMeta(row: UpstreamCardRecordVO): {
  label: string;
  cls: string;
  sub: string;
  isMonoSub?: boolean;
} {
  if (row.recycleEligibility === 'RECYCLED' || row.deliveryCategory === 'RECYCLED') {
    return {
      label: '已入库锁定',
      cls: 'is-gray',
      sub: row.recycledVoucherId ? `本地卡密 #${row.recycledVoucherId}` : '防重复回收已锁定',
      isMonoSub: Boolean(row.recycledVoucherId),
    };
  }
  const stage = row.upstreamRedeemStage || 'UNKNOWN';
  const syncedHint = row.upstreamStageSyncedAt
    ? `${formatShanghaiTime(row.upstreamStageSyncedAt, false).slice(5)} 复检`
    : '待同步核销态';

  if (stage === 'REDEEMED_SUCCEEDED') {
    return {
      label: '已核销成功',
      cls: 'is-green-solid',
      sub: row.upstreamRedeemEmail || row.upstreamRedeemNote || syncedHint,
      isMonoSub: Boolean(row.upstreamRedeemEmail),
    };
  }
  if (stage === 'PROCESSING') {
    return {
      label: '官网直充中',
      cls: 'is-blue',
      sub: row.upstreamRedeemNote || 'processing · 机械拦截回收',
    };
  }
  if (stage === 'UNUSED_RETURNED') {
    return {
      label: '失败已退卡 · 可重兑',
      cls: 'is-amber',
      sub: row.upstreamRedeemNote || `redeem_failed · ${syncedHint}`,
    };
  }
  if (stage === 'UNUSED_FRESH') {
    return {
      label: '未核销可用',
      cls: row.exposedToBuyer ? 'is-blue' : 'is-green',
      sub: `unused · ${syncedHint}`,
    };
  }
  if (stage === 'DISABLED') {
    return {
      label: '已作废',
      cls: 'is-gray',
      sub: row.upstreamRedeemNote || '上游已禁用 · 禁止回收',
    };
  }
  return {
    label: '待同步核销态',
    cls: 'is-gray',
    sub: row.upstreamRedeemNote || '点查状态实时回查上游',
  };
}

// ==================== 同步上游核销态 ====================
async function handleBatchSync(): Promise<void> {
  if (syncingBatch.value) return;
  syncingBatch.value = true;
  try {
    const visibleIds = items.value
      .filter((r) => Boolean(r.id) && r.recycleEligibility !== 'RECYCLED')
      .map((r) => r.id as string)
      .slice(0, 50);
    const res = await syncUpstreamCardStatus({
      ids: visibleIds.length > 0 ? visibleIds : undefined,
      channelId: filters.channelId || undefined,
      limit: 50,
    });
    const synced = toSafeNumber(res.syncedCount);
    const failed = toSafeNumber(res.failedCount);
    if (failed > 0) {
      ElMessage.warning(`同步完成：成功 ${synced} 条，失败 ${failed} 条`);
    } else {
      ElMessage.success(`已同步 ${synced} 条上游卡密核销态`);
    }
    await loadCards();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '批量同步核销态失败'));
  } finally {
    syncingBatch.value = false;
  }
}

async function handleSyncSingle(row: UpstreamCardRecordVO): Promise<void> {
  if (!row.id || syncingRowId.value) return;
  syncingRowId.value = row.id;
  try {
    const res = await syncUpstreamCardStatus({ ids: [row.id] });
    if (toSafeNumber(res.failedCount) > 0) {
      ElMessage.warning('上游查状态失败，请稍后重试');
    } else {
      ElMessage.success(`订单 ${row.orderNo ?? row.id} 核销态已更新`);
    }
    await loadCards();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '查询上游核销态失败'));
  } finally {
    syncingRowId.value = '';
  }
}

// ==================== 按需显密弹窗 ====================
const revealDialogVisible = ref(false);
const revealResult = ref<UpstreamCardRevealVO | null>(null);

async function handleReveal(row: UpstreamCardRecordVO): Promise<void> {
  if (!row.id || revealingRowId.value) return;
  revealingRowId.value = row.id;
  try {
    revealResult.value = await revealUpstreamCard(row.id);
    revealDialogVisible.value = true;
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '解密查看卡密明文失败'));
  } finally {
    revealingRowId.value = '';
  }
}

async function handleCopyRevealedCode(): Promise<void> {
  const code = revealResult.value?.code;
  if (!code) return;
  const ok = await copyToClipboard(code);
  if (ok) {
    ElMessage.success('卡密明文已复制到剪贴板');
  } else {
    ElMessage.warning('复制失败，请手动选中复制');
  }
}

// ==================== 一键回收至本地卡密池弹窗 ====================
const recycleDialogVisible = ref(false);
const recycling = ref(false);
const recycleTarget = ref<UpstreamCardRecordVO | null>(null);
const recycleForm = reactive({
  targetPoolId: '',
  autoFulfillBackorders: true,
  confirmExposedRisk: false,
});

const isRecycleExposedRisk = computed(() => {
  const r = recycleTarget.value;
  if (!r) return false;
  return Boolean(r.exposedToBuyer) || r.recycleEligibility === 'CAUTION_EXPOSED';
});

const canSubmitRecycle = computed(() => {
  if (!recycleForm.targetPoolId) return false;
  if (isRecycleExposedRisk.value && !recycleForm.confirmExposedRisk) return false;
  return true;
});

function openRecycleDialog(row: UpstreamCardRecordVO): void {
  recycleTarget.value = row;
  const matchedPool = props.pools.find((p) => p.specId && p.specId === row.specId);
  recycleForm.targetPoolId = matchedPool?.id ?? props.pools[0]?.id ?? '';
  recycleForm.autoFulfillBackorders = true;
  recycleForm.confirmExposedRisk = false;
  recycleDialogVisible.value = true;
}

async function handleSubmitRecycle(): Promise<void> {
  const row = recycleTarget.value;
  if (!row?.id || !canSubmitRecycle.value) return;
  recycling.value = true;
  try {
    const res = await recycleUpstreamCard(row.id, {
      targetPoolId: recycleForm.targetPoolId,
      confirmExposedRisk: isRecycleExposedRisk.value ? recycleForm.confirmExposedRisk : false,
      autoFulfillBackorders: recycleForm.autoFulfillBackorders,
    });
    const autoCount = toSafeNumber(res.autoFulfilledOrderCount);
    const poolName = res.targetPoolName || '目标本地池';
    ElMessage.success(
      autoCount > 0
        ? `已回收至「${poolName}」，并自动补发 ${autoCount} 笔待补货订单`
        : `已安全回收至「${poolName}」（本地卡密 #${res.recycledVoucherId ?? '-'}）`,
    );
    recycleDialogVisible.value = false;
    await loadCards();
    emit('recycled');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '回收至本地卡密池失败'));
  } finally {
    recycling.value = false;
  }
}

// ==================== 分级导出 CSV 与显密审计弹窗 ====================
const exportDialogVisible = ref(false);
const exporting = ref(false);
const exportForm = reactive<{
  mode: 'MASKED_RECON' | 'PLAINTEXT_UNDELIVERED';
  reason: string;
  confirmedCustody: boolean;
}>({
  mode: 'MASKED_RECON',
  reason: '',
  confirmedCustody: false,
});

const isPlaintextExport = computed(() => exportForm.mode === 'PLAINTEXT_UNDELIVERED');
const canSubmitExport = computed(() => {
  if (!isPlaintextExport.value) return true;
  return exportForm.reason.trim().length >= 6 && exportForm.confirmedCustody;
});

function openExportDialog(defaultMode: 'MASKED_RECON' | 'PLAINTEXT_UNDELIVERED' = 'MASKED_RECON'): void {
  exportForm.mode = defaultMode;
  exportForm.reason = '';
  exportForm.confirmedCustody = false;
  exportDialogVisible.value = true;
}

async function handleSubmitExport(): Promise<void> {
  if (!canSubmitExport.value) {
    ElMessage.warning('显密导出须填写至少 6 字导出原因并勾选安全保管确认');
    return;
  }
  exporting.value = true;
  try {
    const body: ExportRequest = {
      mode: exportForm.mode,
      reason: isPlaintextExport.value ? exportForm.reason.trim() : undefined,
      channelId: filters.channelId || undefined,
      deliveryCategory: filters.deliveryCategory !== 'ALL' ? filters.deliveryCategory : undefined,
      redeemStage: filters.redeemStage || undefined,
      recyclableOnly: filters.recyclableOnly || undefined,
      keyword: filters.keyword.trim() || undefined,
    };
    const filename = await exportUpstreamCardsCsv(body);
    ElMessage.success(`CSV 导出成功：${filename}`);
    exportDialogVisible.value = false;
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '导出上游出卡 CSV 失败'));
  } finally {
    exporting.value = false;
  }
}

function reload(): void {
  void loadCards();
}

defineExpose({ reload });

onMounted(() => {
  void Promise.all([loadChannels(), loadCards()]);
});
</script>

<template>
  <div class="vault-stack">
    <!-- 4 张轻量 KPI 卡 -->
    <section class="vault-kpi-grid">
      <div class="vault-kpi-card">
        <div class="vault-kpi-head">
          <span class="vault-kpi-label">累计上游出卡与成本</span>
          <span class="kpi-badge is-green">近 30 日 +{{ toSafeNumber(summary?.last30DaysCount) }} 张</span>
        </div>
        <div class="vault-kpi-main">
          <span class="vault-kpi-val mono-text">{{ totalCards }}</span>
          <span class="vault-kpi-unit">
            张 · 成本 <strong class="mono-text">{{ formatAmount(summary?.totalCostAmount ?? 0) }}</strong>
          </span>
        </div>
        <div class="vault-kpi-sub">
          自动拉卡 {{ toSafeNumber(summary?.autoPulledCount) }} 张 · 人工救急
          {{ toSafeNumber(summary?.manualRescueCount) }} 张
        </div>
      </div>

      <button
        type="button"
        class="vault-kpi-card is-clickable"
        :class="{
          'is-amber-highlight': safeRecyclableCount > 0 || filters.recyclableOnly,
          'is-selected': filters.recyclableOnly,
        }"
        @click="handleClickRecyclableKpi"
      >
        <div class="vault-kpi-head">
          <span class="vault-kpi-label" style="color: #9a3412; font-weight: 600">退款拦截待回收</span>
          <span class="kpi-badge is-orange">
            {{ filters.recyclableOnly ? '已筛选可回收' : '安全可回收' }}
          </span>
        </div>
        <div class="vault-kpi-main">
          <span class="vault-kpi-val is-orange mono-text">{{ safeRecyclableCount }}</span>
          <span class="vault-kpi-unit">
            张 · 货值
            <strong class="mono-text" style="color: #c2410c">
              {{ formatAmount(summary?.safeRecyclableAmount ?? 0) }}
            </strong>
          </span>
        </div>
        <div class="vault-kpi-sub" style="color: #9a3412">
          并发退款拦截 · 从未向买家显密或发邮（点击一键筛选）
        </div>
      </button>

      <div class="vault-kpi-card">
        <div class="vault-kpi-head">
          <span class="vault-kpi-label">上游已核销率（card_status）</span>
          <span class="kpi-badge is-muted">
            {{
              summary?.lastSyncedAt
                ? `${formatShanghaiTime(summary.lastSyncedAt, false).slice(11)} 同步`
                : '待同步'
            }}
          </span>
        </div>
        <div class="vault-kpi-main">
          <span class="vault-kpi-val is-green mono-text">{{ redeemRateText }}</span>
          <span class="vault-kpi-unit">
            {{ toSafeNumber(summary?.redeemedCount) }} / {{ totalCards }} 张
          </span>
        </div>
        <div class="vault-kpi-sub">
          未核销 {{ toSafeNumber(summary?.unusedCount) }} 张 · 直充中
          {{ toSafeNumber(summary?.processingCount) }} 张 · 失败退卡
          {{ toSafeNumber(summary?.failedReturnedCount) }} 张
        </div>
      </div>

      <div class="vault-kpi-card">
        <div class="vault-kpi-head">
          <span class="vault-kpi-label">已回收复用数</span>
        </div>
        <div class="vault-kpi-main">
          <span class="vault-kpi-val is-accent mono-text">
            {{ toSafeNumber(summary?.recycledCount) }}
          </span>
          <span class="vault-kpi-unit">
            张 · 挽回
            <strong class="mono-text">{{ formatAmount(summary?.recycledAmount ?? 0) }}</strong>
          </span>
        </div>
        <div class="vault-kpi-sub">全部原子写入本地库存池 · 0 次重复入库</div>
      </div>
    </section>

    <!-- 主台账卡片 -->
    <el-card shadow="never" class="section-card vault-table-card">
      <!-- 筛选与操作栏 -->
      <div class="vault-toolbar">
        <div class="vault-filter-left">
          <el-select
            v-model="filters.channelId"
            placeholder="全部渠道"
            clearable
            size="small"
            style="width: 155px"
            @change="handleFilterChange"
          >
            <el-option
              v-for="ch in channels"
              :key="ch.id"
              :label="ch.name || ch.id || ''"
              :value="ch.id || ''"
            />
          </el-select>

          <el-select
            v-model="filters.deliveryCategory"
            placeholder="交付态"
            size="small"
            style="width: 148px"
            @change="handleFilterChange"
          >
            <el-option label="交付态：全部" value="ALL" />
            <el-option label="退款拦截留存" value="UNDELIVERED_SAFE" />
            <el-option label="已发买家 · 曾显密" value="DELIVERED_EXPOSED" />
            <el-option label="已回收进本地库" value="RECYCLED" />
          </el-select>

          <el-select
            v-model="filters.redeemStage"
            placeholder="核销态：全部"
            clearable
            size="small"
            style="width: 142px"
            @change="handleFilterChange"
          >
            <el-option label="未核销可用" value="UNUSED_FRESH" />
            <el-option label="失败已退卡" value="UNUSED_RETURNED" />
            <el-option label="官网直充中" value="PROCESSING" />
            <el-option label="已核销成功" value="REDEEMED_SUCCEEDED" />
            <el-option label="已作废" value="DISABLED" />
            <el-option label="待同步" value="UNKNOWN" />
          </el-select>

          <el-input
            v-model="filters.keyword"
            size="small"
            clearable
            placeholder="搜订单号 / 上游单号 / 卡密"
            style="width: 200px"
            @keyup.enter="handleFilterChange"
            @clear="handleFilterChange"
          />

          <div class="recyclable-switch-pill">
            <el-switch
              v-model="filters.recyclableOnly"
              size="small"
              @change="handleFilterChange"
            />
            <span>仅看可回收留存 ({{ safeRecyclableCount }})</span>
          </div>
        </div>

        <div class="vault-filter-right">
          <el-button size="small" :loading="syncingBatch" @click="handleBatchSync">
            批量同步核销态
          </el-button>

          <el-dropdown
            split-button
            size="small"
            type="primary"
            @click="openExportDialog('MASKED_RECON')"
            @command="handleExportCommand"
          >
            导出 CSV
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="MASKED_RECON">
                  对账导出（脱敏 CSV · 默认推荐）
                </el-dropdown-item>
                <el-dropdown-item command="PLAINTEXT_UNDELIVERED" divided>
                  显密导出（仅未交付留存 · 强审计）
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>

      <!-- 安全分级说明条 -->
      <div class="vault-legend-strip">
        <div class="vault-legend-group">
          <span class="legend-item">
            <span class="legend-dot" style="background: #15803d" />
            <span><strong>绿标安全回收</strong>：退款拦截留存·从未暴露，复检未核销直入本地池</span>
          </span>
          <span class="legend-item">
            <span class="legend-dot" style="background: #ea580c" />
            <span><strong>橙标谨慎回收</strong>：曾向买家显密，需二次强确认防抢兑</span>
          </span>
        </div>
        <span class="muted-text">
          AES-GCM 隔离存储 · 查看明文与显密导出均强制 no-store 并记入管理员审计日志
        </span>
      </div>

      <!-- 桌面端台账表 -->
      <div class="vault-desktop-table">
        <el-table
          v-loading="loading"
          :data="items"
          border
          style="width: 100%"
          :row-class-name="getVaultRowClass"
        >
          <el-table-column label="订单 / 商品规格" min-width="195">
            <template #default="{ row }">
              <div class="cell-main">
                <span class="mono-text" style="font-weight: 700">{{ row.orderNo || '-' }}</span>
                <span
                  class="src-tag"
                  :class="{ 'is-manual': row.sourceType === 'MANUAL_RESCUE' }"
                >
                  {{ getSourceLabel(row.sourceType) }}
                </span>
              </div>
              <div class="cell-sub">
                {{ [row.productName, row.specName].filter(Boolean).join(' · ') || '-' }}
              </div>
            </template>
          </el-table-column>

          <el-table-column label="上游渠道 / 单号与成本" min-width="190">
            <template #default="{ row }">
              <div class="cell-main">
                <span>{{ row.channelName || '人工渠道' }}</span>
                <span class="cost-num mono-text">
                  {{ formatAmount(row.actualCostPrice, row.currency || 'CNY') }}
                </span>
              </div>
              <div class="cell-muted mono-text">
                {{ row.upstreamOrderId || '-' }}
                <template v-if="row.createdAt">
                  · {{ formatShanghaiTime(row.createdAt, false).slice(5) }}
                </template>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="脱敏卡密（按需显密）" min-width="215">
            <template #default="{ row }">
              <div class="code-box">
                <span class="code-mask mono-text">{{ row.codeMask || '****' }}</span>
                <button
                  type="button"
                  class="eye-btn"
                  title="查看明文（记入审计日志）"
                  :disabled="revealingRowId === row.id"
                  @click="handleReveal(row)"
                >
                  <svg
                    width="13"
                    height="13"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2"
                  >
                    <path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z" />
                    <circle cx="12" cy="12" r="3" />
                  </svg>
                </button>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="交付与暴露态" min-width="175">
            <template #default="{ row }">
              <span class="status-pill" :class="getDeliveryMeta(row).cls">
                <span class="dot" />{{ getDeliveryMeta(row).label }}
              </span>
              <div
                class="cell-muted"
                :style="getDeliveryMeta(row).subColor ? { color: getDeliveryMeta(row).subColor } : undefined"
              >
                {{ getDeliveryMeta(row).sub }}
              </div>
            </template>
          </el-table-column>

          <el-table-column label="上游核销态（实时）" min-width="180">
            <template #default="{ row }">
              <span class="status-pill" :class="getStageMeta(row).cls">
                <span class="dot" />{{ getStageMeta(row).label }}
              </span>
              <div class="cell-muted" :class="{ 'mono-text': getStageMeta(row).isMonoSub }">
                {{ getStageMeta(row).sub }}
              </div>
            </template>
          </el-table-column>

          <el-table-column label="回收与操作" width="160" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <button
                  v-if="row.recycleEligibility === 'SAFE_RECYCLABLE'"
                  type="button"
                  class="act-btn is-recycle-safe"
                  @click="openRecycleDialog(row)"
                >
                  一键回收
                </button>
                <button
                  v-else-if="row.recycleEligibility === 'CAUTION_EXPOSED'"
                  type="button"
                  class="act-btn is-recycle-warn"
                  @click="openRecycleDialog(row)"
                >
                  谨慎回收
                </button>
                <el-tooltip
                  v-else-if="row.recycleEligibility === 'RECYCLED'"
                  content="该记录已回收至本地库存池，幂等锁定不可重复回收"
                  placement="top"
                >
                  <button type="button" class="act-btn is-disabled" disabled>已回收</button>
                </el-tooltip>
                <el-tooltip
                  v-else
                  :content="row.recycleBlockReason || '当前上游核销态禁止回收'"
                  placement="top"
                >
                  <button type="button" class="act-btn is-disabled" disabled>禁回收</button>
                </el-tooltip>

                <button
                  type="button"
                  class="act-btn is-ghost"
                  :disabled="syncingRowId === row.id || row.recycleEligibility === 'RECYCLED'"
                  @click="handleSyncSingle(row)"
                >
                  {{ syncingRowId === row.id ? '...' : '查状态' }}
                </button>
              </div>
            </template>
          </el-table-column>

          <template #empty>
            <el-empty
              :description="filters.recyclableOnly ? '当前暂无退款拦截待回收卡密' : '暂无上游出卡台账记录'"
              :image-size="60"
            />
          </template>
        </el-table>
      </div>

      <!-- 移动端卡片流（<=768px） -->
      <div v-loading="loading" class="vault-mobile-cards">
        <el-empty
          v-if="!loading && items.length === 0"
          :description="filters.recyclableOnly ? '当前暂无可回收留存卡密' : '暂无上游出卡记录'"
          :image-size="56"
        />

        <article
          v-for="row in items"
          :key="row.id || row.orderNo"
          class="m-vault-card"
          :class="{ 'is-safe': row.recycleEligibility === 'SAFE_RECYCLABLE' }"
        >
          <div class="m-card-top">
            <span class="mono-text" style="font-weight: 700; font-size: 12px">
              {{ row.orderNo || '-' }}
            </span>
            <div class="m-card-badges">
              <span class="status-pill is-compact" :class="getDeliveryMeta(row).cls">
                {{ getDeliveryMeta(row).label }}
              </span>
              <span class="status-pill is-compact" :class="getStageMeta(row).cls">
                {{ getStageMeta(row).label }}
              </span>
            </div>
          </div>

          <div class="m-card-prod">
            <span class="m-prod-name">
              {{ [row.productName, row.specName].filter(Boolean).join(' · ') || '-' }}
            </span>
            <span class="cost-num mono-text">
              {{ formatAmount(row.actualCostPrice, row.currency || 'CNY') }}
            </span>
          </div>

          <div class="m-card-meta">
            {{ row.channelName || '人工渠道' }} · {{ getSourceLabel(row.sourceType) }}
            <template v-if="row.createdAt">
              · {{ formatShanghaiTime(row.createdAt, false).slice(5) }}
            </template>
          </div>

          <div class="m-code-bar">
            <span class="code-mask mono-text">{{ row.codeMask || '****' }}</span>
            <button
              type="button"
              class="m-eye-link"
              :disabled="revealingRowId === row.id"
              @click="handleReveal(row)"
            >
              查明文
            </button>
          </div>

          <div class="m-card-foot">
            <span
              class="m-card-hint"
              :class="{ 'mono-text': getStageMeta(row).isMonoSub }"
              :style="getDeliveryMeta(row).subColor ? { color: getDeliveryMeta(row).subColor } : undefined"
            >
              {{ row.upstreamRedeemEmail ? `核销邮箱：${row.upstreamRedeemEmail}` : getDeliveryMeta(row).sub }}
            </span>
            <div class="row-actions">
              <button
                v-if="row.recycleEligibility === 'SAFE_RECYCLABLE'"
                type="button"
                class="act-btn is-recycle-safe"
                @click="openRecycleDialog(row)"
              >
                一键回收
              </button>
              <button
                v-else-if="row.recycleEligibility === 'CAUTION_EXPOSED'"
                type="button"
                class="act-btn is-recycle-warn"
                @click="openRecycleDialog(row)"
              >
                谨慎回收
              </button>
              <button
                v-else
                type="button"
                class="act-btn is-disabled"
                disabled
              >
                {{ row.recycleEligibility === 'RECYCLED' ? '已回收' : '禁回收' }}
              </button>
            </div>
          </div>
        </article>
      </div>

      <!-- 分页 -->
      <div class="pager-row">
        <el-pagination
          background
          layout="total, prev, pager, next"
          :current-page="page"
          :page-size="pageSize"
          :total="total"
          @current-change="
            (next: number) => {
              page = next;
              loadCards();
            }
          "
        />
      </div>
    </el-card>

    <!-- 明文查看弹窗 -->
    <el-dialog
      v-model="revealDialogVisible"
      title="查看上游卡密明文（审计留痕）"
      width="480px"
    >
      <div v-if="revealResult" class="reveal-dialog-body">
        <div class="kv-row">
          <span class="muted-text">关联订单</span>
          <strong class="mono-text">{{ revealResult.orderNo || '-' }}</strong>
        </div>
        <div class="kv-row">
          <span class="muted-text">是否曾向买家暴露</span>
          <el-tag size="small" :type="revealResult.exposedToBuyer ? 'warning' : 'success'">
            {{ revealResult.exposedToBuyer ? '曾显密 / 已发邮' : '从未暴露（干净留存）' }}
          </el-tag>
        </div>
        <div class="reveal-code-box">
          <div class="muted-text" style="margin-bottom: 6px">解密明文（Cache-Control: no-store）</div>
          <div class="reveal-code-val mono-text">{{ revealResult.code || '-' }}</div>
        </div>
        <div v-if="revealResult.redeemUrlOverride" class="kv-row">
          <span class="muted-text">专属兑换页</span>
          <span class="mono-text" style="word-break: break-all">{{ revealResult.redeemUrlOverride }}</span>
        </div>
        <div class="muted-text">
          本次解密查看已记入管理员审计日志（UPSTREAM_CARD_REVEAL），请勿截图或粘贴至公共频道。
        </div>
      </div>
      <template #footer>
        <el-button @click="revealDialogVisible = false">关闭</el-button>
        <el-button type="primary" @click="handleCopyRevealedCode">复制明文</el-button>
      </template>
    </el-dialog>

    <!-- 弹窗 ①：一键回收至本地卡密池 -->
    <el-dialog
      v-model="recycleDialogVisible"
      title="一键回收至本地卡密池"
      width="560px"
      destroy-on-close
    >
      <div v-if="recycleTarget" class="dlg-stack">
        <div class="dlg-summary-strip">
          <div>
            <div class="sum-k">关联订单 / 渠道</div>
            <div class="sum-v mono-text">
              {{ recycleTarget.orderNo || '-' }} · {{ recycleTarget.channelName || '人工' }}
            </div>
          </div>
          <div>
            <div class="sum-k">脱敏卡密</div>
            <div class="sum-v mono-text">{{ recycleTarget.codeMask || '****' }}</div>
          </div>
          <div>
            <div class="sum-k">实际进货成本</div>
            <div class="sum-v mono-text" style="color: #9a5b13">
              {{ formatAmount(recycleTarget.actualCostPrice, recycleTarget.currency || 'CNY') }}
            </div>
          </div>
        </div>

        <!-- 上游实时复检绿条 -->
        <div class="live-check-ok">
          <span class="check-icon">✓</span>
          <div>
            <div class="check-title">
              回收提交前强制过上游 card_status 实时复检（幂等防重 · 限回收 1 次）
            </div>
            <div class="check-desc">
              后端将在入池前实时回查上游核销态：若上游返回已核销、直充中、作废或接口异常，系统将 fail-closed 硬拦截；通过后以
              <span class="mono-text">code_hash</span> 唯一约束原子写入本地池并锁定原记录。
            </div>
          </div>
        </div>

        <el-form label-position="top">
          <el-form-item label="目标本地规格库存池（已自动匹配原订单规格）" required>
            <el-select
              v-model="recycleForm.targetPoolId"
              placeholder="请选择要写入的本地卡密库存池"
              style="width: 100%"
            >
              <el-option
                v-for="pool in pools"
                :key="pool.id"
                :label="`${pool.name || pool.id}（当前可用 ${pool.availableCount ?? 0} 张）`"
                :value="pool.id || ''"
              />
            </el-select>
          </el-form-item>

          <el-form-item style="margin-bottom: 8px">
            <el-checkbox v-model="recycleForm.autoFulfillBackorders">
              入库后自动按付款顺序补发待补货订单
            </el-checkbox>
            <div class="muted-text" style="width: 100%; line-height: 1.45">
              勾选后若该规格池存在缺货待发订单将自动补发；取消勾选则仅写入可用库存。
            </div>
          </el-form-item>
        </el-form>

        <!-- 曾暴露卡密红色高危抢兑警示区 -->
        <div v-if="isRecycleExposedRisk" class="high-risk-banner" style="margin-bottom: 0">
          <div class="high-risk-banner-title">
            ⚠ 高危暴露强警示：该卡密曾向原买家显密或发送卡密邮件
          </div>
          <div style="font-size: 12px; line-height: 1.5; margin-bottom: 10px">
            尽管上游当前显示「未核销」，但原买家手里仍可能留存明文卡密。若放入本地自动发卡池二次售卖，存在原买家抢先核销导致下一位买家客诉的风险。
          </div>
          <div class="high-risk-confirm-box">
            <el-checkbox v-model="recycleForm.confirmExposedRisk">
              <span style="color: #991b1b; font-weight: 700">
                我已与原买家确认退款弃用，充分知晓抢兑风险，确认回收并写入本地库存池
              </span>
            </el-checkbox>
          </div>
        </div>

        <div v-else class="clean-safe-tip">
          <strong style="color: #15803d">安全留存确认：</strong>
          该卡密为「退款拦截留存 · 从未暴露」干净卡，从未向原买家显密且未发卡密邮件，复检未核销后即可直接安全入池。
        </div>
      </div>

      <template #footer>
        <div class="dlg-footer-bar">
          <span class="muted-text">操作将记录 <span class="mono-text">RECYCLE_UPSTREAM_CARD</span> 审计日志</span>
          <div style="display: flex; gap: 8px">
            <el-button @click="recycleDialogVisible = false">取消</el-button>
            <el-button
              :type="isRecycleExposedRisk ? 'danger' : 'primary'"
              :disabled="!canSubmitRecycle"
              :loading="recycling"
              @click="handleSubmitRecycle"
            >
              确认回收并入池
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>

    <!-- 弹窗 ②：分级导出 CSV 与显密审计 -->
    <el-dialog
      v-model="exportDialogVisible"
      title="分级导出 CSV 与显密审计"
      width="560px"
      destroy-on-close
    >
      <div class="dlg-stack">
        <div class="scope-bar">
          <span>当前筛选命中：<strong class="mono-text">{{ total }}</strong> 条记录</span>
          <span>
            其中未交付留存 / 未回收：
            <strong class="mono-text" style="color: #c2410c">{{ safeRecyclableCount }}</strong> 条
          </span>
        </div>

        <div
          class="export-mode-card"
          :class="{ 'is-selected': exportForm.mode === 'MASKED_RECON' }"
          @click="exportForm.mode = 'MASKED_RECON'"
        >
          <span class="radio-dot" />
          <div class="mode-content">
            <div class="mode-head">
              <span class="mode-title">脱敏对账导出（默认推荐）</span>
              <span class="mode-tag is-safe">零明文泄露</span>
            </div>
            <div class="mode-desc">
              适用于日常算账、核对上游进货成本与售后排查核销状态。卡密列严格保持掩码脱敏，无需填写审计原因。
            </div>
          </div>
        </div>

        <div
          class="export-mode-card"
          :class="{ 'is-selected': exportForm.mode === 'PLAINTEXT_UNDELIVERED' }"
          @click="exportForm.mode = 'PLAINTEXT_UNDELIVERED'"
        >
          <span class="radio-dot" />
          <div class="mode-content">
            <div class="mode-head">
              <span class="mode-title">显密导出（仅导出未交付 / 未回收明文）</span>
              <span class="mode-tag is-high">二次强确认 · 强制审计</span>
            </div>
            <div class="mode-desc">
              后端机械过滤已发买家与已回收记录，仅解密导出「退款拦截留存」明文卡密用于自用或线下迁移；下载响应强制附加
              <span class="mono-text">Cache-Control: no-store, private</span>。
            </div>
          </div>
        </div>

        <template v-if="isPlaintextExport">
          <el-form label-position="top">
            <el-form-item label="显密导出原因（写入管理员审计日志，至少 6 字）" required>
              <el-input
                v-model="exportForm.reason"
                placeholder="如：退款拦截留存卡密核对与线下安全备份"
                maxlength="120"
                show-word-limit
              />
            </el-form-item>
          </el-form>

          <el-checkbox v-model="exportForm.confirmedCustody">
            我确认妥善保管导出的明文 CSV 文件，用后及时清理本地副本
          </el-checkbox>

          <div class="audit-preview mono-text">
            <div class="audit-preview-head">
              <span>AUDIT LOG PREVIEW · 即将写入</span>
              <span>HTTP no-store</span>
            </div>
            <div>
              actor={{ authState.admin?.username || 'admin' }} · action=EXPORT_UPSTREAM_PLAINTEXT ·
              scope=UNDELIVERED_ONLY
            </div>
            <div>
              safeMatched={{ safeRecyclableCount }} · reason="{{ exportForm.reason.trim() || '待填写（>=6 字）' }}"
            </div>
          </div>
        </template>
      </div>

      <template #footer>
        <div class="dlg-footer-bar">
          <span class="muted-text">全列防 CSV 公式注入 · UTF-8 BOM 适配 Excel</span>
          <div style="display: flex; gap: 8px">
            <el-button @click="exportDialogVisible = false">取消</el-button>
            <el-button
              type="primary"
              :disabled="!canSubmitExport"
              :loading="exporting"
              @click="handleSubmitExport"
            >
              {{ isPlaintextExport ? `确认显密导出（${safeRecyclableCount} 条）` : '导出脱敏对账 CSV' }}
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.vault-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.vault-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.vault-kpi-card {
  text-align: left;
  font-family: inherit;
  background: var(--admin-bg-surface);
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  padding: 13px 15px;
  box-shadow: 0 1px 2px rgba(28, 25, 23, 0.03);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.vault-kpi-card.is-clickable {
  cursor: pointer;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.vault-kpi-card.is-amber-highlight {
  border-color: #f3c485;
  background: linear-gradient(180deg, #fffdf9 0%, #fdf6ea 100%);
  box-shadow: 0 3px 12px rgba(198, 125, 36, 0.08);
}

.vault-kpi-card.is-selected {
  border-color: #c2410c;
  box-shadow: 0 0 0 2px rgba(234, 88, 12, 0.16);
}

.vault-kpi-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.vault-kpi-label {
  font-size: 12px;
  color: var(--admin-text-muted);
  font-weight: 500;
}

.kpi-badge {
  font-size: 10.5px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: 999px;
  white-space: nowrap;
}

.kpi-badge.is-green {
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

.kpi-badge.is-orange {
  background: #ffedd5;
  color: #c2410c;
  border: 1px solid #fdba74;
}

.kpi-badge.is-muted {
  background: var(--admin-bg-subtle);
  color: var(--admin-text-muted);
  border: 1px solid var(--admin-border);
}

.vault-kpi-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}

.vault-kpi-val {
  font-size: 22px;
  font-weight: 800;
  color: var(--admin-text-primary);
  line-height: 1.15;
}

.vault-kpi-val.is-orange {
  color: #c2410c;
}
.vault-kpi-val.is-green {
  color: #15803d;
}
.vault-kpi-val.is-accent {
  color: var(--admin-accent-dark);
}

.vault-kpi-unit {
  font-size: 12px;
  font-weight: 600;
  color: var(--admin-text-secondary);
}

.vault-kpi-sub {
  font-size: 11.5px;
  color: var(--admin-text-muted);
  line-height: 1.4;
}

.vault-table-card :deep(.el-card__body) {
  padding: 0;
}

.vault-toolbar {
  padding: 13px 16px;
  border-bottom: 1px solid var(--admin-border);
  background: #fffdf9;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.vault-filter-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.vault-filter-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.recyclable-switch-pill {
  height: 28px;
  padding: 0 10px;
  border-radius: 7px;
  border: 1px solid var(--admin-accent-border);
  background: var(--admin-accent-soft);
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12px;
  font-weight: 600;
  color: var(--admin-accent-dark);
  white-space: nowrap;
}

.vault-legend-strip {
  padding: 8px 16px;
  background: #fbf8f2;
  border-bottom: 1px solid #efe8db;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: var(--admin-text-secondary);
}

.vault-legend-group {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.legend-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.vault-desktop-table {
  padding: 12px 16px 0;
}

.vault-table-card .pager-row {
  padding: 0 16px 16px;
}

:deep(.vault-row-safe td) {
  background-color: #f8fdf9 !important;
}

:deep(.vault-row-recycled td) {
  background-color: #faf8f5 !important;
  color: #78716c;
}

.cell-main {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.cell-sub {
  font-size: 12px;
  color: var(--admin-text-secondary);
  margin-top: 2px;
}

.cell-muted {
  font-size: 11.5px;
  color: var(--admin-text-muted);
  margin-top: 2px;
}

.src-tag {
  font-size: 10px;
  font-weight: 600;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--admin-bg-subtle);
  color: var(--admin-text-secondary);
  border: 1px solid var(--admin-border);
}

.src-tag.is-manual {
  background: var(--admin-accent-soft);
  color: var(--admin-accent-dark);
  border-color: var(--admin-accent-border);
}

.cost-num {
  font-weight: 700;
  color: var(--admin-accent-dark);
}

.code-box {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
  border-radius: 7px;
  padding: 3px 7px;
  max-width: 100%;
}

.code-mask {
  font-size: 12px;
  font-weight: 600;
  color: var(--admin-text-primary);
}

.eye-btn {
  width: 22px;
  height: 22px;
  border-radius: 5px;
  border: 1px solid var(--admin-border-strong);
  background: #ffffff;
  color: var(--admin-accent-dark);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  padding: 0;
  flex-shrink: 0;
}

.eye-btn:hover {
  background: var(--admin-accent-soft);
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 11.5px;
  font-weight: 700;
  white-space: nowrap;
}

.status-pill.is-compact {
  padding: 1px 6px;
  font-size: 10.5px;
}

.status-pill.is-green {
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

.status-pill.is-green-solid {
  background: #dcfce7;
  color: #166534;
  border: 1px solid #86efac;
}

.status-pill.is-orange {
  background: #fff7ed;
  color: #c2410c;
  border: 1px solid #fdba74;
}

.status-pill.is-amber {
  background: #fffbeb;
  color: #b45309;
  border: 1px solid #fde68a;
}

.status-pill.is-blue {
  background: #f0f9ff;
  color: #0369a1;
  border: 1px solid #bae6fd;
}

.status-pill.is-gray {
  background: #f5f5f4;
  color: #57534e;
  border: 1px solid #e7e5e4;
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.act-btn {
  height: 26px;
  padding: 0 9px;
  border-radius: 6px;
  font-size: 11.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid transparent;
  cursor: pointer;
  font-family: inherit;
}

.act-btn.is-recycle-safe {
  background: #15803d;
  color: #ffffff;
  border-color: #15803d;
}

.act-btn.is-recycle-safe:hover {
  background: #166534;
}

.act-btn.is-recycle-warn {
  background: #fff7ed;
  color: #c2410c;
  border-color: #fb923c;
}

.act-btn.is-recycle-warn:hover {
  background: #ffedd5;
}

.act-btn.is-disabled {
  background: #f5f5f4;
  color: #a8a29e;
  border-color: #e7e5e4;
  cursor: not-allowed;
}

.act-btn.is-ghost {
  background: #ffffff;
  color: var(--admin-text-secondary);
  border-color: var(--admin-border-strong);
  padding: 0 7px;
}

.act-btn.is-ghost:hover:not(:disabled) {
  background: var(--admin-bg-subtle);
}

.act-btn.is-ghost:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

/* 移动端卡片流（默认桌面端隐藏） */
.vault-mobile-cards {
  display: none;
  padding: 12px;
  flex-direction: column;
  gap: 10px;
}

.m-vault-card {
  background: #ffffff;
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.m-vault-card.is-safe {
  border-color: #bbf7d0;
  background: linear-gradient(180deg, #ffffff 0%, #f7fdf9 100%);
}

.m-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  flex-wrap: wrap;
}

.m-card-badges {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.m-card-prod {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.m-prod-name {
  font-size: 13px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.m-card-meta {
  font-size: 11.5px;
  color: var(--admin-text-muted);
}

.m-code-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
  border-radius: 8px;
  padding: 6px 9px;
}

.m-eye-link {
  border: none;
  background: transparent;
  color: var(--admin-accent-dark);
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  padding: 0;
}

.m-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.m-card-hint {
  font-size: 11.5px;
  color: var(--admin-text-muted);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 弹窗样式 */
.reveal-dialog-body,
.dlg-stack {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.reveal-code-box {
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-accent-border);
  border-radius: 10px;
  padding: 12px 14px;
}

.reveal-code-val {
  font-size: 15px;
  font-weight: 800;
  color: var(--admin-text-primary);
  word-break: break-all;
}

.dlg-summary-strip {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  padding: 11px 13px;
  border-radius: 10px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
}

.sum-k {
  font-size: 11px;
  color: var(--admin-text-muted);
}

.sum-v {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--admin-text-primary);
  margin-top: 2px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.live-check-ok {
  padding: 11px 13px;
  border-radius: 10px;
  background: #ecfdf5;
  border: 1px solid #86efac;
  border-left: 4px solid #15803d;
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.check-icon {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: #15803d;
  color: #ffffff;
  font-size: 12px;
  font-weight: 800;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  margin-top: 1px;
}

.check-title {
  font-size: 12.5px;
  font-weight: 700;
  color: #166534;
}

.check-desc {
  font-size: 11.5px;
  color: #15803d;
  margin-top: 3px;
  line-height: 1.45;
}

.high-risk-confirm-box {
  padding: 8px 11px;
  border-radius: 8px;
  background: #ffffff;
  border: 1px solid #fca5a5;
}

.high-risk-confirm-box :deep(.el-checkbox__label) {
  white-space: normal;
  line-height: 1.45;
}

.clean-safe-tip {
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--admin-bg-subtle);
  border: 1px dashed var(--admin-border-strong);
  font-size: 12px;
  color: var(--admin-text-secondary);
  line-height: 1.5;
}

.scope-bar {
  padding: 10px 13px;
  border-radius: 10px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
  font-size: 12.5px;
  color: var(--admin-text-secondary);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.export-mode-card {
  padding: 12px 14px;
  border-radius: 11px;
  border: 1.5px solid var(--admin-border);
  background: #ffffff;
  display: flex;
  gap: 10px;
  align-items: flex-start;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.export-mode-card.is-selected {
  border-color: var(--admin-accent);
  background: #fffcf6;
  box-shadow: 0 4px 12px rgba(198, 125, 36, 0.08);
}

.radio-dot {
  width: 16px;
  height: 16px;
  border-radius: 50%;
  border: 2px solid var(--admin-border-strong);
  margin-top: 2px;
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.export-mode-card.is-selected .radio-dot {
  border-color: var(--admin-accent);
}

.export-mode-card.is-selected .radio-dot::after {
  content: '';
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--admin-accent);
}

.mode-content {
  flex: 1;
  min-width: 0;
}

.mode-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.mode-title {
  font-size: 13px;
  font-weight: 800;
  color: var(--admin-text-primary);
}

.mode-tag {
  font-size: 10.5px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: 999px;
}

.mode-tag.is-safe {
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

.mode-tag.is-high {
  background: #fef2f2;
  color: #dc2626;
  border: 1px solid #fecaca;
}

.mode-desc {
  font-size: 12px;
  color: var(--admin-text-secondary);
  margin-top: 4px;
  line-height: 1.48;
}

.audit-preview {
  padding: 10px 13px;
  border-radius: 9px;
  background: #1c1917;
  color: #e7dfd3;
  font-size: 11.5px;
  line-height: 1.5;
  word-break: break-all;
}

.audit-preview-head {
  color: #f0b854;
  font-weight: 700;
  margin-bottom: 3px;
  display: flex;
  justify-content: space-between;
}

.dlg-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  width: 100%;
}

@media (max-width: 1100px) {
  .vault-kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .vault-desktop-table,
  .vault-legend-strip {
    display: none;
  }

  .vault-mobile-cards {
    display: flex;
  }

  .dlg-summary-strip {
    grid-template-columns: 1fr;
  }
}
</style>
