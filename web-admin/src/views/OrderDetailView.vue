<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { AdminOrderDetailVO, OrderRefundItemVO } from '@shop/api-types';
import {
  cancelOrder,
  confirmOrderPayment,
  confirmRefund,
  createOrderRefund,
  getAdminPrivateFileUrl,
  getOrderDetail,
  manualRescueOrderCode,
  pingUpstreamChannel,
  rejectOrderProof,
  resendOrderEmail,
  retryOrderFulfillment,
  retryUpstreamOrder,
  syncPayment,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import OrderStatusTags from '../components/OrderStatusTags.vue';
import { navigateTo } from '../router';
import { refreshTopbarStatus } from '../stores/auth';
import {
  createIdempotencyKey,
  formatAmount,
  formatShanghaiTime,
  getAttentionReasonMeta,
  getDeliverySourceMeta,
  getFulfillmentStatusMeta,
  getManualStatusMeta,
  getOrderStatusMeta,
  getPaymentStatusMeta,
  getProofReviewStatusMeta,
  getRefundModeLabel,
  getRefundStatusMeta,
} from '../utils/format';

const props = defineProps<{
  orderNo: string;
}>();

const loading = ref(false);
const detail = ref<AdminOrderDetailVO | null>(null);
const syncingPaymentNo = ref('');
const actionLoading = ref(false);

// 上游 API 订单常驻兜底处置台状态
const rescueTab = ref<'retry' | 'manual'>('retry');
const refreshingUpstreamBalance = ref(false);
const upstreamRetrying = ref(false);
const manualRescuing = ref(false);
const liveUpstreamBalance = ref<string | null>(null);
const rescueForm = reactive({
  voucherCode: '',
  redeemUrl: '',
  note: '',
});

const order = computed(() => detail.value?.order);
const upstreamFulfillment = computed(() => detail.value?.upstreamFulfillment ?? null);
const deliverySourceMeta = computed(() =>
  getDeliverySourceMeta(detail.value?.deliverySource ?? order.value?.deliverySource),
);
const isHybridOrUpstreamOrder = computed(
  () =>
    order.value?.fulfillmentType === 'UPSTREAM_API' ||
    Boolean(upstreamFulfillment.value) ||
    order.value?.attentionReason === 'LOCAL_CHECK_FAILED',
);
const isUpstreamOrder = isHybridOrUpstreamOrder;
const isLocalCheckFailed = computed(
  () =>
    order.value?.attentionReason === 'LOCAL_CHECK_FAILED' ||
    upstreamFulfillment.value?.failureCode === 'LOCAL_CARD_CHECK_FAILED',
);
const canOperateRescue = computed(
  () =>
    isHybridOrUpstreamOrder.value &&
    order.value?.orderStatus === 'PAID' &&
    (order.value?.fulfillmentStatus === 'OUT_OF_STOCK' ||
      order.value?.fulfillmentStatus === 'FAILED'),
);
const isUpstreamInProgress = computed(
  () =>
    isHybridOrUpstreamOrder.value &&
    order.value?.orderStatus === 'PAID' &&
    (order.value?.fulfillmentStatus === 'PENDING' ||
      order.value?.fulfillmentStatus === 'PROCESSING'),
);
const hasHighRiskExposure = computed(
  () => Boolean(order.value?.voucherViewedAt || order.value?.deliveryEmailSentAt),
);

async function loadDetail(): Promise<void> {
  if (!props.orderNo) return;
  loading.value = true;
  try {
    detail.value = await getOrderDetail(props.orderNo);
    liveUpstreamBalance.value = detail.value?.upstreamFulfillment?.channelLastBalance ?? null;
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载订单详情失败'));
  } finally {
    loading.value = false;
  }
}

async function handleRefreshUpstreamBalance(): Promise<void> {
  const channelId = upstreamFulfillment.value?.channelId;
  if (!channelId || refreshingUpstreamBalance.value) return;
  refreshingUpstreamBalance.value = true;
  try {
    const res = await pingUpstreamChannel(channelId);
    if (res.balance !== undefined && res.balance !== null) {
      liveUpstreamBalance.value = res.balance;
    }
    if (res.ok) {
      ElMessage.success(`最新余额已刷新：${formatAmount(res.balance, res.currency)}`);
    } else {
      ElMessage.warning(res.message || '刷新余额未成功');
    }
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '刷新上游余额失败'));
  } finally {
    refreshingUpstreamBalance.value = false;
  }
}

async function handleUpstreamRetry(): Promise<void> {
  if (!order.value?.orderNo || upstreamRetrying.value) return;
  try {
    await ElMessageBox.confirm(
      '确认重新触发自动发卡？若本单尚未向上游采购，系统会优先尝试本地卡密池（含发前复检）并按需回退上游；若已发起过上游采购，将先查单防重扣并核验最高进货价熔断红线。',
      '重新自动发卡',
      {
        type: 'warning',
        confirmButtonText: '确认重新发卡',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }
  upstreamRetrying.value = true;
  try {
    const res = await retryUpstreamOrder(order.value.orderNo);
    ElMessage.success(`已入队重新自动发卡（任务 #${res.outboxTaskId}），请稍后刷新查看出卡结果`);
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '重新向上游拉卡失败'));
  } finally {
    upstreamRetrying.value = false;
  }
}

