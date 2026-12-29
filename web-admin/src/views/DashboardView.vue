<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type {
  AdminOrderDetailVO,
  AdminOrderSummaryVO,
  DashboardSummaryVO,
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
  getAttentionReasonMeta,
  getProofReviewStatusMeta,
  toSafeNumber,
} from '../utils/format';

const summary = ref<DashboardSummaryVO>({});
const todos = ref<TodoCenterVO>({});
const loadingSummary = ref(false);
const loadingTodos = ref(false);
const activeReason = ref<string>('ALL');
const page = ref(1);
const pageSize = ref(15);

const REASON_TABS: Array<{ key: string; label: string }> = [
  { key: 'ALL', label: '全部待处理' },
  { key: 'PROOF_PENDING', label: '人工凭证待核' },
  { key: 'MANUAL_PENDING', label: '人工代充待办' },
  { key: 'OUT_OF_STOCK', label: '付款后缺货' },
  { key: 'PAID_AFTER_CANCEL', label: '取消后到账' },
  { key: 'DUPLICATE_PAYMENT', label: '重复付款' },
  { key: 'AMOUNT_MISMATCH', label: '金额不符' },
  { key: 'PAYMENT_UNKNOWN', label: '支付状态未知' },
  { key: 'REFUND_FAILED', label: '退款失败' },
  { key: 'FULFILLMENT_FAILED', label: '履约失败' },
];

const todoRecords = computed<AdminOrderSummaryVO[]>(() => todos.value.orders?.records ?? []);
const todoTotal = computed<number>(() => toSafeNumber(todos.value.orders?.total));

function getReasonCount(key: string): number {
  if (key === 'ALL') return todos.value.totalAttentionCount ?? 0;
  return todos.value.reasonCounts?.[key] ?? 0;
}

async function loadSummary(): Promise<void> {
  loadingSummary.value = true;
  try {
    summary.value = await getDashboardSummary();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载经营概览失败'));
  } finally {
    loadingSummary.value = false;
  }
}

async function loadTodos(): Promise<void> {
  loadingTodos.value = true;
  try {
    todos.value = await getOrderTodos({
      attentionReason: activeReason.value === 'ALL' ? undefined : activeReason.value,
      page: page.value,
      pageSize: pageSize.value,
    });
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载待处理列表失败'));
  } finally {
    loadingTodos.value = false;
  }
}

async function refreshAll(): Promise<void> {
  await Promise.all([loadSummary(), loadTodos(), refreshTopbarStatus()]);
}

function handleTabChange(name: string | number): void {
  activeReason.value = String(name);
  page.value = 1;
  void loadTodos();
}

function handlePageChange(nextPage: number): void {
  page.value = nextPage;
  void loadTodos();
}

