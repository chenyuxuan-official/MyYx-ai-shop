<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type {
  InventoryLogVO,
  SpecSummaryVO,
  VoucherCodeItemVO,
  VoucherImportResultVO,
  VoucherPoolVO,
} from '@shop/api-types';
import {
  createVoucherPool,
  importVoucherCodes,
  invalidateVoucherCode,
  listInventoryLogs,
  listSpecs,
  listVoucherCodes,
  listVoucherPools,
  revealVoucherCode,
  updateVoucherPool,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { currentRoute, navigateTo } from '../router';
import UpstreamCardVaultTab from '../components/UpstreamCardVaultTab.vue';
import {
  copyToClipboard,
  formatShanghaiTime,
  getPoolStatusMeta,
  getVoucherStatusMeta,
  toSafeNumber,
} from '../utils/format';

const activeTab = ref('pools');
const upstreamRecyclableCount = ref(0);
const vaultTabRef = ref<InstanceType<typeof UpstreamCardVaultTab> | null>(null);
const loadingPools = ref(false);
const pools = ref<VoucherPoolVO[]>([]);
const specs = ref<SpecSummaryVO[]>([]);
const selectedPoolId = ref('');
const lowStockOnly = ref(false);
const highlightedSpecId = ref('');

// 卡密列表
const loadingCodes = ref(false);
const codeStatusFilter = ref('');
const codePage = ref(1);
const codePageSize = ref(20);
const codeRecords = ref<VoucherCodeItemVO[]>([]);
const codeTotal = ref(0);

// 库存流水
const loadingLogs = ref(false);
const logPoolFilter = ref('');
const logPage = ref(1);
const logPageSize = ref(20);
const logRecords = ref<InventoryLogVO[]>([]);
const logTotal = ref(0);

const displayedPools = computed<VoucherPoolVO[]>(() => {
  if (lowStockOnly.value) {
    return pools.value.filter((p) => Boolean(p.lowStock));
  }
  return pools.value;
});

const selectedPool = computed(
  () => pools.value.find((p) => p.id === selectedPoolId.value) ?? null,
);

function syncPoolFromQuery(): void {
  const query = currentRoute.value.query;
  lowStockOnly.value = query.lowStockOnly === 'true';
  highlightedSpecId.value = query.specId ?? '';
  if (query.tab === 'upstream' || query.tab === 'logs' || query.tab === 'pools') {
    activeTab.value = query.tab;
    if (query.tab === 'logs') void loadLogs();
  }

  if (highlightedSpecId.value && pools.value.length > 0) {
    const matched = pools.value.find((p) => p.specId === highlightedSpecId.value);
    if (matched?.id && matched.id !== selectedPoolId.value) {
      selectedPoolId.value = matched.id;
      codePage.value = 1;
      void loadCodes();
    }
  }
}

function handleLowStockSwitchChange(val: string | number | boolean): void {
  const checked = Boolean(val);
  lowStockOnly.value = checked;
  navigateTo('/vouchers', {
    replace: true,
    query: {
      specId: highlightedSpecId.value || undefined,
      lowStockOnly: checked ? 'true' : undefined,
    },
  });
}

function getPoolRowClass({ row }: { row: VoucherPoolVO }): string {
  if (row.id && row.id === selectedPoolId.value) {
    return 'is-selected-pool-row';
  }
  return '';
}

async function loadPoolsAndSpecs(): Promise<void> {
  loadingPools.value = true;
  try {
    const [poolList, specList] = await Promise.all([listVoucherPools(), listSpecs()]);
    pools.value = poolList;
    specs.value = specList;

    const targetSpecId = currentRoute.value.query.specId;
    if (targetSpecId) {
      highlightedSpecId.value = targetSpecId;
      const matched = poolList.find((p) => p.specId === targetSpecId);
      if (matched?.id) {
        selectedPoolId.value = matched.id;
        codePage.value = 1;
        void loadCodes();
        return;
      }
    }

    if (!selectedPoolId.value && poolList.length > 0 && poolList[0].id) {
      selectedPoolId.value = poolList[0].id;
      void loadCodes();
    }
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载卡密库存池失败'));
  } finally {
    loadingPools.value = false;
  }
}

async function loadCodes(): Promise<void> {
  if (!selectedPoolId.value) return;
  loadingCodes.value = true;
  try {
    const res = await listVoucherCodes(selectedPoolId.value, {
      status: codeStatusFilter.value || undefined,
      page: codePage.value,
      pageSize: codePageSize.value,
    });
    codeRecords.value = res.records ?? [];
    codeTotal.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载卡密明细失败'));
  } finally {
    loadingCodes.value = false;
  }
}

async function loadLogs(): Promise<void> {
  loadingLogs.value = true;
  try {
    const res = await listInventoryLogs({
      poolId: logPoolFilter.value || undefined,
      page: logPage.value,
      pageSize: logPageSize.value,
    });
    logRecords.value = res.records ?? [];
    logTotal.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载库存流水失败'));
  } finally {
    loadingLogs.value = false;
  }
}

function selectPool(pool: VoucherPoolVO): void {
  if (!pool.id) return;
  selectedPoolId.value = pool.id;
  highlightedSpecId.value = pool.specId ?? '';
  codePage.value = 1;
  void loadCodes();
}

// 库存池新增/编辑
const poolDialogVisible = ref(false);
const poolSaving = ref(false);
const editingPoolId = ref<string | null>(null);
const poolForm = reactive({
  specId: '',
  name: '',
  lowStockThreshold: 5,
  status: 'ACTIVE',
});

function openCreatePool(): void {
  editingPoolId.value = null;
  poolForm.specId = highlightedSpecId.value || specs.value[0]?.id || '';
  poolForm.name = '';
  poolForm.lowStockThreshold = 5;
  poolForm.status = 'ACTIVE';
  poolDialogVisible.value = true;
}

function openEditPool(pool: VoucherPoolVO): void {
  editingPoolId.value = pool.id ?? null;
  poolForm.specId = pool.specId ?? '';
  poolForm.name = pool.name ?? '';
  poolForm.lowStockThreshold = pool.lowStockThreshold ?? 5;
  poolForm.status = pool.status === 'PAUSED' ? 'PAUSED' : 'ACTIVE';
  poolDialogVisible.value = true;
}

async function submitPool(): Promise<void> {
  if (!poolForm.specId || !poolForm.name.trim()) {
    ElMessage.warning('请选择关联规格并填写库存池名称');
    return;
  }
  poolSaving.value = true;
  try {
    const body = {
      specId: poolForm.specId,
      name: poolForm.name.trim(),
      lowStockThreshold: poolForm.lowStockThreshold,
      status: poolForm.status,
    };
    if (editingPoolId.value) {
      await updateVoucherPool(editingPoolId.value, body);
      ElMessage.success('库存池已更新');
    } else {
      await createVoucherPool(body);
      ElMessage.success('库存池已创建');
    }
    poolDialogVisible.value = false;
    await loadPoolsAndSpecs();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存库存池失败'));
  } finally {
    poolSaving.value = false;
  }
}

// 批量导入（多行粘贴 + .txt 文件上传）
const importDialogVisible = ref(false);
const importing = ref(false);
const importPool = ref<VoucherPoolVO | null>(null);
const importForm = reactive({
  batchNo: '',
  codesText: '',
  autoFulfill: true,
});
const importResult = ref<VoucherImportResultVO | null>(null);

const nonEmptyLineCount = computed(() =>
  importForm.codesText
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0).length,
);

