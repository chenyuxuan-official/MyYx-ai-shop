<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type {
  AdminOrderDetailVO,
  AdminOrderSummaryVO,
  DailyTrendVO,
  DashboardSummaryVO,
  FulfillmentBreakdownVO,
  SpecStockLevelVO,
  TodoCenterVO,
} from '@shop/api-types';
import {
  confirmOrderPayment,
  getAdminPrivateFileUrl,
  getDashboardSummary,
  getOrderDetail,
  getOrderTodos,
  rejectOrderProof,
  retryOrderFulfillment,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import OrderStatusTags from '../components/OrderStatusTags.vue';
import { navigateTo } from '../router';
import { refreshTopbarStatus } from '../stores/auth';
import {
  createIdempotencyKey,
  formatAmount,
  formatShanghaiTime,
  getProofReviewStatusMeta,
  normalizeFulfillmentType,
  toSafeNumber,
} from '../utils/format';

type TriageGroupKey = 'ALL' | 'PROOF' | 'MANUAL' | 'OOS' | 'ANOMALY';

interface TriageGroupConfig {
  key: Exclude<TriageGroupKey, 'ALL'>;
  title: string;
  desc: string;
  tone: 'amber' | 'blue' | 'red' | 'rose';
  reasons: string[];
}

const TRIAGE_GROUPS: TriageGroupConfig[] = [
  {
    key: 'PROOF',
    title: '人工凭证待核',
    desc: '买家已传转账截图，待核实入账',
    tone: 'amber',
    reasons: ['PROOF_PENDING'],
  },
  {
    key: 'MANUAL',
    title: '人工代充待办',
    desc: '待接单或办理中的人工代充订单',
    tone: 'blue',
    reasons: ['MANUAL_PENDING'],
  },
  {
    key: 'OOS',
    title: '付款后缺货',
    desc: '已付款但卡密池库存不足，需补货重发',
    tone: 'red',
    reasons: ['OUT_OF_STOCK'],
  },
  {
    key: 'ANOMALY',
    title: '异常对账与退款',
    desc: '取消后到账、重复付款、金额不符或失败',
    tone: 'rose',
    reasons: [
      'PAID_AFTER_CANCEL',
      'DUPLICATE_PAYMENT',
      'AMOUNT_MISMATCH',
      'PAYMENT_UNKNOWN',
      'REFUND_FAILED',
      'FULFILLMENT_FAILED',
      'UPSTREAM_INSUFFICIENT_BALANCE',
      'UPSTREAM_IP_FORBIDDEN',
      'UPSTREAM_PRICE_EXCEEDED',
      'UPSTREAM_FULFILL_FAILED',
    ],
  },
];

const ANOMALY_REASONS_PARAM = TRIAGE_GROUPS[3].reasons.join(',');

const summary = ref<DashboardSummaryVO>({});
const todos = ref<TodoCenterVO>({});
const loadingSummary = ref(false);
const loadingTodos = ref(false);
const activeGroup = ref<TriageGroupKey>('ALL');
const page = ref(1);
const pageSize = ref(10);

// 7日趋势悬停索引
const hoveredTrendIndex = ref<number | null>(null);

const dailyTrends = computed<DailyTrendVO[]>(() => summary.value.dailyTrends ?? []);
const fulfillmentBreakdown = computed<FulfillmentBreakdownVO[]>(
  () => summary.value.fulfillmentBreakdown ?? [],
);
const specStockLevels = computed<SpecStockLevelVO[]>(() => summary.value.specStockLevels ?? []);

// ==================== 7日趋势 SVG 计算 ====================
const TREND_W = 560;
const TREND_H = 196;
const PAD_L = 44;
const PAD_R = 18;
const PAD_T = 18;
const PAD_B = 30;
const PLOT_W = TREND_W - PAD_L - PAD_R;
const PLOT_H = TREND_H - PAD_T - PAD_B;

interface TrendPoint {
  index: number;
  date: string;
  shortDate: string;
  paidAmountYuan: number;
  paidAmountText: string;
  paidOrderCount: number;
  totalOrderCount: number;
  x: number;
  revenueY: number;
  barX: number;
  barY: number;
  barW: number;
  barH: number;
  hitX: number;
  hitW: number;
}

const trendChart = computed(() => {
  const list = dailyTrends.value;
  if (list.length === 0) {
    return {
      points: [] as TrendPoint[],
      polyline: '',
      areaPath: '',
      maxRevenue: 0,
      maxOrders: 0,
      yTicks: [0, 0, 0, 0],
    };
  }

  const revenues = list.map((d) =>
    d.paidAmountCents !== undefined ? d.paidAmountCents / 100 : toSafeNumber(d.paidAmount),
  );
  const orders = list.map((d) => d.paidOrderCount ?? 0);
  const maxRevenue = Math.max(...revenues, 1);
  const maxOrders = Math.max(...orders, 1);
  const slotW = PLOT_W / list.length;
  const barW = Math.min(26, Math.max(12, slotW * 0.36));

  const points: TrendPoint[] = list.map((item, idx) => {
    const rev = revenues[idx];
    const ord = orders[idx];
    const x = PAD_L + slotW * idx + slotW / 2;
    const revenueY = PAD_T + PLOT_H - (rev / maxRevenue) * (PLOT_H - 6);
    const barH = ord > 0 ? Math.max(4, (ord / maxOrders) * (PLOT_H * 0.65)) : 0;
    const barY = PAD_T + PLOT_H - barH;
    const dateStr = item.date ?? '';
    return {
      index: idx,
      date: dateStr,
      shortDate: dateStr.length >= 10 ? dateStr.slice(5, 10) : dateStr,
      paidAmountYuan: rev,
      paidAmountText: formatAmount(item.paidAmount ?? rev),
      paidOrderCount: ord,
      totalOrderCount: item.totalOrderCount ?? 0,
      x,
      revenueY,
      barX: x - barW / 2,
      barY,
      barW,
      barH,
      hitX: PAD_L + slotW * idx,
      hitW: slotW,
    };
  });

  const polyline = points.map((p) => `${p.x.toFixed(1)},${p.revenueY.toFixed(1)}`).join(' ');
  const first = points[0];
  const last = points[points.length - 1];
  const baseY = PAD_T + PLOT_H;
  const areaPath =
    points.length > 0
      ? `M ${first.x.toFixed(1)} ${baseY} ` +
        points.map((p) => `L ${p.x.toFixed(1)} ${p.revenueY.toFixed(1)}`).join(' ') +
        ` L ${last.x.toFixed(1)} ${baseY} Z`
      : '';

  const yTicks = [0, 0.33, 0.66, 1].map((ratio) => Math.round(maxRevenue * ratio));

  return { points, polyline, areaPath, maxRevenue, maxOrders, yTicks };
});

const activeTrendPoint = computed<TrendPoint | null>(() => {
  const pts = trendChart.value.points;
  if (pts.length === 0) return null;
  if (hoveredTrendIndex.value !== null && pts[hoveredTrendIndex.value]) {
    return pts[hoveredTrendIndex.value];
  }
  return pts[pts.length - 1];
});

// ==================== 发货方式占比 Donut 计算 ====================
interface BreakdownDisplayItem {
  key: 'VOUCHER' | 'UPSTREAM_API' | 'MANUAL';
  label: string;
  color: string;
  totalOrderCount: number;
  paidOrderCount: number;
  paidAmountText: string;
  percent: number;
}

const breakdownItems = computed<BreakdownDisplayItem[]>(() => {
  const map = new Map<'VOUCHER' | 'UPSTREAM_API' | 'MANUAL', FulfillmentBreakdownVO>();
  for (const item of fulfillmentBreakdown.value) {
    const normalized = normalizeFulfillmentType(item.fulfillmentType);
    if (normalized) {
      map.set(normalized, item);
    }
  }
  const voucher = map.get('VOUCHER');
  const upstream = map.get('UPSTREAM_API');
  const manual = map.get('MANUAL');
  const vCount = voucher?.totalOrderCount ?? 0;
  const uCount = upstream?.totalOrderCount ?? 0;
  const mCount = manual?.totalOrderCount ?? 0;
  const sum = vCount + uCount + mCount;
  const vPct = sum > 0 ? Math.round((vCount / sum) * 100) : 0;
  const uPct = sum > 0 ? Math.round((uCount / sum) * 100) : 0;
  const mPct = sum > 0 ? Math.max(0, 100 - vPct - uPct) : 0;

  return [
    {
      key: 'VOUCHER',
      label: voucher?.label || '自动发卡',
      color: '#c67d24',
      totalOrderCount: vCount,
      paidOrderCount: voucher?.paidOrderCount ?? 0,
      paidAmountText: formatAmount(voucher?.paidAmount ?? (voucher?.paidAmountCents ?? 0) / 100),
      percent: vPct,
    },
    {
      key: 'UPSTREAM_API',
      label: upstream?.label || '上游自动发卡',
      color: '#15803d',
      totalOrderCount: uCount,
      paidOrderCount: upstream?.paidOrderCount ?? 0,
      paidAmountText: formatAmount(upstream?.paidAmount ?? (upstream?.paidAmountCents ?? 0) / 100),
      percent: uPct,
    },
    {
      key: 'MANUAL',
      label: manual?.label || '人工代充',
      color: '#f59e0b',
      totalOrderCount: mCount,
      paidOrderCount: manual?.paidOrderCount ?? 0,
      paidAmountText: formatAmount(manual?.paidAmount ?? (manual?.paidAmountCents ?? 0) / 100),
      percent: mPct,
    },
  ];
});

const breakdownTotalOrders = computed(() =>
  breakdownItems.value.reduce((acc, item) => acc + item.totalOrderCount, 0),
);

const DONUT_R = 52;
const DONUT_C = 2 * Math.PI * DONUT_R;

const donutSegments = computed(() => {
  const total = breakdownTotalOrders.value;
  if (total <= 0) return [];
  let offset = 0;
  return breakdownItems.value.map((item) => {
    const length = (item.totalOrderCount / total) * DONUT_C;
    const seg = {
      key: item.key,
      color: item.color,
      dashArray: `${length.toFixed(2)} ${(DONUT_C - length).toFixed(2)}`,
      dashOffset: (-offset).toFixed(2),
    };
    offset += length;
    return seg;
  });
});

// ==================== 规格库存水位条 ====================
function getStockLevelMeta(level?: string): {
  label: string;
  barColor: string;
  tagType: 'danger' | 'warning' | 'success';
  cardClass: string;
} {
  if (level === 'EMPTY') {
    return { label: '已售罄', barColor: '#ef4444', tagType: 'danger', cardClass: 'is-empty' };
  }
  if (level === 'LOW') {
    return { label: '低库存', barColor: '#f59e0b', tagType: 'warning', cardClass: 'is-low' };
  }
  return { label: '库存充足', barColor: '#10b981', tagType: 'success', cardClass: 'is-healthy' };
}

function getStockBarWidth(item: SpecStockLevelVO): string {
  const avail = item.availableCount ?? 0;
  if (avail <= 0) return '4%';
  const threshold = Math.max(item.lowStockThreshold ?? 5, 1);
  const fullScale = Math.max(threshold * 3, avail, 10);
  const pct = Math.min(100, Math.max(8, Math.round((avail / fullScale) * 100)));
  return `${pct}%`;
}

// ==================== 待处理分流与列表 ====================
const reasonCountsMap = computed<Record<string, number>>(
  () => todos.value.reasonCounts ?? summary.value.attentionByReason ?? {},
);

function getGroupCount(group: TriageGroupConfig): number {
  return group.reasons.reduce((sum, reason) => sum + (reasonCountsMap.value[reason] ?? 0), 0);
}

const totalAttentionCount = computed<number>(
  () => todos.value.totalAttentionCount ?? summary.value.pendingAttentionCount ?? 0,
);

const displayedTodoRecords = computed<AdminOrderSummaryVO[]>(
  () => todos.value.orders?.records ?? [],
);

const displayedTodoTotal = computed<number>(() => toSafeNumber(todos.value.orders?.total));

async function loadSummary(): Promise<void> {
  loadingSummary.value = true;
  try {
    summary.value = await getDashboardSummary();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载运营总览失败'));
  } finally {
    loadingSummary.value = false;
  }
}

async function loadTodos(): Promise<void> {
  loadingTodos.value = true;
  try {
    let attentionReason: string | undefined;
    let queryPage = page.value;
    let queryPageSize = pageSize.value;

    if (activeGroup.value === 'PROOF') {
      attentionReason = 'PROOF_PENDING';
    } else if (activeGroup.value === 'MANUAL') {
      attentionReason = 'MANUAL_PENDING';
    } else if (activeGroup.value === 'OOS') {
      attentionReason = 'OUT_OF_STOCK';
    } else if (activeGroup.value === 'ANOMALY') {
      attentionReason = ANOMALY_REASONS_PARAM;
    }

    todos.value = await getOrderTodos({
      attentionReason,
      page: queryPage,
      pageSize: queryPageSize,
    });
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载待处理队列失败'));
  } finally {
    loadingTodos.value = false;
  }
}

async function refreshAll(): Promise<void> {
  await Promise.all([loadSummary(), loadTodos(), refreshTopbarStatus()]);
}

function toggleGroup(groupKey: Exclude<TriageGroupKey, 'ALL'>): void {
  activeGroup.value = activeGroup.value === groupKey ? 'ALL' : groupKey;
  page.value = 1;
  void loadTodos();
}

function resetGroupFilter(): void {
  if (activeGroup.value === 'ALL') return;
  activeGroup.value = 'ALL';
  page.value = 1;
  void loadTodos();
}

function handlePageChange(nextPage: number): void {
  page.value = nextPage;
  void loadTodos();
}

function goHandleManualOrder(row: AdminOrderSummaryVO): void {
  navigateTo('/orders', {
    query: {
      fulfillmentType: 'MANUAL',
      workOrderId: row.manualWorkOrderId || undefined,
      orderNo: row.manualWorkOrderId ? undefined : row.orderNo,
    },
  });
}

async function handleQuickRetryFulfillment(order: AdminOrderSummaryVO): Promise<void> {
  if (!order.orderNo) return;
  try {
    await ElMessageBox.confirm(
      `确认为订单 ${order.orderNo} 手动重试发卡？`,
      '重试发卡确认',
      { type: 'warning', confirmButtonText: '确认重试', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  try {
    await retryOrderFulfillment(order.orderNo);
    ElMessage.success('已触发重试发卡');
    await refreshAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '重试发卡失败'));
  }
}

// ==================== 行内凭证审单弹窗 ====================
const proofDialogVisible = ref(false);
const proofDialogLoading = ref(false);
const proofActionLoading = ref(false);
const proofDetail = ref<AdminOrderDetailVO | null>(null);
const proofForm = reactive({
  channelTradeNo: '',
  note: '',
  rejectReason: '',
});

const latestProof = computed(() => {
  const list = proofDetail.value?.proofs ?? [];
  return list.length > 0 ? list[0] : null;
});

async function openProofReview(orderNo?: string): Promise<void> {
  if (!orderNo) return;
  proofDialogVisible.value = true;
  proofDialogLoading.value = true;
  proofDetail.value = null;
  proofForm.channelTradeNo = '';
  proofForm.note = '';
  proofForm.rejectReason = '';
  try {
    const detail = await getOrderDetail(orderNo);
    proofDetail.value = detail;
    proofForm.channelTradeNo = detail.proofs?.[0]?.payerTradeNo ?? '';
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载凭证详情失败'));
    proofDialogVisible.value = false;
  } finally {
    proofDialogLoading.value = false;
  }
}

async function submitConfirmPayment(): Promise<void> {
  const order = proofDetail.value?.order;
  if (!order?.orderNo) return;
  const triggerHint =
    order.fulfillmentType === 'MANUAL'
      ? '确认后将自动生成人工代充工单'
      : '确认后将立即扣减卡密池并发卡发送邮件';
  try {
    await ElMessageBox.confirm(
      `应付金额：${formatAmount(order.totalAmount, order.currency)}。${triggerHint}，确认已实收到账？`,
      '二次确认到账',
      { type: 'warning', confirmButtonText: '确认已到账', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  proofActionLoading.value = true;
  try {
    await confirmOrderPayment(
      order.orderNo,
      {
        channelTradeNo: proofForm.channelTradeNo.trim() || undefined,
        note: proofForm.note.trim() || undefined,
      },
      createIdempotencyKey('confirm-pay'),
    );
    ElMessage.success('已确认到账并触发发货');
    proofDialogVisible.value = false;
    await refreshAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '确认到账失败'));
  } finally {
    proofActionLoading.value = false;
  }
}

async function submitRejectProof(): Promise<void> {
  const order = proofDetail.value?.order;
  if (!order?.orderNo) return;
  if (!proofForm.rejectReason.trim()) {
    ElMessage.warning('驳回凭证必须填写明确原因');
    return;
  }
  proofActionLoading.value = true;
  try {
    await rejectOrderProof(order.orderNo, { reason: proofForm.rejectReason.trim() });
    ElMessage.success('已驳回付款凭证');
    proofDialogVisible.value = false;
    await refreshAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '驳回凭证失败'));
  } finally {
    proofActionLoading.value = false;
  }
}

onMounted(() => {
  void refreshAll();
});
</script>

<template>
  <div class="page-stack">
    <!-- 1. 顶部 4 张可视化 KPI 卡片 -->
    <div v-loading="loadingSummary" class="kpi-grid">
      <button
        type="button"
        class="kpi-card kpi-emerald"
        @click="navigateTo('/orders', { query: { paymentStatus: 'PAID' } })"
      >
        <div class="kpi-top">
          <span class="kpi-label">今日实收</span>
          <span class="kpi-icon is-emerald" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <circle cx="12" cy="12" r="9" />
              <path d="M9.5 9.5L12 12l2.5-2.5M9 13h6M9 16h6M12 12v6" stroke-linecap="round" />
            </svg>
          </span>
        </div>
        <div class="kpi-value">{{ formatAmount(summary.todayPaidRevenue ?? '0.00') }}</div>
        <div class="kpi-footer">
          <span class="kpi-sub">累计实收 {{ formatAmount(summary.totalPaidRevenue ?? '0.00') }}</span>
          <span class="kpi-arrow">已付订单 →</span>
        </div>
      </button>

      <button type="button" class="kpi-card kpi-blue" @click="navigateTo('/orders')">
        <div class="kpi-top">
          <span class="kpi-label">今日已付 / 总订单</span>
          <span class="kpi-icon is-blue" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <rect x="4" y="3" width="16" height="18" rx="2" />
              <path d="M8 8h8M8 12h8M8 16h5" stroke-linecap="round" />
            </svg>
          </span>
        </div>
        <div class="kpi-value">
          {{ summary.todayPaidOrderCount ?? 0 }}
          <span class="kpi-slash">/ {{ summary.todayOrderCount ?? 0 }}</span>
        </div>
        <div class="kpi-footer">
          <span class="kpi-sub">累计已付 {{ summary.totalPaidOrderCount ?? 0 }} 单</span>
          <span class="kpi-arrow">全部订单 →</span>
        </div>
      </button>

      <button
        type="button"
        class="kpi-card"
        :class="(summary.pendingAttentionCount ?? 0) > 0 ? 'kpi-danger' : 'kpi-neutral'"
        @click="navigateTo('/orders', { query: { needsAttention: 'true' } })"
      >
        <div class="kpi-top">
          <span class="kpi-label">待处理异常</span>
          <span
            class="kpi-icon"
            :class="(summary.pendingAttentionCount ?? 0) > 0 ? 'is-danger' : 'is-neutral'"
            aria-hidden="true"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path
                d="M12 3L2.8 19a1.2 1.2 0 001 1.8h16.4a1.2 1.2 0 001-1.8L12 3z"
                stroke-linejoin="round"
              />
              <path d="M12 9v5M12 17h.01" stroke-linecap="round" />
            </svg>
          </span>
        </div>
        <div class="kpi-value">{{ summary.pendingAttentionCount ?? 0 }}</div>
        <div class="kpi-footer">
          <span class="kpi-sub">
            待发通知 {{ summary.pendingOutboxCount ?? 0 }} · 发送异常
            {{ summary.failedOutboxCount ?? 0 }}
          </span>
          <span class="kpi-arrow">查看异常 →</span>
        </div>
      </button>

      <button
        type="button"
        class="kpi-card"
        :class="(summary.lowStockPoolCount ?? 0) > 0 ? 'kpi-warning' : 'kpi-neutral'"
        @click="navigateTo('/vouchers', { query: { lowStockOnly: 'true' } })"
      >
        <div class="kpi-top">
          <span class="kpi-label">低库存卡密池</span>
          <span
            class="kpi-icon"
            :class="(summary.lowStockPoolCount ?? 0) > 0 ? 'is-warning' : 'is-neutral'"
            aria-hidden="true"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M12 3l9 4.5-9 4.5-9-4.5L12 3z" stroke-linejoin="round" />
              <path d="M3 12l9 4.5 9-4.5M3 16.5L12 21l9-4.5" stroke-linecap="round" />
            </svg>
          </span>
        </div>
        <div class="kpi-value">{{ summary.lowStockPoolCount ?? 0 }}</div>
        <div class="kpi-footer">
          <span class="kpi-sub">
            {{ (summary.lowStockPoolCount ?? 0) > 0 ? '建议及时补货防缺货' : '当前各卡密池水位正常' }}
          </span>
          <span class="kpi-arrow">去补货 →</span>
        </div>
      </button>
    </div>

    <!-- 2. 中部原生 SVG/CSS 可视化看板 -->
    <div v-loading="loadingSummary" class="charts-top-grid">
      <!-- ① 近 7 天营收与订单趋势图 -->
      <el-card shadow="never" class="section-card chart-card">
        <template #header>
          <div class="card-toolbar">
            <div>
              <span class="card-title">近 7 天营收与订单趋势</span>
              <span class="muted-text" style="margin-left: 8px">悬停查看每日明细</span>
            </div>
            <el-button text size="small" type="primary" @click="navigateTo('/orders')">
              查看订单 →
            </el-button>
          </div>
        </template>

        <div v-if="trendChart.points.length > 0" class="trend-wrap">
          <div class="trend-meta-bar">
            <div class="trend-legend">
              <span class="legend-item">
                <i class="legend-line" />
                实收金额
              </span>
              <span class="legend-item">
                <i class="legend-bar" />
                已付订单数
              </span>
            </div>
            <div v-if="activeTrendPoint" class="trend-hover-pill">
              <span class="hover-date">{{ activeTrendPoint.date }}</span>
              <span>
                实收 <strong>{{ activeTrendPoint.paidAmountText }}</strong>
              </span>
              <span>
                已付 <strong>{{ activeTrendPoint.paidOrderCount }}</strong> / 总
                {{ activeTrendPoint.totalOrderCount }} 单
              </span>
            </div>
          </div>

          <svg
            :viewBox="`0 0 ${TREND_W} ${TREND_H}`"
            class="trend-svg"
            role="img"
            aria-label="近 7 天营收与订单趋势图"
            @mouseleave="hoveredTrendIndex = null"
          >
            <defs>
              <linearGradient id="revAreaGrad" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" stop-color="#c67d24" stop-opacity="0.22" />
                <stop offset="100%" stop-color="#c67d24" stop-opacity="0.02" />
              </linearGradient>
            </defs>

            <!-- 水平网格线与左侧刻度 -->
            <g v-for="(tick, idx) in trendChart.yTicks" :key="idx">
              <line
                :x1="PAD_L"
                :x2="TREND_W - PAD_R"
                :y1="PAD_T + PLOT_H - (idx / 3) * (PLOT_H - 6)"
                :y2="PAD_T + PLOT_H - (idx / 3) * (PLOT_H - 6)"
                stroke="#e2e8f0"
                stroke-dasharray="3 3"
                stroke-width="1"
              />
              <text
                :x="PAD_L - 8"
                :y="PAD_T + PLOT_H - (idx / 3) * (PLOT_H - 6) + 4"
                text-anchor="end"
                font-size="10"
                fill="#94a3b8"
              >
                ¥{{ tick }}
              </text>
            </g>

            <!-- 柱状图（已付订单） -->
            <rect
              v-for="pt in trendChart.points"
              :key="`bar-${pt.date}`"
              :x="pt.barX"
              :y="pt.barY"
              :width="pt.barW"
              :height="pt.barH"
              rx="4"
              :fill="hoveredTrendIndex === pt.index ? '#e0a95c' : '#f5e4c8'"
            />

            <!-- 面积与折线（实收金额） -->
            <path :d="trendChart.areaPath" fill="url(#revAreaGrad)" />
            <polyline
              :points="trendChart.polyline"
              fill="none"
              stroke="#c67d24"
              stroke-width="2.4"
              stroke-linecap="round"
              stroke-linejoin="round"
            />

            <!-- 悬停竖向参考线 -->
            <line
              v-if="hoveredTrendIndex !== null && trendChart.points[hoveredTrendIndex]"
              :x1="trendChart.points[hoveredTrendIndex].x"
              :x2="trendChart.points[hoveredTrendIndex].x"
              :y1="PAD_T"
              :y2="PAD_T + PLOT_H"
              stroke="#94a3b8"
              stroke-dasharray="3 3"
              stroke-width="1"
            />

            <!-- 节点圆点与日期 -->
            <g v-for="pt in trendChart.points" :key="`pt-${pt.date}`">
              <circle
                :cx="pt.x"
                :cy="pt.revenueY"
                :r="hoveredTrendIndex === pt.index ? 5 : 3.4"
                :fill="hoveredTrendIndex === pt.index ? '#1d4ed8' : '#ffffff'"
                stroke="#c67d24"
                stroke-width="2"
              />
              <text
                :x="pt.x"
                :y="TREND_H - 8"
                text-anchor="middle"
                font-size="11"
                :fill="hoveredTrendIndex === pt.index ? '#0f172a' : '#64748b'"
                :font-weight="hoveredTrendIndex === pt.index ? '700' : '400'"
              >
                {{ pt.shortDate }}
              </text>
              <!-- 透明交互热区 -->
              <rect
                :x="pt.hitX"
                :y="PAD_T"
                :width="pt.hitW"
                :height="PLOT_H + PAD_B"
                fill="transparent"
                style="cursor: pointer"
                @mouseenter="hoveredTrendIndex = pt.index"
              />
            </g>
          </svg>
        </div>
        <el-empty v-else description="暂无近 7 天交易趋势数据" :image-size="56" />
      </el-card>

      <!-- ② 发货方式占比图 -->
      <el-card shadow="never" class="section-card chart-card">
        <template #header>
          <div class="card-toolbar">
            <span class="card-title">发货方式分布</span>
            <span class="muted-text">点击直达对应订单</span>
          </div>
        </template>

        <div class="donut-layout">
          <div class="donut-box">
            <svg viewBox="0 0 140 140" class="donut-svg" role="img" aria-label="发货方式占比">
              <circle
                cx="70"
                cy="70"
                :r="DONUT_R"
                fill="none"
                stroke="#f1f5f9"
                stroke-width="18"
              />
              <circle
                v-for="seg in donutSegments"
                :key="seg.key"
                cx="70"
                cy="70"
                :r="DONUT_R"
                fill="none"
                :stroke="seg.color"
                stroke-width="18"
                :stroke-dasharray="seg.dashArray"
                :stroke-dashoffset="seg.dashOffset"
                transform="rotate(-90 70 70)"
                style="cursor: pointer; transition: opacity 0.15s ease"
                @click="navigateTo('/orders', { query: { fulfillmentType: seg.key } })"
              />
              <text x="70" y="66" text-anchor="middle" font-size="22" font-weight="800" fill="#0f172a">
                {{ breakdownTotalOrders }}
              </text>
              <text x="70" y="84" text-anchor="middle" font-size="11" fill="#64748b">
                累计订单
              </text>
            </svg>
          </div>

          <div class="breakdown-list">
            <button
              v-for="item in breakdownItems"
              :key="item.key"
              type="button"
              class="breakdown-row"
              @click="navigateTo('/orders', { query: { fulfillmentType: item.key } })"
            >
              <div class="breakdown-row-top">
                <span class="breakdown-name">
                  <i class="dot-mark" :style="{ background: item.color }" />
                  {{ item.label }}
                </span>
                <span class="breakdown-pct">{{ item.percent }}%</span>
              </div>
              <div class="breakdown-row-sub">
                <span>已付 {{ item.paidOrderCount }} / 共 {{ item.totalOrderCount }} 单</span>
                <strong>{{ item.paidAmountText }}</strong>
              </div>
            </button>
          </div>
        </div>
      </el-card>
    </div>

    <!-- ③ 各规格卡密库存水位条 -->
    <el-card v-loading="loadingSummary" shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <div class="stock-header-left">
            <span class="card-title">各规格卡密库存水位</span>
            <div class="stock-legend">
              <span><i class="dot-mark" style="background: #ef4444" />已售罄</span>
              <span><i class="dot-mark" style="background: #f59e0b" />低库存</span>
              <span><i class="dot-mark" style="background: #10b981" />库存充足</span>
            </div>
          </div>
          <el-button text size="small" type="primary" @click="navigateTo('/vouchers')">
            管理库存池 →
          </el-button>
        </div>
      </template>

      <div v-if="specStockLevels.length > 0" class="stock-grid">
        <button
          v-for="item in specStockLevels"
          :key="item.poolId || item.specId"
          type="button"
          class="stock-item"
          :class="getStockLevelMeta(item.stockLevel).cardClass"
          @click="
            navigateTo('/vouchers', {
              query: item.specId ? { specId: item.specId } : undefined,
            })
          "
        >
          <div class="stock-item-head">
            <div class="stock-item-title">
              <span class="stock-brand">{{ item.brandName || '商品' }}</span>
              <span class="stock-spec">{{ item.specName || item.poolName || '-' }}</span>
            </div>
            <el-tag size="small" :type="getStockLevelMeta(item.stockLevel).tagType">
              {{ getStockLevelMeta(item.stockLevel).label }}
            </el-tag>
          </div>

          <div class="stock-bar-track">
            <div
              class="stock-bar-fill"
              :style="{
                width: getStockBarWidth(item),
                background: getStockLevelMeta(item.stockLevel).barColor,
              }"
            />
          </div>

          <div class="stock-item-foot">
            <span>
              可用 <strong>{{ item.availableCount ?? 0 }}</strong> 张
              <span class="muted-text">（预警线 {{ item.lowStockThreshold ?? 0 }}）</span>
            </span>
            <span class="stock-action-hint">点击补货 →</span>
          </div>
        </button>
      </div>
      <el-empty v-else description="暂无自动发卡规格库存池" :image-size="56" />
    </el-card>

    <!-- 3. 下部待处理工作台（4 组可视化分流卡 + 紧凑处置队列） -->
    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <div style="display: flex; align-items: center; gap: 10px; flex-wrap: wrap">
            <span class="card-title">待处理工作台</span>
            <el-tag
              v-if="activeGroup !== 'ALL'"
              size="small"
              type="primary"
              closable
              @close="resetGroupFilter"
            >
              已筛选：{{ TRIAGE_GROUPS.find((g) => g.key === activeGroup)?.title }}
            </el-tag>
            <span v-else class="muted-text">共 {{ totalAttentionCount }} 条待处理事项</span>
          </div>
          <div style="display: flex; gap: 8px">
            <el-button
              v-if="activeGroup !== 'ALL'"
              size="small"
              @click="resetGroupFilter"
            >
              显示全部待办
            </el-button>
            <el-button
              size="small"
              @click="navigateTo('/orders', { query: { needsAttention: 'true' } })"
            >
              在订单页筛选
            </el-button>
            <el-button size="small" type="primary" :loading="loadingTodos" @click="refreshAll">
              刷新数据
            </el-button>
          </div>
        </div>
      </template>

      <!-- 4 组可视化分流卡 -->
      <div class="triage-grid">
        <button
          v-for="group in TRIAGE_GROUPS"
          :key="group.key"
          type="button"
          class="triage-card"
          :class="[
            `tone-${group.tone}`,
            {
              'is-active': activeGroup === group.key,
              'is-zero': getGroupCount(group) === 0,
            },
          ]"
          @click="toggleGroup(group.key)"
        >
          <div class="triage-top">
            <span class="triage-title">{{ group.title }}</span>
            <span
              class="triage-badge"
              :class="{ 'has-count': getGroupCount(group) > 0 }"
            >
              {{ getGroupCount(group) }}
            </span>
          </div>
          <div class="triage-desc">{{ group.desc }}</div>
        </button>
      </div>

      <!-- 紧凑快捷处置队列 -->
      <el-table
        v-loading="loadingTodos"
        :data="displayedTodoRecords"
        stripe
        border
        size="small"
        style="width: 100%"
      >
        <el-table-column label="订单号 / 创建时间" min-width="195">
          <template #default="{ row }">
            <div>
              <el-link
                type="primary"
                class="mono-text"
                @click="navigateTo(`/orders/${row.orderNo}`)"
              >
                {{ row.orderNo }}
              </el-link>
            </div>
            <div class="muted-text">{{ formatShanghaiTime(row.createdAt) }}</div>
          </template>
        </el-table-column>

        <el-table-column label="商品与买家" min-width="200">
          <template #default="{ row }">
            <div>{{ row.productNameSnapshot }} · {{ row.specNameSnapshot }}</div>
            <div class="muted-text">{{ row.fulfillmentNameSnapshot }} · {{ row.email }}</div>
          </template>
        </el-table-column>

        <el-table-column label="金额" width="105">
          <template #default="{ row }">
            <strong>{{ formatAmount(row.totalAmount, row.currency) }}</strong>
          </template>
        </el-table-column>

        <el-table-column label="订单状态与待办原因" min-width="270">
          <template #default="{ row }">
            <OrderStatusTags
              compact
              :order-status="row.orderStatus"
              :payment-status="row.paymentStatus"
              :fulfillment-status="row.fulfillmentStatus"
              :needs-attention="row.needsAttention"
              :attention-reason="row.attentionReason"
            />
          </template>
        </el-table-column>

        <el-table-column label="快捷处置" width="230" fixed="right">
          <template #default="{ row }">
            <div style="display: flex; flex-wrap: wrap; gap: 6px">
              <el-button
                v-if="row.attentionReason === 'PROOF_PENDING'"
                size="small"
                type="warning"
                @click="openProofReview(row.orderNo)"
              >
                审凭证
              </el-button>
              <el-button
                v-if="
                  row.attentionReason === 'MANUAL_PENDING' ||
                  (row.fulfillmentType === 'MANUAL' && Boolean(row.manualWorkOrderId))
                "
                size="small"
                type="primary"
                @click="goHandleManualOrder(row)"
              >
                办工单
              </el-button>
              <el-button
                v-if="row.attentionReason === 'OUT_OF_STOCK'"
                size="small"
                type="danger"
                plain
                @click="navigateTo('/vouchers', { query: { lowStockOnly: 'true' } })"
              >
                去补货
              </el-button>
              <el-button
                v-if="
                  row.fulfillmentType !== 'MANUAL' &&
                  (row.attentionReason === 'OUT_OF_STOCK' ||
                    row.attentionReason === 'FULFILLMENT_FAILED')
                "
                size="small"
                type="primary"
                plain
                @click="handleQuickRetryFulfillment(row)"
              >
                重试发卡
              </el-button>
              <el-button size="small" @click="navigateTo(`/orders/${row.orderNo}`)">
                详情
              </el-button>
            </div>
          </template>
        </el-table-column>

        <template #empty>
          <el-empty description="当前分组暂无待处理订单" :image-size="56" />
        </template>
      </el-table>

      <div v-if="displayedTodoTotal > pageSize" class="pager-row">
        <el-pagination
          background
          layout="total, prev, pager, next"
          :current-page="page"
          :page-size="pageSize"
          :total="displayedTodoTotal"
          @current-change="handlePageChange"
        />
      </div>
    </el-card>

    <!-- 行内人工凭证审单弹窗 -->
    <el-dialog
      v-model="proofDialogVisible"
      title="人工付款凭证快速审核"
      width="760px"
      destroy-on-close
    >
      <div v-loading="proofDialogLoading">
        <template v-if="proofDetail?.order">
          <el-descriptions :column="2" border size="small" style="margin-bottom: 16px">
            <el-descriptions-item label="订单号">
              <span class="mono-text">{{ proofDetail.order.orderNo }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="应付金额">
              <strong style="color: #dc2626">
                {{ formatAmount(proofDetail.order.totalAmount, proofDetail.order.currency) }}
              </strong>
            </el-descriptions-item>
            <el-descriptions-item label="商品规格">
              {{ proofDetail.order.productNameSnapshot }} · {{ proofDetail.order.specNameSnapshot }}
            </el-descriptions-item>
            <el-descriptions-item label="买家邮箱">
              {{ proofDetail.order.email }}
            </el-descriptions-item>
          </el-descriptions>

          <div v-if="latestProof" class="proof-split">
            <div class="proof-preview-box">
              <div class="muted-text" style="margin-bottom: 6px">付款凭证大图（点击图片可放大）</div>
              <el-image
                v-if="latestProof.proofFileKey"
                :src="getAdminPrivateFileUrl(latestProof.proofFileKey)"
                :preview-src-list="[getAdminPrivateFileUrl(latestProof.proofFileKey)]"
                fit="contain"
                style="width: 100%; height: 260px; background: #f8fafc; border-radius: 6px"
              />
              <el-empty v-else description="暂无凭证图片" :image-size="60" />
            </div>

            <div class="proof-meta-box">
              <el-descriptions :column="1" border size="small">
                <el-descriptions-item label="审核状态">
                  <el-tag size="small" :type="getProofReviewStatusMeta(latestProof.reviewStatus).type">
                    {{ getProofReviewStatusMeta(latestProof.reviewStatus).label }}
                  </el-tag>
                </el-descriptions-item>
                <el-descriptions-item label="转账单号">
                  {{ latestProof.payerTradeNo || '-' }}
                </el-descriptions-item>
                <el-descriptions-item label="声称付款时间">
                  {{ formatShanghaiTime(latestProof.paidTimeClaimed) }}
                </el-descriptions-item>
                <el-descriptions-item label="顾客备注">
                  {{ latestProof.remark || '-' }}
                </el-descriptions-item>
              </el-descriptions>

              <el-form label-position="top" style="margin-top: 12px">
                <el-form-item label="核对到账流水号（可选）">
                  <el-input v-model="proofForm.channelTradeNo" placeholder="可填实收流水号" />
                </el-form-item>
                <el-form-item label="确认备注（可选）">
                  <el-input v-model="proofForm.note" placeholder="内部核账备注" />
                </el-form-item>
                <el-form-item label="驳回原因（仅驳回时必填）">
                  <el-input
                    v-model="proofForm.rejectReason"
                    type="textarea"
                    :rows="2"
                    placeholder="如：截图模糊 / 未查到对应入账 / 金额不足"
                  />
                </el-form-item>
              </el-form>
            </div>
          </div>
          <el-empty v-else description="该订单尚未提交人工付款凭证" />
        </template>
      </div>

      <template #footer>
        <div style="display: flex; justify-content: space-between; width: 100%">
          <el-button
            v-if="proofDetail?.order?.orderNo"
            @click="
              proofDialogVisible = false;
              navigateTo(`/orders/${proofDetail.order.orderNo}`);
            "
          >
            前往完整订单详情
          </el-button>
          <div style="display: flex; gap: 8px; margin-left: auto">
            <el-button @click="proofDialogVisible = false">关闭</el-button>
            <el-button
              type="danger"
              plain
              :loading="proofActionLoading"
              @click="submitRejectProof"
            >
              驳回凭证
            </el-button>
            <el-button
              type="success"
              :loading="proofActionLoading"
              @click="submitConfirmPayment"
            >
              确认到账并发货
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* ==================== 顶部 KPI 卡 ==================== */
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.kpi-card {
  width: 100%;
  text-align: left;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  border-radius: 12px;
  padding: 16px 18px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 10px;
  transition: transform 0.16s ease, box-shadow 0.16s ease, border-color 0.16s ease;
}

.kpi-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 8px 20px rgba(15, 23, 42, 0.06);
  border-color: #cbd5e1;
}