async function handleManualRescue(): Promise<void> {
  if (!order.value?.orderNo || manualRescuing.value) return;
  if (!rescueForm.voucherCode.trim()) {
    ElMessage.warning('请输入要补发的卡密内容');
    return;
  }
  try {
    await ElMessageBox.confirm(
      '确认手动补填卡密并完成本单交付？提交后将加密入库、订单转为已完成，并自动给买家发送交付邮件。',
      '手动补填卡密救急',
      {
        type: 'warning',
        confirmButtonText: '确认补发并通知',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }
  manualRescuing.value = true;
  try {
    const updated = await manualRescueOrderCode(order.value.orderNo, {
      voucherCode: rescueForm.voucherCode.trim(),
      redeemUrl: rescueForm.redeemUrl.trim() || undefined,
      note: rescueForm.note.trim() || undefined,
    });
    detail.value = updated;
    rescueForm.voucherCode = '';
    rescueForm.redeemUrl = '';
    rescueForm.note = '';
    ElMessage.success('已手动补发卡密并入队发送交付邮件');
    await refreshTopbarStatus();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '手动补发卡密失败'));
  } finally {
    manualRescuing.value = false;
  }
}

watch(
  () => props.orderNo,
  () => {
    void loadDetail();
  },
);
onMounted(() => {
  void loadDetail();
});

async function handleSyncPayment(paymentNo?: string): Promise<void> {
  if (!paymentNo) return;
  syncingPaymentNo.value = paymentNo;
  try {
    const res = await syncPayment(paymentNo);
    ElMessage.success(
      `查单完成：网关态 ${res.gatewayState ?? '-'}，处理结果 ${res.confirmOutcome ?? '-'}`,
    );
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '主动同步查单失败'));
  } finally {
    syncingPaymentNo.value = '';
  }
}

// 人工确认到账 & 驳回凭证
const confirmPayVisible = ref(false);
const confirmPayForm = reactive({
  channelTradeNo: '',
  note: '',
});

function openConfirmPayDialog(defaultTradeNo?: string): void {
  confirmPayForm.channelTradeNo = defaultTradeNo ?? '';
  confirmPayForm.note = '';
  confirmPayVisible.value = true;
}

async function submitConfirmPay(): Promise<void> {
  if (!order.value?.orderNo) return;
  actionLoading.value = true;
  try {
    const res = await confirmOrderPayment(
      order.value.orderNo,
      {
        channelTradeNo: confirmPayForm.channelTradeNo.trim() || undefined,
        note: confirmPayForm.note.trim() || undefined,
      },
      createIdempotencyKey('confirm-pay'),
    );
    ElMessage.success(`确认到账成功（${res.outcome ?? 'OK'}）`);
    confirmPayVisible.value = false;
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '确认到账失败'));
  } finally {
    actionLoading.value = false;
  }
}

const rejectProofVisible = ref(false);
const rejectProofReason = ref('');

function openRejectProofDialog(): void {
  rejectProofReason.value = '';
  rejectProofVisible.value = true;
}

async function submitRejectProof(): Promise<void> {
  if (!order.value?.orderNo) return;
  if (!rejectProofReason.value.trim()) {
    ElMessage.warning('请填写明确的驳回原因');
    return;
  }
  actionLoading.value = true;
  try {
    await rejectOrderProof(order.value.orderNo, { reason: rejectProofReason.value.trim() });
    ElMessage.success('已驳回付款凭证');
    rejectProofVisible.value = false;
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '驳回凭证失败'));
  } finally {
    actionLoading.value = false;
  }
}

async function handleResendEmail(): Promise<void> {
  if (!order.value?.orderNo) return;
  try {
    await ElMessageBox.confirm('确认为该订单重新入队发送交付邮件？', '重发交付邮件', {
      type: 'info',
      confirmButtonText: '确认重发',
      cancelButtonText: '取消',
    });
  } catch {
    return;
  }
  actionLoading.value = true;
  try {
    const res = await resendOrderEmail(order.value.orderNo);
    ElMessage.success(`重发邮件已加入发送队列（任务 #${res.outboxTaskId ?? '-'}）`);
    await loadDetail();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '重发交付邮件失败'));
  } finally {
    actionLoading.value = false;
  }
}

async function handleRetryFulfillment(): Promise<void> {
  if (!order.value?.orderNo) return;
  try {
    await ElMessageBox.confirm('确认为该订单手动重试发卡/履约？', '重试发卡确认', {
      type: 'warning',
      confirmButtonText: '确认重试',
      cancelButtonText: '取消',
    });
  } catch {
    return;
  }
  actionLoading.value = true;
  try {
    await retryOrderFulfillment(order.value.orderNo);
    ElMessage.success('已触发重试履约');
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '重试发卡失败'));
  } finally {
    actionLoading.value = false;
  }
}

async function handleCancelOrder(): Promise<void> {
  if (!order.value?.orderNo) return;
  let reason = '';
  try {
    const promptRes = await ElMessageBox.prompt('请输入取消原因（可选）', '取消未付订单', {
      confirmButtonText: '确认取消订单',
      cancelButtonText: '返回',
      inputPlaceholder: '如：买家要求取消 / 超时未付',
    });
    reason = promptRes.value ?? '';
  } catch {
    return;
  }
  actionLoading.value = true;
  try {
    await cancelOrder(order.value.orderNo, { reason: reason.trim() || undefined });
    ElMessage.success('订单已取消');
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '取消订单失败'));
  } finally {
    actionLoading.value = false;
  }
}