function openImportDialog(pool: VoucherPoolVO): void {
  importPool.value = pool;
  importForm.batchNo = `BATCH-${new Date().toISOString().slice(0, 10).replace(/-/g, '')}`;
  importForm.codesText = '';
  importForm.autoFulfill = true;
  importResult.value = null;
  importDialogVisible.value = true;
}

async function handleTxtFileChange(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  if (!file.name.toLowerCase().endsWith('.txt')) {
    ElMessage.warning('仅支持上传 .txt 文本文件');
    input.value = '';
    return;
  }
  try {
    const text = await file.text();
    importForm.codesText = importForm.codesText.trim()
      ? `${importForm.codesText.trim()}\n${text.trim()}`
      : text.trim();
    ElMessage.success(`已读取 ${file.name}`);
  } catch {
    ElMessage.error('读取文件失败');
  } finally {
    input.value = '';
  }
}

async function submitImport(): Promise<void> {
  if (!importPool.value?.id) return;
  if (nonEmptyLineCount.value === 0) {
    ElMessage.warning('请粘贴至少一条卡密或上传 .txt 文件');
    return;
  }
  importing.value = true;
  try {
    importResult.value = await importVoucherCodes(importPool.value.id, {
      batchNo: importForm.batchNo.trim() || undefined,
      codesText: importForm.codesText,
      autoFulfill: importForm.autoFulfill,
    });
    ElMessage.success('批量导入完成');
    await Promise.all([loadPoolsAndSpecs(), loadCodes()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '批量导入卡密失败'));
  } finally {
    importing.value = false;
  }
}

