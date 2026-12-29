<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { ManualWorkOrderVO } from '@shop/api-types';
import {
  completeManualWorkOrder,
  failManualWorkOrder,
  getManualWorkOrder,
  listManualWorkOrders,
  revealManualSecret,
  startManualWorkOrder,
  wipeManualSecret,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { currentRoute, navigateTo } from '../router';
import { refreshTopbarStatus } from '../stores/auth';
import {
  copyToClipboard,
  formatShanghaiTime,
  getManualStatusMeta,
  toSafeNumber,
} from '../utils/format';

const loading = ref(false);
const records = ref<ManualWorkOrderVO[]>([]);
const total = ref(0);
const page = ref(1);
const pageSize = ref(20);
const statusFilter = ref('');

const drawerVisible = ref(false);
const drawerLoading = ref(false);
const actionLoading = ref(false);
const activeWorkOrder = ref<ManualWorkOrderVO | null>(null);

// 敏感字段 60s 自动遮罩状态
const secretFields = ref<Record<string, string> | null>(null);
const secretCountdown = ref(0);
let countdownTimer: number | null = null;

function clearSecretState(): void {
  secretFields.value = null;
  secretCountdown.value = 0;
  if (countdownTimer !== null) {
    window.clearInterval(countdownTimer);
    countdownTimer = null;
  }
}

onBeforeUnmount(() => {
  clearSecretState();
});

async function fetchList(): Promise<void> {
  loading.value = true;
  try {
    const res = await listManualWorkOrders({
      status: statusFilter.value || undefined,
      page: page.value,
      pageSize: pageSize.value,
    });
    records.value = res.records ?? [];
    total.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载人工代充工单失败'));
  } finally {
    loading.value = false;
  }
}

async function openDrawer(id?: string): Promise<void> {
  if (!id) return;
  clearSecretState();
  drawerVisible.value = true;
  drawerLoading.value = true;
  try {
    activeWorkOrder.value = await getManualWorkOrder(id);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载工单详情失败'));
    drawerVisible.value = false;
  } finally {
    drawerLoading.value = false;
  }
}

function handleDrawerClose(): void {
  clearSecretState();
}

async function handleRevealSecret(): Promise<void> {
  const id = activeWorkOrder.value?.id;
  if (!id) return;
  try {
    await ElMessageBox.confirm(
      '本次解密查看顾客敏感资料将强制写入操作审计日志（audit_log），且 60 秒后自动重新遮罩。确认继续？',
      '敏感资料审计确认',
      { type: 'warning', confirmButtonText: '确认查看明文', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  actionLoading.value = true;
  try {
    const res = await revealManualSecret(id);
    secretFields.value = res.secretFields ?? {};
    secretCountdown.value = 60;
    if (countdownTimer !== null) {
      window.clearInterval(countdownTimer);
    }
    countdownTimer = window.setInterval(() => {
      secretCountdown.value -= 1;
      if (secretCountdown.value <= 0) {
        clearSecretState();
        ElMessage.info('敏感资料已超过 60 秒，已自动重新遮罩');
      }
    }, 1000);
    ElMessage.success('已解密敏感资料（60 秒后自动遮罩）');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '解密查看失败'));
  } finally {
    actionLoading.value = false;
  }
}

async function handleCopyField(val: string): Promise<void> {
  const ok = await copyToClipboard(val);
  if (ok) {
    ElMessage.success('已复制到剪贴板');
  } else {
    ElMessage.warning('复制失败，请手动选中复制');
  }
}

async function handleStart(): Promise<void> {
  const id = activeWorkOrder.value?.id;
  if (!id) return;
  actionLoading.value = true;
  try {
    activeWorkOrder.value = await startManualWorkOrder(id);
    ElMessage.success('已接单开始办理');
    await Promise.all([fetchList(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '接单失败'));
  } finally {
    actionLoading.value = false;
  }
}

// 完成弹窗
const completeDialogVisible = ref(false);
const completeForm = reactive({
  resultMessage: '',
  internalNote: '',
});

function openCompleteDialog(): void {
  completeForm.resultMessage = activeWorkOrder.value?.resultMessage ?? '';
  completeForm.internalNote = activeWorkOrder.value?.internalNote ?? '';
  completeDialogVisible.value = true;
}

async function submitComplete(): Promise<void> {
  const id = activeWorkOrder.value?.id;
  if (!id) return;
  actionLoading.value = true;
  try {
    activeWorkOrder.value = await completeManualWorkOrder(id, {
      resultMessage: completeForm.resultMessage.trim() || undefined,
      internalNote: completeForm.internalNote.trim() || undefined,
    });
    completeDialogVisible.value = false;
    ElMessage.success('工单已标记完成，建议立即一键擦除敏感资料');
    await Promise.all([fetchList(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '标记完成失败'));
  } finally {
    actionLoading.value = false;
  }
}

// 失败弹窗
const failDialogVisible = ref(false);
const failForm = reactive({
  failureReason: '',
  internalNote: '',
});

function openFailDialog(): void {
  failForm.failureReason = '';
  failForm.internalNote = activeWorkOrder.value?.internalNote ?? '';
  failDialogVisible.value = true;
}

async function submitFail(): Promise<void> {
  const id = activeWorkOrder.value?.id;
  if (!id) return;
  if (!failForm.failureReason.trim()) {
    ElMessage.warning('请填写明确的失败原因');
    return;
  }
  actionLoading.value = true;
  try {
    activeWorkOrder.value = await failManualWorkOrder(id, {
      failureReason: failForm.failureReason.trim(),
      internalNote: failForm.internalNote.trim() || undefined,
    });
    failDialogVisible.value = false;
    ElMessage.success('工单已标记失败');
    await Promise.all([fetchList(), refreshTopbarStatus()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '标记失败操作出错'));
  } finally {
    actionLoading.value = false;
  }
}

async function handleWipeSecret(): Promise<void> {
  const id = activeWorkOrder.value?.id;
  if (!id) return;
  try {
    await ElMessageBox.confirm(
      '擦除后该工单的加密敏感资料将永久清空且不可恢复，确认已交付完毕并立即擦除？',
      '一键擦除敏感资料',
      { type: 'warning', confirmButtonText: '确认永久擦除', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  actionLoading.value = true;
  try {
    activeWorkOrder.value = await wipeManualSecret(id);
    clearSecretState();
    ElMessage.success('敏感资料已安全擦除');
    await fetchList();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '擦除敏感资料失败'));
  } finally {
    actionLoading.value = false;
  }
}

onMounted(() => {
  void fetchList();
  const initialId = currentRoute.value.query.id;
  if (initialId) {
    void openDrawer(initialId);
  }
});
</script>

<template>
  <div class="page-stack">
    <el-card shadow="never" class="section-card">
      <div class="filter-bar">
        <el-select
          v-model="statusFilter"
          placeholder="工单状态"
          clearable
          style="width: 150px"
          @change="
            page = 1;
            fetchList();
          "
        >
          <el-option label="待接单" value="PENDING" />
          <el-option label="处理中" value="PROCESSING" />
          <el-option label="已完成" value="COMPLETED" />
          <el-option label="处理失败" value="FAILED" />
        </el-select>
        <el-button type="primary" :loading="loading" @click="fetchList">刷新列表</el-button>
      </div>

      <el-table v-loading="loading" :data="records" stripe border style="width: 100%">
        <el-table-column label="工单 / 订单号" min-width="200">
          <template #default="{ row }">
            <div class="mono-text">#{{ row.id }}</div>
            <el-link
              type="primary"
              class="mono-text"
              @click="navigateTo(`/orders/${row.orderNo}`)"
            >
              {{ row.orderNo }}
            </el-link>
          </template>
        </el-table-column>

        <el-table-column label="商品与买家" min-width="200">
          <template #default="{ row }">
            <div>{{ row.productNameSnapshot }} · {{ row.specNameSnapshot }}</div>
            <div class="muted-text">{{ row.buyerEmail }}</div>
          </template>
        </el-table-column>

        <el-table-column label="公开字段（publicFields）" min-width="240">
          <template #default="{ row }">
            <div
              v-if="row.publicFields && Object.keys(row.publicFields).length > 0"
              class="kv-list"
            >
              <div v-for="(val, key) in row.publicFields" :key="key" class="muted-text">
                <strong>{{ key }}:</strong> {{ val }}
              </div>
            </div>
            <span v-else class="muted-text">无公开字段</span>
          </template>
        </el-table-column>

        <el-table-column label="敏感资料状态" width="160">
          <template #default="{ row }">
            <el-tag v-if="row.secretWipedAt" size="small" type="info">
              已安全擦除
            </el-tag>
            <el-tag v-else-if="row.hasSecretFields" size="small" type="warning">
              加密存管中（需审计）
            </el-tag>
            <span v-else class="muted-text">无敏感字段</span>
          </template>
        </el-table-column>

        <el-table-column label="状态 / 创建时间" width="175">
          <template #default="{ row }">
            <el-tag size="small" :type="getManualStatusMeta(row.status).type">
              {{ getManualStatusMeta(row.status).label }}
            </el-tag>
            <div class="muted-text" style="margin-top: 4px">
              {{ formatShanghaiTime(row.createdAt) }}
            </div>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="primary" @click="openDrawer(row.id)">办理</el-button>
          </template>
        </el-table-column>
      </el-table>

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
              fetchList();
            }
          "
        />
      </div>
    </el-card>

    <!-- 工单办理抽屉 -->
    <el-drawer
      v-model="drawerVisible"
      title="人工代充工单办理"
      size="560px"
      @close="handleDrawerClose"
    >
      <div v-loading="drawerLoading" class="page-stack">
        <template v-if="activeWorkOrder">
          <!-- 完成后醒目擦除提示 -->
          <el-alert
            v-if="
              activeWorkOrder.status === 'COMPLETED' &&
              activeWorkOrder.hasSecretFields &&
              !activeWorkOrder.secretWipedAt
            "
            type="warning"
            show-icon
            :closable="false"
            title="工单已完成，请及时擦除顾客敏感资料"
          >
            <template #default>
              <el-button
                type="danger"
                size="small"
                :loading="actionLoading"
                style="margin-top: 8px"
                @click="handleWipeSecret"
              >
                一键擦除敏感资料
              </el-button>
            </template>
          </el-alert>

          <el-alert
            v-if="activeWorkOrder.secretWipedAt"
            type="success"
            show-icon
            :closable="false"
            :title="`已于 ${formatShanghaiTime(activeWorkOrder.secretWipedAt, false)} 安全擦除敏感资料（不可逆）`"
          />

          <el-descriptions :column="1" border size="small">
            <el-descriptions-item label="工单 ID / 订单号">
              <span class="mono-text">#{{ activeWorkOrder.id }} / {{ activeWorkOrder.orderNo }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="状态">
              <el-tag size="small" :type="getManualStatusMeta(activeWorkOrder.status).type">
                {{ getManualStatusMeta(activeWorkOrder.status).label }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="商品规格">
              {{ activeWorkOrder.productNameSnapshot }} · {{ activeWorkOrder.specNameSnapshot }}
            </el-descriptions-item>
            <el-descriptions-item label="买家邮箱">
              {{ activeWorkOrder.buyerEmail || '-' }}
            </el-descriptions-item>
            <el-descriptions-item label="开始 / 完成时间">
              {{ formatShanghaiTime(activeWorkOrder.startedAt) }} /
              {{ formatShanghaiTime(activeWorkOrder.completedAt) }}
            </el-descriptions-item>
            <el-descriptions-item v-if="activeWorkOrder.resultMessage" label="交付说明">
              {{ activeWorkOrder.resultMessage }}
            </el-descriptions-item>
            <el-descriptions-item v-if="activeWorkOrder.failureReason" label="失败原因">
              <span style="color: #dc2626">{{ activeWorkOrder.failureReason }}</span>
            </el-descriptions-item>
            <el-descriptions-item v-if="activeWorkOrder.internalNote" label="内部备注">
              {{ activeWorkOrder.internalNote }}
            </el-descriptions-item>
          </el-descriptions>

          <!-- 公开字段 -->
          <el-card shadow="never" class="section-card">
            <template #header><span class="card-title">顾客公开字段（publicFields）</span></template>
            <div
              v-if="
                activeWorkOrder.publicFields &&
                Object.keys(activeWorkOrder.publicFields).length > 0
              "
              class="kv-list"
            >
              <div
                v-for="(val, key) in activeWorkOrder.publicFields"
                :key="key"
                class="kv-row"
              >
                <div>
                  <strong>{{ key }}：</strong>
                  <span>{{ val }}</span>
                </div>
                <el-button size="small" text type="primary" @click="handleCopyField(val)">
                  复制
                </el-button>
              </div>
            </div>
            <div v-else class="muted-text">无公开字段</div>
          </el-card>

          <!-- 敏感字段加密区 -->
          <el-card shadow="never" class="section-card">
            <template #header>
              <div class="card-toolbar">
                <span class="card-title">敏感资料区（默认折叠加密）</span>
                <el-tag v-if="secretCountdown > 0" type="danger" size="small">
                  {{ secretCountdown }}s 后自动遮罩
                </el-tag>
              </div>
            </template>

            <div v-if="activeWorkOrder.secretWipedAt" class="muted-text">
              敏感资料已于 {{ formatShanghaiTime(activeWorkOrder.secretWipedAt, false) }} 永久擦除。
            </div>
            <div v-else-if="!activeWorkOrder.hasSecretFields" class="muted-text">
              该工单不包含敏感字段。
            </div>
            <template v-else>
              <div v-if="!secretFields" class="secret-masked-box">
                <div class="muted-text" style="margin-bottom: 10px">
                  敏感资料已加密存储，点击下方按钮需完成审计确认后方可明文展示（60 秒自动遮罩）。
                </div>
                <el-button
                  type="warning"
                  :loading="actionLoading"
                  @click="handleRevealSecret"
                >
                  解密查看敏感资料（记入审计日志）
                </el-button>
              </div>
              <div v-else class="kv-list">
                <div
                  v-for="(val, key) in secretFields"
                  :key="key"
                  class="kv-row"
                  style="background: #fffbeb; border-color: #fde68a"
                >
                  <div>
                    <strong>{{ key }}：</strong>
                    <span class="mono-text">{{ val }}</span>
                  </div>
                  <el-button size="small" text type="primary" @click="handleCopyField(val)">
                    复制
                  </el-button>
                </div>
                <div style="text-align: right; margin-top: 6px">
                  <el-button size="small" @click="clearSecretState">立即重新遮罩</el-button>
                </div>
              </div>
            </template>
          </el-card>

          <!-- 操作按钮组 -->
          <div style="display: flex; gap: 10px; flex-wrap: wrap">
            <el-button
              v-if="activeWorkOrder.status === 'PENDING'"
              type="primary"
              :loading="actionLoading"
              @click="handleStart"
            >
              接单开始处理（start）
            </el-button>
            <el-button
              v-if="activeWorkOrder.status === 'PENDING' || activeWorkOrder.status === 'PROCESSING'"
              type="success"
              :loading="actionLoading"
              @click="openCompleteDialog"
            >
              标记已完成（complete）
            </el-button>
            <el-button
              v-if="activeWorkOrder.status === 'PENDING' || activeWorkOrder.status === 'PROCESSING'"
              type="danger"
              plain
              :loading="actionLoading"
              @click="openFailDialog"
            >
              标记失败（fail）
            </el-button>
            <el-button
              v-if="activeWorkOrder.hasSecretFields && !activeWorkOrder.secretWipedAt"
              type="danger"
              :loading="actionLoading"
              @click="handleWipeSecret"
            >
              擦除敏感资料（wipe-secret）
            </el-button>
          </div>
        </template>
      </div>
    </el-drawer>

    <!-- 完成工单 Dialog -->
    <el-dialog v-model="completeDialogVisible" title="标记工单已完成" width="460px">
      <el-form label-position="top">
        <el-form-item label="交付说明（可选，对买家展示）">
          <el-input
            v-model="completeForm.resultMessage"
            type="textarea"
            :rows="3"
            placeholder="如：已完成充值，请刷新账号查收"
          />
        </el-form-item>
        <el-form-item label="内部备注（可选）">
          <el-input v-model="completeForm.internalNote" placeholder="仅后台可见备注" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="completeDialogVisible = false">取消</el-button>
        <el-button type="success" :loading="actionLoading" @click="submitComplete">确认完成</el-button>
      </template>
    </el-dialog>

    <!-- 标记失败 Dialog -->
    <el-dialog v-model="failDialogVisible" title="标记工单处理失败" width="460px">
      <el-form label-position="top">
        <el-form-item label="失败原因（必填）" required>
          <el-input
            v-model="failForm.failureReason"
            type="textarea"
            :rows="3"
            placeholder="如：账号密码错误或风控受限，无法代充"
          />
        </el-form-item>
        <el-form-item label="内部备注（可选）">
          <el-input v-model="failForm.internalNote" placeholder="仅后台可见备注" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="failDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="actionLoading" @click="submitFail">确认标记失败</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.secret-masked-box {
  padding: 14px;
  border: 1px dashed #cbd5e1;
  border-radius: 8px;
  background: #f8fafc;
  text-align: center;
}
</style>