// 退款阶段一：申请退款
const refundApplyVisible = ref(false);
const refundApplyForm = reactive({
  refundMode: 'OFFLINE_RECORD',
  reason: '',
  highRiskAcknowledged: false,
});

function openRefundApplyDialog(): void {
  refundApplyForm.refundMode = 'OFFLINE_RECORD';
  refundApplyForm.reason = '';
  refundApplyForm.highRiskAcknowledged = false;
  refundApplyVisible.value = true;
}

async function submitRefundApply(): Promise<void> {
  if (!order.value?.orderNo) return;
  if (!refundApplyForm.reason.trim()) {
    ElMessage.warning('请填写退款原因');
    return;
  }
  if (hasHighRiskExposure.value && !refundApplyForm.highRiskAcknowledged) {
    ElMessage.error('高危订单必须显式勾选确认已完成人工售后核实');
    return;
  }
  actionLoading.value = true;
  try {
    const res = await createOrderRefund(
      order.value.orderNo,
      {
        refundMode: refundApplyForm.refundMode,
        reason: refundApplyForm.reason.trim(),
        highRiskAcknowledged: hasHighRiskExposure.value
          ? refundApplyForm.highRiskAcknowledged
          : undefined,
      },
      createIdempotencyKey('refund'),
    );
    ElMessage.success(`退款单 ${res.refundNo ?? ''} 已创建（待二次确认）`);
    refundApplyVisible.value = false;
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '创建退款申请失败'));
  } finally {
    actionLoading.value = false;
  }
}

// 退款阶段二：二次确认执行
const refundConfirmVisible = ref(false);
const refundConfirmTarget = ref<OrderRefundItemVO | null>(null);
const refundConfirmChecked = ref(false);
const refundConfirmNote = ref('');

function openRefundConfirmDialog(item: OrderRefundItemVO): void {
  refundConfirmTarget.value = item;
  refundConfirmChecked.value = false;
  refundConfirmNote.value = '';
  refundConfirmVisible.value = true;
}

