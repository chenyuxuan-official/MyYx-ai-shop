<script setup lang="ts">
import { onMounted, reactive, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import type { AdminOrderSummaryVO } from '@shop/api-types';
import { listOrders } from '../api/admin';
import { getErrorMessage } from '../api/client';
import ManualWorkOrderDrawer from '../components/ManualWorkOrderDrawer.vue';
import OrderStatusTags from '../components/OrderStatusTags.vue';
import { currentRoute, navigateTo } from '../router';
import {
  ATTENTION_REASON_OPTIONS,
  FULFILLMENT_STATUS_OPTIONS,
  ORDER_STATUS_OPTIONS,
  PAYMENT_STATUS_OPTIONS,
  formatAmount,
  formatShanghaiTime,
  getDeliverySourceMeta,
  getFulfillmentTypeMeta,
  getManualStatusMeta,
  normalizeFulfillmentType,
  toSafeNumber,
} from '../utils/format';

const loading = ref(false);
const records = ref<AdminOrderSummaryVO[]>([]);
const total = ref(0);
const page = ref(1);
const pageSize = ref(20);

const filters = reactive({
  orderNo: '',
  email: '',
  fulfillmentType: '' as '' | 'VOUCHER' | 'UPSTREAM_API' | 'MANUAL',
  orderStatus: '',
  paymentStatus: '',
  fulfillmentStatus: '',
  attentionReason: '',
  needsAttentionOnly: false,
  dateRange: [] as string[],
});

// 人工代充工单抽屉
const manualDrawerVisible = ref(false);
const activeWorkOrderId = ref('');

let isSyncingFromRoute = false;

function buildUrlQuery(extraWorkOrderId?: string): Record<string, string | undefined> {
  return {
    fulfillmentType: filters.fulfillmentType || undefined,
    paymentStatus: filters.paymentStatus || undefined,
    orderStatus: filters.orderStatus || undefined,
    fulfillmentStatus: filters.fulfillmentStatus || undefined,
    needsAttention: filters.needsAttentionOnly ? 'true' : undefined,
    attentionReason: filters.attentionReason || undefined,
    orderNo: filters.orderNo.trim() || undefined,
    email: filters.email.trim() || undefined,
    workOrderId: extraWorkOrderId || undefined,
  };
}

function syncFiltersToUrl(extraWorkOrderId?: string): void {
  if (isSyncingFromRoute) return;
  navigateTo('/orders', {
    replace: true,
    query: buildUrlQuery(extraWorkOrderId),
  });
}

function applyRouteQuery(query: Record<string, string>): void {
  isSyncingFromRoute = true;
  try {
    filters.fulfillmentType = normalizeFulfillmentType(query.fulfillmentType);
    filters.orderStatus = query.orderStatus ?? '';
    filters.paymentStatus = query.paymentStatus ?? '';
    filters.fulfillmentStatus = query.fulfillmentStatus ?? '';
    filters.attentionReason = query.attentionReason ?? '';
    filters.orderNo = query.orderNo ?? '';
    filters.email = query.email ?? '';
    filters.needsAttentionOnly = query.needsAttention === 'true';

    const workOrderId = query.workOrderId || query.id || '';
    if (workOrderId) {
      activeWorkOrderId.value = workOrderId;
      manualDrawerVisible.value = true;
    }
  } finally {
    isSyncingFromRoute = false;
  }
}

async function fetchOrders(): Promise<void> {
  loading.value = true;
  try {
    const res = await listOrders({
      orderNo: filters.orderNo.trim() || undefined,
      email: filters.email.trim() || undefined,
      fulfillmentType: filters.fulfillmentType || undefined,
      orderStatus: filters.orderStatus || undefined,
      paymentStatus: filters.paymentStatus || undefined,
      fulfillmentStatus: filters.fulfillmentStatus || undefined,
      needsAttention: filters.needsAttentionOnly ? true : undefined,
      attentionReason: filters.attentionReason || undefined,
      from: filters.dateRange[0] || undefined,
      to: filters.dateRange[1] || undefined,
      page: page.value,
      pageSize: pageSize.value,
    });
    records.value = res.records ?? [];
    total.value = toSafeNumber(res.total);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '查询订单列表失败'));
  } finally {
    loading.value = false;
  }
}

function handleSegmentChange(nextType: '' | 'VOUCHER' | 'UPSTREAM_API' | 'MANUAL'): void {
  filters.fulfillmentType = nextType;
  page.value = 1;
  syncFiltersToUrl();
  void fetchOrders();
}

function handleAttentionSwitchChange(): void {
  page.value = 1;
  syncFiltersToUrl();
  void fetchOrders();
}

function handleSearch(): void {
  page.value = 1;
  syncFiltersToUrl();
  void fetchOrders();
}

