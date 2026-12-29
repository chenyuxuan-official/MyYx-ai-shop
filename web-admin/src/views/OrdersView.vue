<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import type { AdminOrderSummaryVO } from '@shop/api-types';
import { listOrders } from '../api/admin';
import { getErrorMessage } from '../api/client';
import OrderStatusTags from '../components/OrderStatusTags.vue';
import { currentRoute, navigateTo } from '../router';
import {
  FULFILLMENT_STATUS_OPTIONS,
  ORDER_STATUS_OPTIONS,
  PAYMENT_STATUS_OPTIONS,
  formatAmount,
  formatShanghaiTime,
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
  orderStatus: '',
  paymentStatus: '',
  fulfillmentStatus: '',
  needsAttentionOnly: false,
  dateRange: [] as string[],
});

async function fetchOrders(): Promise<void> {
  loading.value = true;
  try {
    const res = await listOrders({
      orderNo: filters.orderNo.trim() || undefined,
      email: filters.email.trim() || undefined,
      orderStatus: filters.orderStatus || undefined,
      paymentStatus: filters.paymentStatus || undefined,
      fulfillmentStatus: filters.fulfillmentStatus || undefined,
      needsAttention: filters.needsAttentionOnly ? true : undefined,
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

function handleSearch(): void {
  page.value = 1;
  void fetchOrders();
}

function handleReset(): void {
  filters.orderNo = '';
  filters.email = '';
  filters.orderStatus = '';
  filters.paymentStatus = '';
  filters.fulfillmentStatus = '';
  filters.needsAttentionOnly = false;
  filters.dateRange = [];
  page.value = 1;
  void fetchOrders();
}

function handlePageChange(next: number): void {
  page.value = next;
  void fetchOrders();
}

onMounted(() => {
  if (currentRoute.value.query.orderStatus) {
    filters.orderStatus = currentRoute.value.query.orderStatus;
  }
  if (currentRoute.value.query.needsAttention === 'true') {
    filters.needsAttentionOnly = true;
  }
  void fetchOrders();
});
</script>

<template>
  <div class="page-stack">
    <el-card shadow="never" class="section-card">
      <div class="filter-bar">
        <el-input
          v-model="filters.orderNo"
          placeholder="订单号"
          clearable
          style="width: 190px"
          @keyup.enter="handleSearch"
        />
        <el-input
          v-model="filters.email"
          placeholder="买家邮箱"
          clearable
          style="width: 190px"
          @keyup.enter="handleSearch"
        />
        <el-select v-model="filters.orderStatus" placeholder="主状态" clearable style="width: 130px">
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
          style="width: 130px"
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
          style="width: 130px"
        >
          <el-option
            v-for="opt in FULFILLMENT_STATUS_OPTIONS"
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
          style="width: 320px"
        />
        <el-checkbox v-model="filters.needsAttentionOnly">仅看异常单</el-checkbox>
        <el-button type="primary" :loading="loading" @click="handleSearch">查询</el-button>
        <el-button @click="handleReset">重置</el-button>
      </div>

      <el-table v-loading="loading" :data="records" stripe border style="width: 100%">
        <el-table-column label="订单号 / 下单时间" min-width="200">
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

        <el-table-column label="商品与规格" min-width="200">
          <template #default="{ row }">
            <div>{{ row.productNameSnapshot }} · {{ row.specNameSnapshot }}</div>
            <div class="muted-text">{{ row.fulfillmentNameSnapshot }} ({{ row.fulfillmentType }})</div>
          </template>
        </el-table-column>

        <el-table-column label="买家邮箱" min-width="170">
          <template #default="{ row }">
            <div>{{ row.email || '-' }}</div>
            <div v-if="row.voucherViewedAt" class="muted-text" style="color: #dc2626">
              已显密：{{ formatShanghaiTime(row.voucherViewedAt, false) }}
            </div>
            <div v-else-if="row.deliveryEmailSentAt" class="muted-text" style="color: #d97706">
              已发邮件：{{ formatShanghaiTime(row.deliveryEmailSentAt, false) }}
            </div>
          </template>
        </el-table-column>

        <el-table-column label="金额" width="110">
          <template #default="{ row }">
            <strong>{{ formatAmount(row.totalAmount, row.currency) }}</strong>
          </template>
        </el-table-column>

        <el-table-column label="主 / 支付 / 履约三状态" min-width="290">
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

        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              plain
              @click="navigateTo(`/orders/${row.orderNo}`)"
            >
              详情
            </el-button>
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
  </div>
</template>