.kpi-card.kpi-emerald {
  border-top: 3px solid #10b981;
}

.kpi-card.kpi-blue {
  border-top: 3px solid #c67d24;
}

.kpi-card.kpi-danger {
  border-top: 3px solid #ef4444;
  background: linear-gradient(180deg, #fff5f5 0%, #ffffff 65%);
}

.kpi-card.kpi-warning {
  border-top: 3px solid #f59e0b;
  background: linear-gradient(180deg, #fffbeb 0%, #ffffff 65%);
}

.kpi-card.kpi-neutral {
  border-top: 3px solid #cbd5e1;
}

.kpi-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.kpi-label {
  font-size: 13px;
  font-weight: 600;
  color: #475569;
}

.kpi-icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.kpi-icon svg {
  width: 18px;
  height: 18px;
}

.kpi-icon.is-emerald {
  background: #ecfdf5;
  color: #059669;
}

.kpi-icon.is-blue {
  background: #fdf3e3;
  color: #c67d24;
}

.kpi-icon.is-danger {
  background: #fee2e2;
  color: #dc2626;
}

.kpi-icon.is-warning {
  background: #fef3c7;
  color: #d97706;
}

.kpi-icon.is-neutral {
  background: #f1f5f9;
  color: #64748b;
}

.kpi-value {
  font-size: 26px;
  font-weight: 800;
  color: #0f172a;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
}

.kpi-slash {
  font-size: 15px;
  font-weight: 500;
  color: #64748b;
}

.kpi-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
}

.kpi-sub {
  color: #64748b;
}

.kpi-arrow {
  color: #c67d24;
  font-weight: 600;
  white-space: nowrap;
}

/* ==================== 中部图表区 ==================== */
.charts-top-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.6fr) minmax(0, 1fr);
  gap: 16px;
}