function goToWaitingOrders(): void {
  importDialogVisible.value = false;
  navigateTo('/orders', {
    query: {
      needsAttention: 'true',
      attentionReason: 'OUT_OF_STOCK',
    },
  });
}

// 审计显密 & 作废
async function handleRevealCode(code: VoucherCodeItemVO): Promise<void> {
  if (!code.id) return;
  try {
    await ElMessageBox.confirm(
      `查看卡密 #${code.id}（${code.codeMask}）明文将被系统安全审计记录，确认继续？`,
      '显密安全确认',
      { type: 'warning', confirmButtonText: '确认查看明文', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  try {
    const res = await revealVoucherCode(code.id);
    const plain = res.code ?? '';
    await ElMessageBox.alert(plain || '(空)', `卡密明文（#${code.id}）`, {
      confirmButtonText: '复制并关闭',
      callback: async () => {
        if (plain) {
          await copyToClipboard(plain);
          ElMessage.success('卡密明文已复制');
        }
      },
    });
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '查看卡密明文失败'));
  }
}

async function handleInvalidateCode(code: VoucherCodeItemVO): Promise<void> {
  if (!code.id) return;
  let reason = '';
  try {
    const promptRes = await ElMessageBox.prompt(
      '作废后该卡密将不可再发放，后续可重新导入正确库存池。请输入作废原因：',
      `作废卡密 ${code.codeMask}`,
      {
        confirmButtonText: '确认作废',
        cancelButtonText: '取消',
        inputPlaceholder: '如：误导入错误库存池 / 上游已回收',
      },
    );
    reason = promptRes.value ?? '';
  } catch {
    return;
  }
  try {
    await invalidateVoucherCode(code.id, { reason: reason.trim() || undefined });
    ElMessage.success('卡密已作废');
    await Promise.all([loadPoolsAndSpecs(), loadCodes()]);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '作废卡密失败'));
  }
}

watch(
  () => currentRoute.value.query,
  () => {
    if (currentRoute.value.name === 'vouchers') {
      syncPoolFromQuery();
    }
  },
);

function handleTabChange(name: string | number): void {
  const tabName = String(name);
  if (tabName === 'logs') void loadLogs();
  if (tabName === 'upstream') vaultTabRef.value?.reload();
  navigateTo('/vouchers', {
    replace: true,
    query: {
      ...currentRoute.value.query,
      tab: tabName === 'pools' ? undefined : tabName,
    },
  });
}

onMounted(() => {
  lowStockOnly.value = currentRoute.value.query.lowStockOnly === 'true';
  highlightedSpecId.value = currentRoute.value.query.specId ?? '';
  const queryTab = currentRoute.value.query.tab;
  if (queryTab === 'upstream' || queryTab === 'logs' || queryTab === 'pools') {
    activeTab.value = queryTab;
  }
  void loadPoolsAndSpecs();
  if (activeTab.value === 'logs') {
    void loadLogs();
  }
});
</script>