function handleReset(): void {
  filters.orderNo = '';
  filters.email = '';
  filters.fulfillmentType = '';
  filters.orderStatus = '';
  filters.paymentStatus = '';
  filters.fulfillmentStatus = '';
  filters.attentionReason = '';
  filters.needsAttentionOnly = false;
  filters.dateRange = [];
  page.value = 1;
  syncFiltersToUrl();
  void fetchOrders();
}

function handlePageChange(next: number): void {
  page.value = next;
  void fetchOrders();
}

function openManualDrawer(workOrderId?: string): void {
  if (!workOrderId) return;
  activeWorkOrderId.value = workOrderId;
  manualDrawerVisible.value = true;
  syncFiltersToUrl(workOrderId);
}

function handleDrawerVisibleChange(visible: boolean): void {
  manualDrawerVisible.value = visible;
  if (!visible) {
    activeWorkOrderId.value = '';
    syncFiltersToUrl();
  }
}

watch(
  () => currentRoute.value.query,
  (nextQuery) => {
    if (currentRoute.value.name !== 'orders') return;
    const prevSnapshot = JSON.stringify(buildUrlQuery(manualDrawerVisible.value ? activeWorkOrderId.value : undefined));
    applyRouteQuery(nextQuery);
    const nextSnapshot = JSON.stringify(buildUrlQuery(manualDrawerVisible.value ? activeWorkOrderId.value : undefined));
    if (prevSnapshot !== nextSnapshot) {
      page.value = 1;
      void fetchOrders();
    }
  },
);

onMounted(() => {
  applyRouteQuery(currentRoute.value.query);
  void fetchOrders();
});
</script>