.chart-card {
  display: flex;
  flex-direction: column;
}

.trend-wrap {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.trend-meta-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.trend-legend {
  display: flex;
  align-items: center;
  gap: 14px;
  font-size: 12px;
  color: #64748b;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.legend-line {
  width: 14px;
  height: 3px;
  border-radius: 2px;
  background: #c67d24;
  display: inline-block;
}

.legend-bar {
  width: 10px;
  height: 10px;
  border-radius: 2px;
  background: #bfdbfe;
  display: inline-block;
}

.trend-hover-pill {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 4px 10px;
  border-radius: 999px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  font-size: 12px;
  color: #334155;
  font-variant-numeric: tabular-nums;
}

.hover-date {
  font-weight: 700;
  color: #0f172a;
}

.trend-svg {
  width: 100%;
  height: auto;
  display: block;
}

.donut-layout {
  display: flex;
  align-items: center;
  gap: 18px;
  padding: 8px 0;
}

.donut-box {
  flex-shrink: 0;
  width: 144px;
  height: 144px;
}

.donut-svg {
  width: 100%;
  height: 100%;
}

.breakdown-list {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

.breakdown-row {
  width: 100%;
  text-align: left;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  border-radius: 10px;
  padding: 10px 12px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.breakdown-row:hover {
  border-color: #93c5fd;
  background: #fdf3e3;
}

.breakdown-row-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 700;
  color: #0f172a;
}

.breakdown-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.breakdown-pct {
  color: #c67d24;
  font-variant-numeric: tabular-nums;
}

.breakdown-row-sub {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: #64748b;
  font-variant-numeric: tabular-nums;
}

.dot-mark {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
  margin-right: 4px;
}

/* ==================== 规格库存水位条 ==================== */
.stock-header-left {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

.stock-legend {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  font-size: 12px;
  color: #64748b;
}

.stock-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(290px, 1fr));
  gap: 12px;
}

.stock-item {
  width: 100%;
  text-align: left;
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  padding: 12px 14px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 8px;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.stock-item:hover {
  border-color: #93c5fd;
  box-shadow: 0 4px 12px rgba(37, 99, 235, 0.08);
}

.stock-item.is-empty {
  border-color: #fecaca;
  background: #fffafa;
}

.stock-item.is-low {
  border-color: #fde68a;
  background: #fffdf5;
}

.stock-item-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.stock-item-title {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stock-brand {
  font-size: 12px;
  color: #64748b;
  background: #f1f5f9;
  padding: 1px 6px;
  border-radius: 4px;
  flex-shrink: 0;
}

.stock-spec {
  font-size: 13px;
  font-weight: 700;
  color: #0f172a;
  overflow: hidden;
  text-overflow: ellipsis;
}

.stock-bar-track {
  width: 100%;
  height: 8px;
  background: #f1f5f9;
  border-radius: 999px;
  overflow: hidden;
}

.stock-bar-fill {
  height: 100%;
  border-radius: 999px;
  transition: width 0.25s ease;
}

.stock-item-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: #334155;
  font-variant-numeric: tabular-nums;
}

.stock-action-hint {
  color: #c67d24;
  font-weight: 600;
}

/* ==================== 4 组待办分流卡 ==================== */
.triage-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}

.triage-card {
  width: 100%;
  text-align: left;
  border: 1px solid #e2e8f0;
  background: #ffffff;
  border-radius: 10px;
  padding: 12px 14px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition: all 0.15s ease;
}

.triage-card:hover {
  border-color: #94a3b8;
  transform: translateY(-1px);
}

.triage-card.is-zero {
  opacity: 0.62;
  background: #f8fafc;
}

.triage-card.is-zero:hover {
  opacity: 0.9;
}

.triage-card.is-active {
  opacity: 1;
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.2);
}

