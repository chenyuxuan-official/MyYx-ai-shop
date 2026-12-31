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
  rejectOrderProof,
  resendOrderEmail,
  retryOrderFulfillment,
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

const order = computed(() => detail.value?.order);
const hasHighRiskExposure = computed(
  () => Boolean(order.value?.voucherViewedAt || order.value?.deliveryEmailSentAt),
);

async function loadDetail(): Promise<void> {
  if (!props.orderNo) return;
  loading.value = true;
  try {
    detail.value = await getOrderDetail(props.orderNo);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载订单详情失败'));
  } finally {
    loading.value = false;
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

    <!-- 基本信息 -->
    <el-card v-if="order" shadow="never" class="section-card">
      <template #header><span class="card-title">订单基础信息与交付快照</span></template>
      <el-descriptions :column="3" border size="small">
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

@media (max-width: 960px) {
  .bottom-two-col {
    grid-template-columns: 1fr;
  }
}
</style>