<template>
  <div class="page-stack">
    <el-card shadow="never" class="section-card">
      <!-- 顶部履约类型分段切换 + 仅看待处理开关 -->
      <div class="orders-top-bar">
        <div class="segment-group" role="tablist" aria-label="发货方式筛选">
          <button
            type="button"
            class="segment-btn"
            :class="{ 'is-active': filters.fulfillmentType === '' }"
            @click="handleSegmentChange('')"
          >
            全部订单
          </button>
          <button
            type="button"
            class="segment-btn"
            :class="{ 'is-active': filters.fulfillmentType === 'VOUCHER' }"
            @click="handleSegmentChange('VOUCHER')"
          >
            自动发卡
          </button>
          <button
            type="button"
            class="segment-btn"
            :class="{ 'is-active': filters.fulfillmentType === 'UPSTREAM_API' }"
            @click="handleSegmentChange('UPSTREAM_API')"
          >
            上游自动发卡
          </button>
          <button
            type="button"
            class="segment-btn"
            :class="{ 'is-active': filters.fulfillmentType === 'MANUAL' }"
            @click="handleSegmentChange('MANUAL')"
          >
            人工代充
          </button>
        </div>

        <div class="top-right-controls">
          <div class="attention-toggle">
            <span class="toggle-label">仅看待处理</span>
            <el-switch
              v-model="filters.needsAttentionOnly"
              inline-prompt
              active-text="开"
              inactive-text="关"
              @change="handleAttentionSwitchChange"
            />
          </div>
          <el-button size="small" :loading="loading" @click="fetchOrders">刷新</el-button>
        </div>
      </div>

      <!-- 详细筛选条 -->
      <div class="filter-bar">
        <el-input
          v-model="filters.orderNo"
          placeholder="订单号"
          clearable
          style="width: 185px"
          @keyup.enter="handleSearch"
        />
        <el-input
          v-model="filters.email"
          placeholder="买家邮箱"
          clearable
          style="width: 185px"
          @keyup.enter="handleSearch"
        />
        <el-select v-model="filters.orderStatus" placeholder="主状态" clearable style="width: 120px">
          <el-option
            v-for="opt in ORDER_STATUS_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-select
          v-model="filters.paymentStatus"
          placeholder="支付状态"
          clearable
          style="width: 120px"
        >
          <el-option
            v-for="opt in PAYMENT_STATUS_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-select
          v-model="filters.fulfillmentStatus"
          placeholder="履约状态"
          clearable
          style="width: 120px"
        >
          <el-option
            v-for="opt in FULFILLMENT_STATUS_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-select
          v-model="filters.attentionReason"
          placeholder="待办原因"
          clearable
          style="width: 145px"
        >
          <el-option
            v-for="opt in ATTENTION_REASON_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-date-picker
          v-model="filters.dateRange"
          type="datetimerange"
          value-format="YYYY-MM-DDTHH:mm:ssZ"
          start-placeholder="开始时间"
          end-placeholder="结束时间"
          style="width: 310px"
        />
        <el-button type="primary" :loading="loading" @click="handleSearch">查询</el-button>
        <el-button @click="handleReset">重置</el-button>
      </div>

      <el-table v-loading="loading" :data="records" stripe border style="width: 100%">
        <el-table-column label="订单号 / 下单时间" min-width="195">
          <template #default="{ row }">
            <el-link
              type="primary"
              class="mono-text"
              @click="navigateTo(`/orders/${row.orderNo}`)"
            >
              {{ row.orderNo }}
            </el-link>
            <div class="muted-text">{{ formatShanghaiTime(row.createdAt) }}</div>
          </template>
        </el-table-column>

        <el-table-column label="商品与发货方式" min-width="210">
          <template #default="{ row }">
            <div>{{ row.productNameSnapshot }} · {{ row.specNameSnapshot }}</div>
            <div class="fulfillment-meta-row">
              <el-tag size="small" :type="getFulfillmentTypeMeta(row.fulfillmentType).type" effect="plain">
                {{ getFulfillmentTypeMeta(row.fulfillmentType).label }}
              </el-tag>
              <span
                v-if="getDeliverySourceMeta(row.deliverySource)"
                class="delivery-source-pill"
                :class="getDeliverySourceMeta(row.deliverySource)?.toneClass"
              >
                {{ getDeliverySourceMeta(row.deliverySource)?.shortLabel }}
              </span>
              <span class="muted-text">{{ row.fulfillmentNameSnapshot }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="买家与工单信息" min-width="190">
          <template #default="{ row }">
            <div>{{ row.email || '-' }}</div>
            <div v-if="row.manualWorkOrderId" class="workorder-inline">
              <el-tag size="small" :type="getManualStatusMeta(row.manualWorkOrderStatus).type">
                工单：{{ getManualStatusMeta(row.manualWorkOrderStatus).label }}
              </el-tag>
              <span v-if="row.manualSecretWipedAt" class="muted-text">已擦除资料</span>
              <span
                v-else-if="row.manualHasSecretFields"
                class="muted-text"
                style="color: #d97706"
              >
                含加密资料
              </span>
            </div>
            <div v-else-if="row.voucherViewedAt" class="muted-text" style="color: #dc2626">
              已显密：{{ formatShanghaiTime(row.voucherViewedAt, false) }}
            </div>
            <div v-else-if="row.deliveryEmailSentAt" class="muted-text" style="color: #d97706">
              已发邮件：{{ formatShanghaiTime(row.deliveryEmailSentAt, false) }}
            </div>
          </template>
        </el-table-column>

        <el-table-column label="金额" width="105">
          <template #default="{ row }">
            <strong>{{ formatAmount(row.totalAmount, row.currency) }}</strong>
          </template>
        </el-table-column>

        <el-table-column label="订单三状态" min-width="285">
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

        <el-table-column label="操作" width="175" fixed="right">
          <template #default="{ row }">
            <div style="display: flex; gap: 6px; flex-wrap: wrap">
              <el-button
                v-if="row.manualWorkOrderId"
                size="small"
                type="primary"
                @click="openManualDrawer(row.manualWorkOrderId)"
              >
                办理工单
              </el-button>
              <el-button
                size="small"
                type="primary"
                plain
                @click="navigateTo(`/orders/${row.orderNo}`)"
              >
                详情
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
          :total="total"
          @current-change="handlePageChange"
        />
      </div>
    </el-card>

    <!-- 原地整合的人工代充工单办理抽屉 -->
    <ManualWorkOrderDrawer
      :model-value="manualDrawerVisible"
      :work-order-id="activeWorkOrderId"
      @update:model-value="handleDrawerVisibleChange"
      @updated="fetchOrders"
    />
  </div>
</template>

<style scoped>
.orders-top-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding-bottom: 14px;
  margin-bottom: 14px;
  border-bottom: 1px solid #f1f5f9;
}

.segment-group {
  display: inline-flex;
  background: #f1f5f9;
  padding: 4px;
  border-radius: 10px;
  gap: 4px;
}

.segment-btn {
  border: none;
  background: transparent;
  color: #475569;
  font-size: 13px;
  font-weight: 600;
  padding: 6px 16px;
  border-radius: 7px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.segment-btn:hover {
  color: #0f172a;
}

.segment-btn.is-active {
  background: #ffffff;
  color: #c67d24;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.08);
}

.top-right-controls {
  display: flex;
  align-items: center;
  gap: 14px;
}

.attention-toggle {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.toggle-label {
  font-size: 13px;
  font-weight: 600;
  color: #334155;
}

.fulfillment-meta-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 4px;
}

.delivery-source-pill {
  display: inline-flex;
  align-items: center;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.45;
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

.workorder-inline {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 4px;
}
</style>