<template>
  <div class="page-stack">
    <el-tabs v-model="activeTab" @tab-change="handleTabChange">
      <el-tab-pane label="库存池与卡密明细" name="pools">
        <div class="page-stack">
          <el-card shadow="never" class="section-card">
            <template #header>
              <div class="card-toolbar">
                <div style="display: flex; align-items: center; gap: 14px; flex-wrap: wrap">
                  <span class="card-title">卡密库存池</span>
                  <div class="low-stock-toggle">
                    <span class="muted-text">仅看低库存池</span>
                    <el-switch
                      v-model="lowStockOnly"
                      size="small"
                      @change="handleLowStockSwitchChange"
                    />
                  </div>
                </div>
                <div style="display: flex; gap: 8px">
                  <el-button size="small" @click="loadPoolsAndSpecs">刷新</el-button>
                  <el-button size="small" type="primary" @click="openCreatePool">
                    + 新建库存池
                  </el-button>
                </div>
              </div>
            </template>

            <el-table
              v-loading="loadingPools"
              :data="displayedPools"
              border
              style="width: 100%"
              :row-class-name="getPoolRowClass"
            >
              <el-table-column label="库存池名称" min-width="210">
                <template #default="{ row }">
                  <el-link type="primary" @click="selectPool(row)">
                    {{ row.name }}
                  </el-link>
                  <el-tag
                    v-if="row.id === selectedPoolId"
                    size="small"
                    type="primary"
                    effect="plain"
                    style="margin-left: 6px"
                  >
                    当前查看
                  </el-tag>
                  <el-tag v-if="row.lowStock" size="small" type="danger" style="margin-left: 6px">
                    低库存预警
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="specName" label="关联规格" min-width="170" />
              <el-table-column label="可用 / 已发 / 作废" width="180">
                <template #default="{ row }">
                  <strong :style="{ color: row.lowStock ? '#dc2626' : '#16a34a' }">
                    {{ row.availableCount ?? 0 }}
                  </strong>
                  / {{ row.deliveredCount ?? 0 }} / {{ row.invalidCount ?? 0 }}
                </template>
              </el-table-column>
              <el-table-column prop="lowStockThreshold" label="预警阈值" width="95" />
              <el-table-column label="状态" width="95">
                <template #default="{ row }">
                  <el-tag size="small" :type="getPoolStatusMeta(row.status).type">
                    {{ getPoolStatusMeta(row.status).label }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="230" fixed="right">
                <template #default="{ row }">
                  <el-button size="small" type="primary" @click="openImportDialog(row)">
                    批量导入
                  </el-button>
                  <el-button size="small" @click="selectPool(row)">看卡密</el-button>
                  <el-button size="small" text @click="openEditPool(row)">编辑</el-button>
                </template>
              </el-table-column>
              <template #empty>
                <el-empty
                  :description="lowStockOnly ? '当前暂无低库存预警卡密池' : '暂无卡密库存池'"
                  :image-size="56"
                />
              </template>
            </el-table>
          </el-card>

          <!-- 当前选中池的卡密掩码列表 -->
          <el-card shadow="never" class="section-card">
            <template #header>
              <div class="card-toolbar">
                <span class="card-title">
                  卡密明细（默认脱敏）{{ selectedPool ? `· ${selectedPool.name}` : '' }}
                </span>
                <div style="display: flex; gap: 8px; align-items: center">
                  <el-select
                    v-model="selectedPoolId"
                    placeholder="选择库存池"
                    style="width: 210px"
                    @change="
                      codePage = 1;
                      loadCodes();
                    "
                  >
                    <el-option
                      v-for="p in pools"
                      :key="p.id"
                      :label="p.name || p.id || ''"
                      :value="p.id || ''"
                    />
                  </el-select>
                  <el-select
                    v-model="codeStatusFilter"
                    placeholder="状态筛选"
                    clearable
                    style="width: 130px"
                    @change="
                      codePage = 1;
                      loadCodes();
                    "
                  >
                    <el-option label="可用" value="AVAILABLE" />
                    <el-option label="已锁定" value="RESERVED" />
                    <el-option label="已发卡" value="DELIVERED" />
                    <el-option label="已作废" value="INVALID" />
                  </el-select>
                </div>
              </div>
            </template>

            <el-table v-loading="loadingCodes" :data="codeRecords" stripe border size="small">
              <el-table-column prop="id" label="编号" width="110" />
              <el-table-column label="卡密掩码" min-width="210">
                <template #default="{ row }"><span class="mono-text">{{ row.codeMask }}</span></template>
              </el-table-column>
              <el-table-column prop="batchNo" label="批次号" min-width="150" />
              <el-table-column label="状态" width="100">
                <template #default="{ row }">
                  <el-tag size="small" :type="getVoucherStatusMeta(row.status).type">
                    {{ getVoucherStatusMeta(row.status).label }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="orderId" label="关联订单编号" width="130" />
              <el-table-column label="入库 / 发卡时间" width="170">
                <template #default="{ row }">
                  <div>{{ formatShanghaiTime(row.createdAt) }}</div>
                  <div v-if="row.deliveredAt" class="muted-text">
                    发：{{ formatShanghaiTime(row.deliveredAt) }}
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="170" fixed="right">
                <template #default="{ row }">
                  <el-button size="small" type="warning" plain @click="handleRevealCode(row)">
                    查看明文
                  </el-button>
                  <el-button
                    v-if="row.status === 'AVAILABLE'"
                    size="small"
                    type="danger"
                    plain
                    @click="handleInvalidateCode(row)"
                  >
                    作废
                  </el-button>
                </template>
              </el-table-column>
            </el-table>

            <div class="pager-row">
              <el-pagination
                background
                layout="total, prev, pager, next"
                :current-page="codePage"
                :page-size="codePageSize"
                :total="codeTotal"
                @current-change="
                  (next: number) => {
                    codePage = next;
                    loadCodes();
                  }
                "
              />
            </div>
          </el-card>
        </div>
      </el-tab-pane>

      <el-tab-pane label="库存变更流水" name="logs">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-select
              v-model="logPoolFilter"
              placeholder="按库存池筛选"
              clearable
              style="width: 220px"
              @change="
                logPage = 1;
                loadLogs();
              "
            >
              <el-option
                v-for="p in pools"
                :key="p.id"
                :label="p.name || p.id || ''"
                :value="p.id || ''"
              />
            </el-select>
            <el-button type="primary" :loading="loadingLogs" @click="loadLogs">刷新流水</el-button>
          </div>

          <el-table v-loading="loadingLogs" :data="logRecords" stripe border size="small">
            <el-table-column prop="id" label="流水号" width="110" />
            <el-table-column prop="poolId" label="库存池编号" width="105" />
            <el-table-column prop="action" label="动作" width="130" />
            <el-table-column prop="batchNo" label="批次号" min-width="140" />
            <el-table-column prop="voucherCodeId" label="卡密编号" width="110" />
            <el-table-column prop="orderId" label="订单编号" width="110" />
            <el-table-column prop="reason" label="说明" min-width="180" />
            <el-table-column label="时间" width="170">
              <template #default="{ row }">{{ formatShanghaiTime(row.createdAt) }}</template>
            </el-table-column>
          </el-table>

          <div class="pager-row">
            <el-pagination
              background
              layout="total, prev, pager, next"
              :current-page="logPage"
              :page-size="logPageSize"
              :total="logTotal"
              @current-change="
                (next: number) => {
                  logPage = next;
                  loadLogs();
                }
              "
            />
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane name="upstream">
        <template #label>
          <span class="vault-tab-label">
            <span>上游出卡台账</span>
            <span v-if="upstreamRecyclableCount > 0" class="vault-tab-badge">
              {{ upstreamRecyclableCount }} 待回收
            </span>
          </span>
        </template>
        <UpstreamCardVaultTab
          ref="vaultTabRef"
          :pools="pools"
          @recycled="loadPoolsAndSpecs"
          @summary-change="(count) => (upstreamRecyclableCount = count)"
        />
      </el-tab-pane>
    </el-tabs>

    <!-- 新建/编辑库存池 Dialog -->
    <el-dialog
      v-model="poolDialogVisible"
      :title="editingPoolId ? '编辑卡密库存池' : '新建卡密库存池'"
      width="460px"
    >
      <el-form label-position="top">
        <el-form-item label="关联商品规格" required>
          <el-select v-model="poolForm.specId" style="width: 100%" :disabled="Boolean(editingPoolId)">
            <el-option
              v-for="spec in specs"
              :key="spec.id"
              :label="`${spec.name} (#${spec.id})`"
              :value="spec.id || ''"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="库存池名称" required>
          <el-input v-model="poolForm.name" placeholder="如：ChatGPT Plus 月卡主池" />
        </el-form-item>
        <el-form-item label="低库存预警阈值">
          <el-input-number v-model="poolForm.lowStockThreshold" :min="0" :max="10000" />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="poolForm.status">
            <el-radio value="ACTIVE">启用</el-radio>
            <el-radio value="PAUSED">暂停</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="poolDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="poolSaving" @click="submitPool">保存</el-button>
      </template>
    </el-dialog>

    <!-- 批量导入弹窗 -->
    <el-dialog
      v-model="importDialogVisible"
      :title="`批量导入卡密 · ${importPool?.name ?? ''}`"
      width="620px"
    >
      <el-form label-position="top">
        <el-form-item label="批次号（可选）">
          <el-input v-model="importForm.batchNo" placeholder="如：BATCH-20261229-01" />
        </el-form-item>

        <el-form-item label="导入 .txt 文件（每行一条卡密）">
          <input type="file" accept=".txt,text/plain" @change="handleTxtFileChange" />
        </el-form-item>

        <el-form-item :label="`多行粘贴卡密文本（当前非空行数：${nonEmptyLineCount}）`" required>
          <el-input
            v-model="importForm.codesText"
            type="textarea"
            :rows="8"
            placeholder="每行粘贴一条卡密，系统将自动去重忽略重复卡密"
          />
        </el-form-item>

        <el-form-item style="margin-bottom: 4px">
          <el-checkbox v-model="importForm.autoFulfill">
            导入后自动按付款顺序补发待补货订单
          </el-checkbox>
          <div class="muted-text" style="width: 100%; font-size: 12px; line-height: 1.45">
            勾选后将按付款先后顺序自动发卡并触发交付邮件；取消勾选则仅入库，可稍后在订单详情手动重试补发。
          </div>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="importResult"
        :type="(importResult.remainingWaitingOrders ?? 0) > 0 ? 'warning' : 'success'"
        show-icon
        :closable="false"
        style="margin-top: 12px"
        :title="`导入完成（批次 ${importResult.batchNo ?? '-'}）`"
      >
        <template #default>
          <div>
            成功入库：<strong>{{ importResult.successCount ?? 0 }}</strong> 条 ·
            重复忽略：<strong>{{ importResult.duplicateCount ?? 0 }}</strong> 条 ·
            格式失败：<strong>{{ importResult.failedLines?.length ?? 0 }}</strong> 条
          </div>
          <div style="margin-top: 4px">
            自动补发待补货订单：<strong>{{ importResult.autoFulfilledOrders ?? 0 }}</strong> 单 ·
            剩余待补发：<strong>{{ importResult.remainingWaitingOrders ?? 0 }}</strong> 单
          </div>
          <div
            v-if="(importResult.remainingWaitingOrders ?? 0) > 0"
            class="remaining-waiting-tip"
          >
            <span>仍有 {{ importResult.remainingWaitingOrders }} 单待补发，请继续导入卡密补货或前往待处理订单查看。</span>
            <el-button size="small" type="warning" link @click="goToWaitingOrders">
              前往待处理订单 →
            </el-button>
          </div>
          <div v-if="(importResult.failedLines?.length ?? 0) > 0" style="color: #dc2626; margin-top: 4px">
            失败行号：{{ importResult.failedLines?.join(', ') }}
          </div>
        </template>
      </el-alert>

      <template #footer>
        <el-button @click="importDialogVisible = false">关闭</el-button>
        <el-button type="primary" :loading="importing" @click="submitImport">
          提交导入（{{ nonEmptyLineCount }} 条）
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.low-stock-toggle {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.remaining-waiting-tip {
  margin-top: 6px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

:deep(.is-selected-pool-row td) {
  background-color: #fdf3e3 !important;
}

.vault-tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.vault-tab-badge {
  font-size: 10.5px;
  font-weight: 700;
  line-height: 1.4;
  padding: 1px 6px;
  border-radius: 999px;
  background: #fff3e0;
  color: #c2410c;
  border: 1px solid #fdba74;
}
</style>