.triage-card.tone-amber:not(.is-zero),
.triage-card.tone-amber.is-active {
  border-color: #fbbf24;
  background: #fffbeb;
}

.triage-card.tone-blue:not(.is-zero),
.triage-card.tone-blue.is-active {
  border-color: #60a5fa;
  background: #fdf3e3;
}

.triage-card.tone-red:not(.is-zero),
.triage-card.tone-red.is-active {
  border-color: #f87171;
  background: #fef2f2;
}

.triage-card.tone-rose:not(.is-zero),
.triage-card.tone-rose.is-active {
  border-color: #fb7185;
  background: #fff1f2;
}

.triage-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.triage-title {
  font-size: 13px;
  font-weight: 700;
  color: #0f172a;
}

.triage-badge {
  min-width: 24px;
  height: 22px;
  padding: 0 7px;
  border-radius: 999px;
  background: #e2e8f0;
  color: #475569;
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-variant-numeric: tabular-nums;
}

.triage-card.tone-amber .triage-badge.has-count {
  background: #f59e0b;
  color: #ffffff;
}

.triage-card.tone-blue .triage-badge.has-count {
  background: #c67d24;
  color: #ffffff;
}

.triage-card.tone-red .triage-badge.has-count {
  background: #dc2626;
  color: #ffffff;
}

.triage-card.tone-rose .triage-badge.has-count {
  background: #e11d48;
  color: #ffffff;
}

.triage-desc {
  font-size: 12px;
  color: #64748b;
  line-height: 1.4;
}

.proof-split {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}

@media (max-width: 1180px) {
  .kpi-grid,
  .triage-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .charts-top-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 720px) {
  .kpi-grid,
  .triage-grid,
  .proof-split {
    grid-template-columns: 1fr;
  }

  .donut-layout {
    flex-direction: column;
  }
}
</style>
