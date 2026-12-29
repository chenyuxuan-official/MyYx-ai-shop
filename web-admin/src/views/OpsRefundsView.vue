<script setup lang="ts">
import { onMounted, reactive, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type {
  AdminHealthVO,
  AdminPaymentRecordVO,
  AdminRefundVO,
  AuditLogVO,
  OutboxTaskVO,
} from '@shop/api-types';
import {
  confirmRefund,
  getAdminHealth,
  listAuditLogs,
  listOutboxTasks,
  listPaymentRecords,
  listRefunds,
  retryOutboxTask,
  syncPayment,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { currentRoute, navigateTo } from '../router';
import { refreshTopbarStatus } from '../stores/auth';
import {
  formatAmount,
  formatShanghaiTime,
  getOutboxStatusMeta,
  getPaymentStatusMeta,
  getRefundModeLabel,
  getRefundStatusMeta,
  toSafeNumber,
} from '../utils/format';

const activeTab = ref('refunds');

// 1. 退款审批
const refundLoading = ref(false);
const refundRecords = ref<AdminRefundVO[]>([]);
const refundTotal = ref(0);
const refundPage = ref(1);
const refundFilters = reactive({ orderNo: '', status: '' });

const confirmVisible = ref(false);
const confirmTarget = ref<AdminRefundVO | null>(null);
const confirmChecked = ref(false);
const confirmNote = ref('');
const confirmSubmitting = ref(false);

async function loadRefunds(): Promise<void> {
  refundLoading.value = true;
  try {
    const res = await listRefunds({
      orderNo: refundFilters.orderNo.trim() || undefined,
      status: refundFilters.status || undefined,
      page: refundPage.value,
      pageSize: 20,
    });
    refundRecords.value = res.records ?? [];
    refundTotal.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载退款列表失败'));
  } finally {
    refundLoading.value = false;
  }
}

function openConfirmRefund(row: AdminRefundVO): void {
  confirmTarget.value = row;
  confirmChecked.value = false;
  confirmNote.value = '';
  confirmVisible.value = true;
}

async function submitConfirmRefund(): Promise<void> {
  if (!confirmTarget.value?.id || !confirmChecked.value) return;
  confirmSubmitting.value = true;
  try {
    await confirmRefund(confirmTarget.value.id, {
      note: confirmNote.value.trim() || undefined,
    });
    ElMessage.success('退款二次确认已执行');
    confirmVisible.value = false;
    await Promise.all([loadRefunds(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '执行退款确认失败'));
  } finally {
    confirmSubmitting.value = false;
  }
}

// 2. 支付流水
const payLoading = ref(false);
const payRecords = ref<AdminPaymentRecordVO[]>([]);
const payTotal = ref(0);
const payPage = ref(1);
const payFilters = reactive({ orderNo: '', paymentNo: '', status: '' });
const syncingPaymentNo = ref('');

async function loadPayments(): Promise<void> {
  payLoading.value = true;
  try {
    const res = await listPaymentRecords({
      orderNo: payFilters.orderNo.trim() || undefined,
      paymentNo: payFilters.paymentNo.trim() || undefined,
      status: payFilters.status || undefined,
      page: payPage.value,
      pageSize: 20,
    });
    payRecords.value = res.records ?? [];
    payTotal.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载支付流水失败'));
  } finally {
    payLoading.value = false;
  }
}

async function handleSyncPayment(paymentNo?: string): Promise<void> {
  if (!paymentNo) return;
  syncingPaymentNo.value = paymentNo;
  try {
    const res = await syncPayment(paymentNo);
    ElMessage.success(`查单结果：${res.gatewayState ?? '-'} / ${res.confirmOutcome ?? '-'}`);
    await loadPayments();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '同步查单失败'));
  } finally {
    syncingPaymentNo.value = '';
  }
}

// 3. Outbox 任务
const outboxLoading = ref(false);
const outboxRecords = ref<OutboxTaskVO[]>([]);
const outboxTotal = ref(0);
const outboxPage = ref(1);
const outboxStatus = ref('');

async function loadOutbox(): Promise<void> {
  outboxLoading.value = true;
  try {
    const res = await listOutboxTasks({
      status: outboxStatus.value || undefined,
      page: outboxPage.value,
      pageSize: 20,
    });
    outboxRecords.value = res.records ?? [];
    outboxTotal.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载 Outbox 任务失败'));
  } finally {
    outboxLoading.value = false;
  }
}

async function handleRetryOutbox(task: OutboxTaskVO): Promise<void> {
  if (!task.id) return;
  try {
    await ElMessageBox.confirm(`确认重新触发 Outbox 任务 #${task.id}（${task.taskType}）？`, '重试确认', {
      type: 'warning',
    });
  } catch {
    return;
  }
  try {
    await retryOutboxTask(task.id);
    ElMessage.success('已重新入队重试');
    await Promise.all([loadOutbox(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '重试任务失败'));
  }
}

// 4. 审计日志
const auditLoading = ref(false);
const auditRecords = ref<AuditLogVO[]>([]);
const auditTotal = ref(0);
const auditPage = ref(1);
const auditFilters = reactive({ action: '', targetType: '' });

async function loadAuditLogs(): Promise<void> {
  auditLoading.value = true;
  try {
    const res = await listAuditLogs({
      action: auditFilters.action.trim() || undefined,
      targetType: auditFilters.targetType.trim() || undefined,
      page: auditPage.value,
      pageSize: 20,
    });
    auditRecords.value = res.records ?? [];
    auditTotal.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载审计日志失败'));
  } finally {
    auditLoading.value = false;
  }
}

// 5. 健康检查
const healthLoading = ref(false);
const health = ref<AdminHealthVO>({});

async function loadHealth(): Promise<void> {
  healthLoading.value = true;
  try {
    health.value = await getAdminHealth();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '健康检查查询失败'));
  } finally {
    healthLoading.value = false;
  }
}