async function handleQuickRetryFulfillment(order: AdminOrderSummaryVO): Promise<void> {
  if (!order.orderNo) return;
  try {
    await ElMessageBox.confirm(
      `确认为订单 ${order.orderNo} 手动重试发卡/履约？`,
      '重试履约确认',
      { type: 'warning', confirmButtonText: '确认重试', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  try {
    await retryOrderFulfillment(order.orderNo);
    ElMessage.success('已触发重试履约');
    await refreshAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '重试履约失败'));
  }
}

// 行内凭证审单弹窗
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
    ElMessage.success('已确认到账并触发履约');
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
    <!-- 顶部 4 张紧凑指标卡 -->
    <div v-loading="loadingSummary" class="kpi-grid">
      <el-card shadow="never" class="kpi-card">
        <div class="kpi-label">今日实收</div>
        <div class="kpi-value">{{ formatAmount(summary.todayPaidRevenue ?? '0.00') }}</div>
        <div class="kpi-sub">
          累计实收 {{ formatAmount(summary.totalPaidRevenue ?? '0.00') }}
        </div>
      </el-card>

      <el-card shadow="never" class="kpi-card">
        <div class="kpi-label">今日已付 / 总订单</div>
        <div class="kpi-value">
          {{ summary.todayPaidOrderCount ?? 0 }}
          <span class="kpi-slash">/ {{ summary.todayOrderCount ?? 0 }}</span>
        </div>
        <div class="kpi-sub">累计已付 {{ summary.totalPaidOrderCount ?? 0 }} 单</div>
      </el-card>

      <el-card
        shadow="never"
        class="kpi-card"
        :class="{ 'is-danger': (summary.pendingAttentionCount ?? 0) > 0 }"
      >
        <div class="kpi-label">待处理异常数</div>
        <div class="kpi-value">{{ summary.pendingAttentionCount ?? 0 }}</div>
        <div class="kpi-sub">
          Outbox 失败 {{ summary.failedOutboxCount ?? 0 }} · 待执行 {{ summary.pendingOutboxCount ?? 0 }}
        </div>
      </el-card>

      <el-card
        shadow="never"
        class="kpi-card"
        :class="{ 'is-warning': (summary.lowStockPoolCount ?? 0) > 0 }"
        style="cursor: pointer"
        @click="navigateTo('/vouchers')"
      >
        <div class="kpi-label">低库存卡密池</div>
        <div class="kpi-value">{{ summary.lowStockPoolCount ?? 0 }}</div>
        <div class="kpi-sub">点击前往卡密池补货 →</div>
      </el-card>
    </div>

    <!-- 待处理中心工作台 -->
    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <span class="card-title">待处理工作台（needs_attention）</span>
          <div style="display: flex; gap: 8px">
            <el-button size="small" @click="navigateTo('/orders')">查看全部订单</el-button>
            <el-button size="small" type="primary" :loading="loadingTodos" @click="refreshAll">
              刷新数据
            </el-button>
          </div>
        </div>
      </template>

      <el-tabs :model-value="activeReason" @tab-change="handleTabChange">
        <el-tab-pane
          v-for="tab in REASON_TABS"
          :key="tab.key"
          :name="tab.key"
          :label="`${tab.label} (${getReasonCount(tab.key)})`"
        />
      </el-tabs>

      <el-table v-loading="loadingTodos" :data="todoRecords" stripe border style="width: 100%">
        <el-table-column label="订单号 / 创建时间" min-width="200">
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

        <el-table-column label="商品与买家" min-width="210">
          <template #default="{ row }">
            <div>{{ row.productNameSnapshot }} · {{ row.specNameSnapshot }}</div>
            <div class="muted-text">
              {{ row.fulfillmentNameSnapshot }} · {{ row.email }}
            </div>
          </template>
        </el-table-column>

        <el-table-column label="金额" width="110">
          <template #default="{ row }">
            <strong>{{ formatAmount(row.totalAmount, row.currency) }}</strong>
          </template>
        </el-table-column>

        <el-table-column label="三状态与异常原因" min-width="280">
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

        <el-table-column label="快捷处置" width="240" fixed="right">
          <template #default="{ row }">
            <div style="display: flex; flex-wrap: wrap; gap: 6px">
              <el-button
                v-if="row.attentionReason === 'PROOF_PENDING'"
                size="small"
                type="warning"
                @click="openProofReview(row.orderNo)"
              >
                审核凭证
              </el-button>
              <el-button
                v-if="row.attentionReason === 'MANUAL_PENDING'"
                size="small"
                type="primary"
                @click="navigateTo('/manual-orders')"
              >
                去办工单
              </el-button>
              <el-button
                v-if="row.attentionReason === 'OUT_OF_STOCK'"
                size="small"
                type="danger"
                plain
                @click="navigateTo('/vouchers')"
              >
                去补货
              </el-button>
              <el-button
                v-if="
                  row.attentionReason === 'OUT_OF_STOCK' ||
                  row.attentionReason === 'FULFILLMENT_FAILED'
                "
                size="small"
                type="primary"
                plain
                @click="handleQuickRetryFulfillment(row)"
              >
                重试发卡
              </el-button>
              <el-button
                size="small"
                @click="navigateTo(`/orders/${row.orderNo}`)"
              >
                订单详情
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div class="pager-row">
        <el-pagination
          background
          layout="total, prev, pager, next"
          :current-page="page"
          :page-size="pageSize"
          :total="todoTotal"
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
              <div class="muted-text" style="margin-bottom: 6px">
                凭证大图（走 `/api/admin/files/{fileKey}` 鉴权代理）
              </div>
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
              确认到账并履约
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.kpi-card {
  border-radius: 10px;
  border: 1px solid #e5e7eb;
}

.kpi-card.is-danger {
  border-color: #fca5a5;
  background: #fef2f2;
}

.kpi-card.is-warning {
  border-color: #fcd34d;
  background: #fffbeb;
}

.kpi-label {
  font-size: 12px;
  color: #64748b;
  margin-bottom: 8px;
}

.kpi-value {
  font-size: 24px;
  font-weight: 800;
  color: #0f172a;
  line-height: 1.2;
}

.kpi-slash {
  font-size: 14px;
  font-weight: 500;
  color: #64748b;
}

.kpi-sub {
  font-size: 12px;
  color: #64748b;
  margin-top: 8px;
}

.proof-split {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}

@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 720px) {
  .kpi-grid,
  .proof-split {
    grid-template-columns: 1fr;
  }
}
</style>