async function submitRefundConfirm(): Promise<void> {
  if (!refundConfirmTarget.value?.id) return;
  if (!refundConfirmChecked.value) {
    ElMessage.warning('请先勾选确认已核对金额与售后状态');
    return;
  }
  actionLoading.value = true;
  try {
    await confirmRefund(refundConfirmTarget.value.id, {
      note: refundConfirmNote.value.trim() || undefined,
    });
    ElMessage.success('退款二次确认已执行');
    refundConfirmVisible.value = false;
    await Promise.all([loadDetail(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '执行退款确认失败'));
  } finally {
    actionLoading.value = false;
  }
}
</script>

<template>
  <div v-loading="loading" class="page-stack">
    <!-- 顶部操作栏 -->
    <el-card shadow="never" class="section-card">
      <div class="card-toolbar">
        <div style="display: flex; align-items: center; gap: 12px; flex-wrap: wrap">
          <el-button size="small" @click="navigateTo('/orders')">← 返回订单列表</el-button>
          <span class="mono-text" style="font-size: 15px; font-weight: 700">
            {{ order?.orderNo || orderNo }}
          </span>
          <OrderStatusTags
            v-if="order"
            :order-status="order.orderStatus"
            :payment-status="order.paymentStatus"
            :fulfillment-status="order.fulfillmentStatus"
            :needs-attention="order.needsAttention"
            :attention-reason="order.attentionReason"
          />
        </div>

        <div style="display: flex; gap: 8px; flex-wrap: wrap">
          <el-button size="small" @click="loadDetail">刷新</el-button>
          <el-button
            v-if="order?.paymentStatus === 'UNPAID' || order?.paymentStatus === 'PENDING_REVIEW'"
            size="small"
            type="success"
            @click="openConfirmPayDialog(detail?.proofs?.[0]?.payerTradeNo)"
          >
            手动确认到账
          </el-button>
          <el-button
            v-if="
              order?.orderStatus === 'PAID' &&
              order?.paymentStatus === 'PAID' &&
              order?.fulfillmentType === 'VOUCHER' &&
              !isHybridOrUpstreamOrder &&
              order?.fulfillmentStatus !== 'DELIVERED'
            "
            size="small"
            type="primary"
            plain
            :loading="actionLoading"
            @click="handleRetryFulfillment"
          >
            重试发卡/履约
          </el-button>
          <el-button
            v-if="order?.fulfillmentStatus === 'DELIVERED'"
            size="small"
            plain
            :loading="actionLoading"
            @click="handleResendEmail"
          >
            重发交付邮件
          </el-button>
          <el-button
            v-if="order?.paymentStatus === 'UNPAID' && order?.orderStatus === 'PENDING_PAYMENT'"
            size="small"
            type="info"
            plain
            :loading="actionLoading"
            @click="handleCancelOrder"
          >
            取消未付单
          </el-button>
          <el-button
            v-if="order?.paymentStatus === 'PAID' || order?.paymentStatus === 'REFUNDING'"
            size="small"
            type="danger"
            @click="openRefundApplyDialog"
          >
            售后退款
          </el-button>
        </div>
      </div>
    </el-card>

    <!-- 高危暴露提醒 -->
    <div v-if="hasHighRiskExposure" class="high-risk-banner">
      <div class="high-risk-banner-title">高危售后提示：交付内容已向买家暴露</div>
      <div>
        <span v-if="order?.voucherViewedAt">
          卡密显密时间：<strong>{{ formatShanghaiTime(order.voucherViewedAt) }}</strong>；
        </span>
        <span v-if="order?.deliveryEmailSentAt">
          交付邮件发送时间：<strong>{{ formatShanghaiTime(order.deliveryEmailSentAt) }}</strong>；
        </span>
        发起退款前必须完成人工售后核实并显式勾选高危确认。
      </div>
    </div>

    <!-- 主体区：UPSTREAM_API 订单采用双栏工作台 + 右侧常驻兜底处置台 -->
    <div :class="{ 'upstream-order-2col': isUpstreamOrder }">
      <div class="upstream-order-main page-stack">
        <!-- 基本信息 -->
        <el-card v-if="order" shadow="never" class="section-card">
          <template #header><span class="card-title">订单基础信息与交付快照</span></template>
          <el-descriptions :column="isUpstreamOrder ? 2 : 3" border size="small">
        <el-descriptions-item label="商品 / 规格">
          {{ order.productNameSnapshot }} · {{ order.specNameSnapshot }}
        </el-descriptions-item>
        <el-descriptions-item label="发货方式">
          {{ order.fulfillmentNameSnapshot }}（{{ order.fulfillmentType }}）
        </el-descriptions-item>
        <el-descriptions-item label="订单金额">
          <strong>{{ formatAmount(order.totalAmount, order.currency) }}</strong>
        </el-descriptions-item>
        <el-descriptions-item label="买家邮箱">{{ order.email || '-' }}</el-descriptions-item>
        <el-descriptions-item label="已发卡密掩码">
          <span class="mono-text">{{ detail?.deliveredVoucherMask || '-' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="真实出卡来源">
          <span
            v-if="deliverySourceMeta"
            class="delivery-source-pill"
            :class="deliverySourceMeta.toneClass"
          >
            {{ deliverySourceMeta.label }}
          </span>
          <span v-else class="muted-text">-</span>
        </el-descriptions-item>
        <el-descriptions-item label="关联人工工单">
          <template v-if="detail?.manualWorkOrder">
            <el-tag size="small" :type="getManualStatusMeta(detail.manualWorkOrder.status).type">
              #{{ detail.manualWorkOrder.id }} · {{ getManualStatusMeta(detail.manualWorkOrder.status).label }}
            </el-tag>
            <el-button
              text
              type="primary"
              size="small"
              @click="
                navigateTo('/orders', {
                  query: { fulfillmentType: 'MANUAL', workOrderId: detail.manualWorkOrder.id },
                })
              "
            >
              前往办理
            </el-button>
          </template>
          <span v-else>-</span>
        </el-descriptions-item>
        <el-descriptions-item label="下单时间">{{ formatShanghaiTime(order.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="支付时间">{{ formatShanghaiTime(order.paidAt) }}</el-descriptions-item>
        <el-descriptions-item label="完成 / 过期时间">
          {{ formatShanghaiTime(order.completedAt || order.expiredAt) }}
        </el-descriptions-item>
      </el-descriptions>
    </el-card>
      </div>

      <!-- 右侧常驻兜底处置台（仅 UPSTREAM_API 订单） -->
      <aside v-if="isUpstreamOrder" class="rescue-console">
        <div
          class="rescue-head"
          :class="{
            'is-ok': order?.fulfillmentStatus === 'DELIVERED',
            'is-run':
              order?.fulfillmentStatus === 'PENDING' || order?.fulfillmentStatus === 'PROCESSING',
          }"
        >
          <div class="rescue-head-title">
            <template v-if="order?.fulfillmentStatus === 'DELIVERED'">
              ✓ 发卡已完成（{{
                deliverySourceMeta?.label ??
                (upstreamFulfillment?.sourceType === 'MANUAL_RESCUE'
                  ? '人工救急补卡'
                  : '上游实时拉卡')
              }}）
            </template>
            <template
              v-else-if="
                order?.fulfillmentStatus === 'PENDING' || order?.fulfillmentStatus === 'PROCESSING'
              "
            >
              ● 正在执行混合自动发卡中
            </template>
            <template v-else-if="isLocalCheckFailed">
              ⛔ 混合发卡待处置 · 本地卡复检失败
            </template>
            <template v-else>
              ⛔ 自动发卡待兜底处置{{
                upstreamFulfillment?.failureCode
                  ? ` · ${getAttentionReasonMeta(upstreamFulfillment.failureCode).label}`
                  : ''
              }}
            </template>
          </div>
          <div class="rescue-head-sub">
            <template v-if="upstreamFulfillment?.failureMessage && order?.fulfillmentStatus !== 'DELIVERED'">
              {{ upstreamFulfillment.failureMessage }}
            </template>
            <template v-else-if="order?.fulfillmentStatus === 'DELIVERED'">
              卡密掩码：
              <strong class="mono-text">{{
                upstreamFulfillment?.codeMask || detail?.deliveredVoucherMask || '-'
              }}</strong>
              <span v-if="detail?.deliverySource === 'LOCAL_POOL'">
                · 本地库存池优先出卡（发前复检通过，未触发上游扣款）
              </span>
              <span v-else-if="upstreamFulfillment?.actualCostPrice">
                · 实际进货价 {{ formatAmount(upstreamFulfillment.actualCostPrice) }}
              </span>
            </template>
            <template v-else>
              渠道：{{ upstreamFulfillment?.channelName || '已绑定上游' }} · 上游已尝试
              {{ upstreamFulfillment?.attemptCount ?? 0 }} 次
            </template>
          </div>
        </div>

        <div class="rescue-diag-list">
          <div class="rescue-diag-row">
            <span class="muted-text">绑定渠道 / SKU</span>
            <span class="mono-text">
              {{ upstreamFulfillment?.channelName || '-' }}
              <template v-if="upstreamFulfillment?.upstreamSkuId">
                · #{{ upstreamFulfillment.upstreamSkuId }}
              </template>
            </span>
          </div>
          <div class="rescue-diag-row">
            <span class="muted-text">上游单号</span>
            <span class="mono-text">{{ upstreamFulfillment?.upstreamOrderId || '-' }}</span>
          </div>
          <div class="rescue-diag-row">
            <span class="muted-text">最高进货熔断线 / 实际成本</span>
            <span class="mono-text">
              {{
                upstreamFulfillment?.maxCostPrice
                  ? formatAmount(upstreamFulfillment.maxCostPrice)
                  : '不限'
              }}
              /
              {{
                upstreamFulfillment?.actualCostPrice
                  ? formatAmount(upstreamFulfillment.actualCostPrice)
                  : '-'
              }}
            </span>
          </div>
          <div class="rescue-diag-row">
            <span class="muted-text">尝试次数 / 最近时间</span>
            <span class="mono-text">
              {{ upstreamFulfillment?.attemptCount ?? 0 }} 次 ·
              {{ formatShanghaiTime(upstreamFulfillment?.lastAttemptAt, false) }}
            </span>
          </div>
        </div>

        <template v-if="isUpstreamInProgress">
          <div class="rescue-body">
            <div class="rescue-balance-bar">
              <span>正在自动拉卡中，可刷新进度（进行中禁止重拉或手动补卡，防重扣）</span>
            </div>
            <el-button style="width: 100%" :loading="loading" @click="loadDetail">
              刷新拉卡进度
            </el-button>
          </div>
        </template>

        <template v-else-if="canOperateRescue">
          <div class="rescue-tabs">
            <button
              type="button"
              class="r-tab"
              :class="{ 'is-active': rescueTab === 'retry' }"
              @click="rescueTab = 'retry'"
            >
              方式 1 · 重新自动发卡
            </button>
            <button
              type="button"
              class="r-tab"
              :class="{ 'is-active': rescueTab === 'manual' }"
              @click="rescueTab = 'manual'"
            >
              方式 2 · 手动补填卡密救急
            </button>
          </div>

          <div class="rescue-body">
            <!-- 方式 1：刷新余额 + 重新拉卡 -->
            <template v-if="rescueTab === 'retry'">
              <div class="rescue-balance-bar">
                <span>
                  {{ upstreamFulfillment?.channelName || '上游渠道' }}最新余额：
                  <strong class="mono-text">
                    {{ liveUpstreamBalance !== null ? formatAmount(liveUpstreamBalance) : '--' }}
                  </strong>
                </span>
                <button
                  type="button"
                  class="rescue-refresh-link"
                  :disabled="refreshingUpstreamBalance || !upstreamFulfillment?.channelId"
                  @click="handleRefreshUpstreamBalance"
                >
                  {{ refreshingUpstreamBalance ? '刷新中...' : '↻ 刷新余额' }}
                </button>
              </div>

              <el-button
                type="primary"
                style="width: 100%"
                :loading="upstreamRetrying"
                @click="handleUpstreamRetry"
              >
                核实/充值后 · 立即重新自动发卡
              </el-button>

              <div class="muted-text" style="line-height: 1.5">
                未发起上游采购前优先重走本地卡复检，空池自动回退上游；若已发起过上游采购则严格先查单防重扣，并核验最高进货价熔断线。
              </div>
            </template>

            <!-- 方式 2：手动补填卡密救急 -->
            <template v-else>
              <el-form label-position="top" size="small">
                <el-form-item label="补发卡密内容（必填）" required>
                  <el-input
                    v-model="rescueForm.voucherCode"
                    placeholder="如：CODE-9M2P-77KQ-4XVA"
                    class="mono-text"
                  />
                </el-form-item>
                <el-form-item label="覆盖兑换页链接（选填）">
                  <el-input
                    v-model="rescueForm.redeemUrl"
                    placeholder="留空则沿用渠道或商品默认兑换页"
                  />
                </el-form-item>
                <el-form-item label="救急操作备注（选填）">
                  <el-input
                    v-model="rescueForm.note"
                    placeholder="记录备用货源或客服处置说明"
                  />
                </el-form-item>
              </el-form>
              <el-button
                color="#1c1917"
                style="width: 100%; color: #fdfbf7"
                :loading="manualRescuing"
                @click="handleManualRescue"
              >
                补发卡密并发送交付邮件
              </el-button>
            </template>
          </div>
        </template>
      </aside>
    </div>

    <!-- 支付流水与主动同步查单 -->
    <el-card shadow="never" class="section-card">
      <template #header><span class="card-title">支付流水与网关同步查单</span></template>
      <el-table :data="detail?.payments ?? []" border size="small">
        <el-table-column prop="paymentNo" label="支付单号" min-width="190">
          <template #default="{ row }"><span class="mono-text">{{ row.paymentNo }}</span></template>
        </el-table-column>
        <el-table-column label="渠道" width="160">
          <template #default="{ row }">
            {{ row.channelType }} / {{ row.providerCode || '-' }}
          </template>
        </el-table-column>
        <el-table-column prop="channelTradeNo" label="上游流水号" min-width="170">
          <template #default="{ row }">
            <span class="mono-text">{{ row.channelTradeNo || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="应付 / 实付" width="140">
          <template #default="{ row }">
            {{ formatAmount(row.amount) }} / {{ formatAmount(row.paidAmount) }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="getPaymentStatusMeta(row.status).type">
              {{ getPaymentStatusMeta(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="支付时间" width="165">
          <template #default="{ row }">{{ formatShanghaiTime(row.paidAt || row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              plain
              :loading="syncingPaymentNo === row.paymentNo"
              :disabled="Boolean(syncingPaymentNo)"
              @click="handleSyncPayment(row.paymentNo)"
            >
              向网关同步查单
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 人工付款凭证鉴权审核 -->
    <el-card v-if="(detail?.proofs?.length ?? 0) > 0" shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <span class="card-title">人工付款凭证审核（走鉴权代理 /api/admin/files/{fileKey}）</span>
          <div style="display: flex; gap: 8px">
            <el-button
              size="small"
              type="danger"
              plain
              @click="openRejectProofDialog"
            >
              驳回凭证
            </el-button>
            <el-button
              size="small"
              type="success"
              @click="openConfirmPayDialog(detail?.proofs?.[0]?.payerTradeNo)"
            >
              二次确认到账
            </el-button>
          </div>
        </div>
      </template>

      <div class="proof-cards">
        <div v-for="proof in detail?.proofs ?? []" :key="proof.id" class="proof-card-item">
          <div class="proof-thumb">
            <el-image
              v-if="proof.proofFileKey"
              :src="getAdminPrivateFileUrl(proof.proofFileKey)"
              :preview-src-list="[getAdminPrivateFileUrl(proof.proofFileKey)]"
              fit="contain"
              style="width: 240px; height: 220px; background: #f8fafc; border-radius: 8px"
            />
            <el-empty v-else description="无图片" :image-size="50" />
          </div>
          <el-descriptions :column="2" border size="small" style="flex: 1">
            <el-descriptions-item label="审核状态">
              <el-tag size="small" :type="getProofReviewStatusMeta(proof.reviewStatus).type">
                {{ getProofReviewStatusMeta(proof.reviewStatus).label }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="提交时间">
              {{ formatShanghaiTime(proof.createdAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="转账单号">{{ proof.payerTradeNo || '-' }}</el-descriptions-item>
            <el-descriptions-item label="声称付款时间">
              {{ formatShanghaiTime(proof.paidTimeClaimed) }}
            </el-descriptions-item>
            <el-descriptions-item label="顾客备注" :span="2">
              {{ proof.remark || '-' }}
            </el-descriptions-item>
            <el-descriptions-item v-if="proof.rejectReason" label="驳回原因" :span="2">
              <span style="color: #dc2626">{{ proof.rejectReason }}</span>
            </el-descriptions-item>
          </el-descriptions>
        </div>
      </div>
    </el-card>

    <!-- 退款记录（含二次确认执行） -->
    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <span class="card-title">退款记录与二次确认</span>
          <el-button
            v-if="order?.paymentStatus === 'PAID' || order?.paymentStatus === 'REFUNDING'"
            size="small"
            type="danger"
            plain
            @click="openRefundApplyDialog"
          >
            售后退款
          </el-button>
        </div>
      </template>

      <el-table :data="detail?.refunds ?? []" border size="small">
        <el-table-column prop="refundNo" label="退款单号" min-width="180">
          <template #default="{ row }"><span class="mono-text">{{ row.refundNo }}</span></template>
        </el-table-column>
        <el-table-column label="退款模式" min-width="180">
          <template #default="{ row }">{{ getRefundModeLabel(row.refundMode) }}</template>
        </el-table-column>
        <el-table-column label="金额" width="110">
          <template #default="{ row }">{{ formatAmount(row.amount) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag size="small" :type="getRefundStatusMeta(row.status).type">
              {{ getRefundStatusMeta(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="原因" min-width="160" />
        <el-table-column label="创建 / 确认时间" width="170">
          <template #default="{ row }">
            <div>{{ formatShanghaiTime(row.createdAt) }}</div>
            <div v-if="row.confirmedAt" class="muted-text">
              确认：{{ formatShanghaiTime(row.confirmedAt) }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'PENDING_CONFIRM'"
              size="small"
              type="danger"
              @click="openRefundConfirmDialog(row)"
            >
              二次确认执行
            </el-button>
            <span v-else class="muted-text">{{ row.failureReason || '-' }}</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 通知记录与状态时间线 -->
    <div class="bottom-two-col">
      <el-card shadow="never" class="section-card">
        <template #header><span class="card-title">邮件/通知记录</span></template>
        <el-table :data="detail?.notifications ?? []" border size="small">
          <el-table-column prop="templateCode" label="模板" min-width="140" />
          <el-table-column prop="recipient" label="收件人" min-width="150" />
          <el-table-column prop="status" label="状态" width="95" />
          <el-table-column label="发送时间" width="160">
            <template #default="{ row }">{{ formatShanghaiTime(row.sentAt || row.createdAt) }}</template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" class="section-card">
        <template #header><span class="card-title">订单状态时间线</span></template>
        <el-timeline v-if="(detail?.statusLogs?.length ?? 0) > 0">
          <el-timeline-item
            v-for="log in detail?.statusLogs ?? []"
            :key="log.id"
            :timestamp="formatShanghaiTime(log.createdAt)"
            placement="top"
          >
            <div style="font-size: 13px">
              <strong>{{ log.source || 'SYSTEM' }}</strong>
              <span v-if="log.reason"> · {{ log.reason }}</span>
            </div>
            <div class="muted-text" style="margin-top: 4px">
              主：{{ getOrderStatusMeta(log.fromOrderStatus).label }} → {{ getOrderStatusMeta(log.toOrderStatus).label }}
              | 付：{{ getPaymentStatusMeta(log.fromPaymentStatus).label }} → {{ getPaymentStatusMeta(log.toPaymentStatus).label }}
              | 履：{{ getFulfillmentStatusMeta(log.fromFulfillmentStatus).label }} → {{ getFulfillmentStatusMeta(log.toFulfillmentStatus).label }}
            </div>
          </el-timeline-item>
        </el-timeline>
        <el-empty v-else description="暂无状态变更日志" :image-size="60" />
      </el-card>
    </div>

    <!-- 二次确认到账 Dialog -->
    <el-dialog v-model="confirmPayVisible" title="二次确认到账" width="480px">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        style="margin-bottom: 14px"
        :title="`应付金额：${formatAmount(order?.totalAmount, order?.currency)}`"
        :description="
          order?.fulfillmentType === 'MANUAL'
            ? '确认到账后将自动生成人工代充工单（携带 Idempotency-Key 防重提交）。'
            : '确认到账后将立即从卡密池扣减发卡并发送交付邮件（携带 Idempotency-Key 防重提交）。'
        "
      />
      <el-form label-position="top">
        <el-form-item label="实收流水号（可选）">
          <el-input v-model="confirmPayForm.channelTradeNo" placeholder="银行/支付宝/微信实收流水号" />
        </el-form-item>
        <el-form-item label="核账备注（可选）">
          <el-input v-model="confirmPayForm.note" placeholder="内部备注" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="confirmPayVisible = false">取消</el-button>
        <el-button type="success" :loading="actionLoading" @click="submitConfirmPay">
          确认已收款并触发履约
        </el-button>
      </template>
    </el-dialog>

    <!-- 驳回凭证 Dialog -->
    <el-dialog v-model="rejectProofVisible" title="驳回人工付款凭证" width="460px">
      <el-form label-position="top">
        <el-form-item label="驳回原因（必填）" required>
          <el-input
            v-model="rejectProofReason"
            type="textarea"
            :rows="3"
            placeholder="请写明驳回原因，买家在订单页可见"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rejectProofVisible = false">取消</el-button>
        <el-button type="danger" :loading="actionLoading" @click="submitRejectProof">
          确认驳回
        </el-button>
      </template>
    </el-dialog>

    <!-- 退款阶段一：售后退款登记 Dialog -->
    <el-dialog v-model="refundApplyVisible" title="售后退款（阶段一）" width="540px">
      <div v-if="hasHighRiskExposure" class="high-risk-banner">
        <div class="high-risk-banner-title">高危警示：该订单已向买家明文显密或发送交付邮件！</div>
        <div v-if="order?.voucherViewedAt">
          顾客已于 <strong>{{ formatShanghaiTime(order.voucherViewedAt, false) }}</strong> 明文查看过卡密。
        </div>
        <div v-if="order?.deliveryEmailSentAt">
          系统已于 <strong>{{ formatShanghaiTime(order.deliveryEmailSentAt, false) }}</strong> 发送交付邮件。
        </div>
        <div style="margin-top: 6px">请务必完成人工售后核实后再继续！</div>
      </div>

      <el-form label-position="top">
        <el-form-item label="退款模式" required>
          <el-radio-group v-model="refundApplyForm.refundMode">
            <el-radio value="OFFLINE_RECORD">线下人工退款登记（OFFLINE_RECORD）</el-radio>
            <el-radio value="ORIGINAL_ROUTE">原路退回网关接口（ORIGINAL_ROUTE）</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item label="退款原因（必填）" required>
          <el-input
            v-model="refundApplyForm.reason"
            type="textarea"
            :rows="3"
            placeholder="请填写退款原因与核实说明"
          />
        </el-form-item>

        <el-form-item v-if="hasHighRiskExposure">
          <el-checkbox v-model="refundApplyForm.highRiskAcknowledged">
            <span style="color: #b91c1c; font-weight: 600">
              我已知悉该订单卡密/交付邮件已暴露，并已完成人工售后核实（highRiskAcknowledged）
            </span>
          </el-checkbox>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="refundApplyVisible = false">取消</el-button>
        <el-button type="danger" :loading="actionLoading" @click="submitRefundApply">
          登记售后退款（进入待二次确认）
        </el-button>
      </template>
    </el-dialog>

    <!-- 退款阶段二：二次确认执行 Dialog -->
    <el-dialog v-model="refundConfirmVisible" title="二次确认执行退款（阶段二）" width="500px">
      <el-descriptions v-if="refundConfirmTarget" :column="1" border size="small" style="margin-bottom: 14px">
        <el-descriptions-item label="退款单号">
          <span class="mono-text">{{ refundConfirmTarget.refundNo }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="退款金额">
          <strong style="color: #dc2626">{{ formatAmount(refundConfirmTarget.amount) }}</strong>
        </el-descriptions-item>
        <el-descriptions-item label="退款模式">
          {{ getRefundModeLabel(refundConfirmTarget.refundMode) }}
        </el-descriptions-item>
        <el-descriptions-item label="申请原因">{{ refundConfirmTarget.reason }}</el-descriptions-item>
      </el-descriptions>

      <el-form label-position="top">
        <el-form-item label="确认备注（可选）">
          <el-input v-model="refundConfirmNote" placeholder="可填线下打款回执号或核对说明" />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="refundConfirmChecked">
            我已核对退款金额、退款方式与订单售后状态，确认执行退款
          </el-checkbox>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="refundConfirmVisible = false">取消</el-button>
        <el-button
          type="danger"
          :disabled="!refundConfirmChecked"
          :loading="actionLoading"
          @click="submitRefundConfirm"
        >
          确认执行退款
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.proof-cards {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.proof-card-item {
  display: flex;
  gap: 16px;
  align-items: flex-start;
  flex-wrap: wrap;
}

.bottom-two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}

/* 上游订单双栏工作台 + 右侧常驻兜底处置台 */
.upstream-order-2col {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 440px;
  gap: 16px;
  align-items: start;
}

.upstream-order-main {
  min-width: 0;
}

.rescue-console {
  position: sticky;
  top: 76px;
  background: var(--admin-bg-surface);
  border: 1.5px solid #fecaca;
  border-radius: 16px;
  overflow: hidden;
  box-shadow: 0 10px 28px rgba(220, 38, 38, 0.08);
}

.rescue-head {
  background: #fef2f2;
  border-bottom: 1px solid #fecaca;
  padding: 14px 16px;
  color: #991b1b;
}

.rescue-head.is-ok {
  background: #ecfdf5;
  border-bottom-color: #bbf7d0;
  color: #166534;
}

.rescue-head.is-run {
  background: var(--admin-accent-soft);
  border-bottom-color: var(--admin-accent-border);
  color: var(--admin-accent-dark);
}

.rescue-head-title {
  font-size: 13.5px;
  font-weight: 800;
}

.rescue-head-sub {
  font-size: 12px;
  margin-top: 4px;
  line-height: 1.5;
  word-break: break-word;
}

.rescue-diag-list {
  padding: 10px 16px;
  border-bottom: 1px solid var(--admin-border);
  background: #fcfaf6;
}

.rescue-diag-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  padding: 6px 0;
  border-bottom: 1px solid #f2ebe0;
  font-size: 12px;
}

.rescue-diag-row:last-child {
  border-bottom: none;
}

.rescue-tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  border-bottom: 1px solid var(--admin-border);
  background: #faf7f2;
}

.r-tab {
  border: none;
  background: transparent;
  padding: 10px 8px;
  text-align: center;
  font-size: 12px;
  font-weight: 700;
  color: #78716c;
  cursor: pointer;
}

.r-tab.is-active {
  background: #ffffff;
  color: var(--admin-accent-dark);
  border-bottom: 2px solid var(--admin-accent);
}

.rescue-body {
  padding: 15px 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.rescue-balance-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding: 9px 12px;
  background: #faf7f2;
  border: 1px solid var(--admin-border);
  border-radius: 9px;
  font-size: 12px;
}

.rescue-refresh-link {
  border: none;
  background: transparent;
  color: var(--admin-accent);
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  padding: 0;
}

.rescue-refresh-link:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.delivery-source-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 700;
  line-height: 1.4;
  white-space: nowrap;
}

.delivery-source-pill.is-local {
  background: var(--admin-accent-soft);
  color: var(--admin-accent-dark);
  border: 1px solid var(--admin-accent-border);
}

.delivery-source-pill.is-upstream {
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

.delivery-source-pill.is-manual {
  background: #fef3c7;
  color: #92400e;
  border: 1px solid #fcd34d;
}

@media (max-width: 1120px) {
  .upstream-order-2col {
    grid-template-columns: 1fr;
  }

  .rescue-console {
    position: static;
  }
}

@media (max-width: 960px) {
  .bottom-two-col {
    grid-template-columns: 1fr;
  }
}
</style>