function loadCurrentTab(tab: string): void {
  if (tab === 'refunds') void loadRefunds();
  else if (tab === 'payments') void loadPayments();
  else if (tab === 'outbox') void loadOutbox();
  else if (tab === 'audit') void loadAuditLogs();
  else if (tab === 'health') void loadHealth();
}

watch(
  () => currentRoute.value.query.tab,
  (tab) => {
    if (tab && ['refunds', 'payments', 'outbox', 'audit', 'health'].includes(tab)) {
      activeTab.value = tab;
      loadCurrentTab(tab);
    }
  },
);

onMounted(() => {
  const queryTab = currentRoute.value.query.tab;
  if (queryTab && ['refunds', 'payments', 'outbox', 'audit', 'health'].includes(queryTab)) {
    activeTab.value = queryTab;
  }
  loadCurrentTab(activeTab.value);
});
</script>

<template>
  <div class="page-stack">
    <el-tabs
      v-model="activeTab"
      @tab-change="(name: string | number) => loadCurrentTab(String(name))"
    >
      <!-- Tab 1: 退款审批 -->
      <el-tab-pane label="退款审批与执行" name="refunds">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-input
              v-model="refundFilters.orderNo"
              placeholder="订单号"
              clearable
              style="width: 190px"
              @keyup.enter="
                refundPage = 1;
                loadRefunds();
              "
            />
            <el-select
              v-model="refundFilters.status"
              placeholder="退款状态"
              clearable
              style="width: 150px"
            >
              <el-option label="待二次确认" value="PENDING_CONFIRM" />
              <el-option label="执行中" value="PROCESSING" />
              <el-option label="退款成功" value="SUCCEEDED" />
              <el-option label="退款失败" value="FAILED" />
            </el-select>
            <el-button
              type="primary"
              :loading="refundLoading"
              @click="
                refundPage = 1;
                loadRefunds();
              "
            >
              查询
            </el-button>
          </div>

          <el-table v-loading="refundLoading" :data="refundRecords" stripe border size="small">
            <el-table-column label="退款单 / 订单号" min-width="200">
              <template #default="{ row }">
                <div class="mono-text">{{ row.refundNo }}</div>
                <el-link
                  type="primary"
                  class="mono-text"
                  @click="navigateTo(`/orders/${row.orderNo}`)"
                >
                  {{ row.orderNo }}
                </el-link>
              </template>
            </el-table-column>
            <el-table-column label="金额 / 模式" min-width="180">
              <template #default="{ row }">
                <strong>{{ formatAmount(row.amount, row.currency) }}</strong>
                <div class="muted-text">{{ getRefundModeLabel(row.refundMode) }}</div>
              </template>
            </el-table-column>
            <el-table-column label="状态与风险" width="160">
              <template #default="{ row }">
                <el-tag size="small" :type="getRefundStatusMeta(row.status).type">
                  {{ getRefundStatusMeta(row.status).label }}
                </el-tag>
                <div v-if="row.highRiskVoucherExposed" style="margin-top: 4px">
                  <el-tag size="small" type="danger" effect="dark">卡密/邮件已暴露</el-tag>
                </div>
              </template>
            </el-table-column>
            <el-table-column prop="reason" label="退款原因" min-width="170" />
            <el-table-column label="时间" width="170">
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
                  @click="openConfirmRefund(row)"
                >
                  二次确认执行
                </el-button>
                <span v-else class="muted-text">{{ row.failureReason || '-' }}</span>
              </template>
            </el-table-column>
          </el-table>

          <div class="pager-row">
            <el-pagination
              background
              layout="total, prev, pager, next"
              :current-page="refundPage"
              :page-size="20"
              :total="refundTotal"
              @current-change="
                (next: number) => {
                  refundPage = next;
                  loadRefunds();
                }
              "
            />
          </div>
        </el-card>
      </el-tab-pane>

      <!-- Tab 2: 支付流水与回调 -->
      <el-tab-pane label="支付流水与查单" name="payments">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-input v-model="payFilters.orderNo" placeholder="订单号" clearable style="width: 180px" />
            <el-input v-model="payFilters.paymentNo" placeholder="支付单号" clearable style="width: 180px" />
            <el-button
              type="primary"
              :loading="payLoading"
              @click="
                payPage = 1;
                loadPayments();
              "
            >
              查询
            </el-button>
          </div>

          <el-table v-loading="payLoading" :data="payRecords" stripe border size="small">
            <el-table-column prop="paymentNo" label="支付单号" min-width="180">
              <template #default="{ row }"><span class="mono-text">{{ row.paymentNo }}</span></template>
            </el-table-column>
            <el-table-column label="订单号" min-width="170">
              <template #default="{ row }">
                <el-link
                  type="primary"
                  class="mono-text"
                  @click="navigateTo(`/orders/${row.orderNo}`)"
                >
                  {{ row.orderNo }}
                </el-link>
              </template>
            </el-table-column>
            <el-table-column label="渠道" width="150">
              <template #default="{ row }">
                {{ row.channelType }} / {{ row.providerCode || '-' }}
              </template>
            </el-table-column>
            <el-table-column label="金额" width="130">
              <template #default="{ row }">
                {{ formatAmount(row.amount) }} / {{ formatAmount(row.paidAmount) }}
              </template>
            </el-table-column>
            <el-table-column label="状态" width="105">
              <template #default="{ row }">
                <el-tag size="small" :type="getPaymentStatusMeta(row.status).type">
                  {{ getPaymentStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="创建时间" width="165">
              <template #default="{ row }">{{ formatShanghaiTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="130" fixed="right">
              <template #default="{ row }">
                <el-button
                  size="small"
                  type="primary"
                  plain
                  :loading="syncingPaymentNo === row.paymentNo"
                  @click="handleSyncPayment(row.paymentNo)"
                >
                  同步查单
                </el-button>
              </template>
            </el-table-column>
          </el-table>

          <div class="pager-row">
            <el-pagination
              background
              layout="total, prev, pager, next"
              :current-page="payPage"
              :page-size="20"
              :total="payTotal"
              @current-change="
                (next: number) => {
                  payPage = next;
                  loadPayments();
                }
              "
            />
          </div>
        </el-card>
      </el-tab-pane>

      <!-- Tab 3: Outbox 任务 -->
      <el-tab-pane label="Outbox 异步任务" name="outbox">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-select v-model="outboxStatus" placeholder="任务状态" clearable style="width: 150px">
              <el-option label="待执行" value="PENDING" />
              <el-option label="已成功" value="SUCCEEDED" />
              <el-option label="失败待重试" value="FAILED" />
              <el-option label="死信" value="DEAD" />
            </el-select>
            <el-button
              type="primary"
              :loading="outboxLoading"
              @click="
                outboxPage = 1;
                loadOutbox();
              "
            >
              查询
            </el-button>
          </div>

          <el-table v-loading="outboxLoading" :data="outboxRecords" stripe border size="small">
            <el-table-column prop="id" label="ID" width="90" />
            <el-table-column prop="taskType" label="任务类型" width="160" />
            <el-table-column prop="businessId" label="业务单号" min-width="160" />
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag size="small" :type="getOutboxStatusMeta(row.status).type">
                  {{ getOutboxStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="重试次数" width="90">
              <template #default="{ row }">{{ row.attempts ?? 0 }} / {{ row.maxAttempts ?? '-' }}</template>
            </el-table-column>
            <el-table-column prop="lastError" label="最近错误" min-width="200" />
            <el-table-column label="更新时间" width="165">
              <template #default="{ row }">{{ formatShanghaiTime(row.updatedAt || row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="100" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="row.status === 'FAILED' || row.status === 'DEAD'"
                  size="small"
                  type="warning"
                  @click="handleRetryOutbox(row)"
                >
                  重试
                </el-button>
              </template>
            </el-table-column>
          </el-table>

          <div class="pager-row">
            <el-pagination
              background
              layout="total, prev, pager, next"
              :current-page="outboxPage"
              :page-size="20"
              :total="outboxTotal"
              @current-change="
                (next: number) => {
                  outboxPage = next;
                  loadOutbox();
                }
              "
            />
          </div>
        </el-card>
      </el-tab-pane>

      <!-- Tab 4: 审计日志 -->
      <el-tab-pane label="操作审计日志" name="audit">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-input v-model="auditFilters.action" placeholder="动作编码（action）" clearable style="width: 190px" />
            <el-input v-model="auditFilters.targetType" placeholder="目标类型（targetType）" clearable style="width: 190px" />
            <el-button
              type="primary"
              :loading="auditLoading"
              @click="
                auditPage = 1;
                loadAuditLogs();
              "
            >
              查询
            </el-button>
          </div>

          <el-table v-loading="auditLoading" :data="auditRecords" stripe border size="small">
            <el-table-column prop="id" label="ID" width="90" />
            <el-table-column prop="action" label="操作动作" min-width="170" />
            <el-table-column label="目标对象" min-width="160">
              <template #default="{ row }">{{ row.targetType }} #{{ row.targetId }}</template>
            </el-table-column>
            <el-table-column prop="adminId" label="管理员 ID" width="110" />
            <el-table-column prop="ip" label="IP" width="130" />
            <el-table-column prop="detailJson" label="脱敏明细" min-width="220">
              <template #default="{ row }">
                <span class="mono-text">{{ row.detailJson || '-' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="时间" width="165">
              <template #default="{ row }">{{ formatShanghaiTime(row.createdAt) }}</template>
            </el-table-column>
          </el-table>

          <div class="pager-row">
            <el-pagination
              background
              layout="total, prev, pager, next"
              :current-page="auditPage"
              :page-size="20"
              :total="auditTotal"
              @current-change="
                (next: number) => {
                  auditPage = next;
                  loadAuditLogs();
                }
              "
            />
          </div>
        </el-card>
      </el-tab-pane>

      <!-- Tab 5: 系统健康检查 -->
      <el-tab-pane label="系统健康检查" name="health">
        <el-card v-loading="healthLoading" shadow="never" class="section-card" style="max-width: 680px">
          <template #header>
            <div class="card-toolbar">
              <span class="card-title">后端核心依赖健康状态</span>
              <el-button size="small" type="primary" @click="loadHealth">刷新检查</el-button>
            </div>
          </template>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="总体状态">
              <el-tag :type="health.status === 'UP' || health.status === 'OK' ? 'success' : 'warning'">
                {{ health.status || 'UNKNOWN' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="MySQL 数据库">{{ health.database || '-' }}</el-descriptions-item>
            <el-descriptions-item label="Redis 缓存">{{ health.redis || '-' }}</el-descriptions-item>
            <el-descriptions-item label="邮件通道">{{ health.mail || '-' }}</el-descriptions-item>
            <el-descriptions-item label="Outbox 积压任务数">
              <strong>{{ health.outboxBacklog ?? 0 }}</strong>
            </el-descriptions-item>
          </el-descriptions>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <!-- 退款二次确认弹窗 -->
    <el-dialog v-model="confirmVisible" title="退款二次确认执行" width="500px">
      <div v-if="confirmTarget?.highRiskVoucherExposed" class="high-risk-banner">
        <div class="high-risk-banner-title">高危退款提示</div>
        <div>该退款关联订单已向买家暴露过卡密或交付邮件，请再次确认售后核实无误！</div>
      </div>

      <el-descriptions v-if="confirmTarget" :column="1" border size="small" style="margin-bottom: 14px">
        <el-descriptions-item label="退款单号">
          <span class="mono-text">{{ confirmTarget.refundNo }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="关联订单号">
          <span class="mono-text">{{ confirmTarget.orderNo }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="退款金额">
          <strong style="color: #dc2626">
            {{ formatAmount(confirmTarget.amount, confirmTarget.currency) }}
          </strong>
        </el-descriptions-item>
        <el-descriptions-item label="退款模式">
          {{ getRefundModeLabel(confirmTarget.refundMode) }}
        </el-descriptions-item>
      </el-descriptions>

      <el-form label-position="top">
        <el-form-item label="确认备注（可选）">
          <el-input v-model="confirmNote" placeholder="可填写打款回执或核对备注" />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="confirmChecked">
            我已核对退款金额与售后状态，确认执行退款
          </el-checkbox>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="confirmVisible = false">取消</el-button>
        <el-button
          type="danger"
          :disabled="!confirmChecked"
          :loading="confirmSubmitting"
          @click="submitConfirmRefund"
        >
          确认执行退款
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>
