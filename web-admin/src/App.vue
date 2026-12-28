<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import type { AdminHealthVO, ApiResultAdminHealthVO } from '@shop/api-types';

const health = ref<AdminHealthVO>({
  status: 'UNKNOWN',
  database: 'UNKNOWN',
  redis: 'UNKNOWN',
  mail: 'UNKNOWN',
  outboxBacklog: 0,
});
const loading = ref<boolean>(false);
const fetchError = ref<string>('');

const statusTagType = computed<'success' | 'warning' | 'danger' | 'info'>(() => {
  switch (health.value.status) {
    case 'UP':
    case 'OK':
      return 'success';
    case 'DEGRADED':
      return 'warning';
    case 'DOWN':
      return 'danger';
    default:
      return 'info';
  }
});

async function loadHealth(): Promise<void> {
  loading.value = true;
  fetchError.value = '';
  try {
    const response = await fetch('/api/admin/health', {
      credentials: 'include',
    });
    if (!response.ok) {
      fetchError.value = `健康检查请求返回状态 ${response.status}`;
      return;
    }
    const payload = (await response.json()) as ApiResultAdminHealthVO;
    if (payload.code === 0 && payload.data) {
      health.value = payload.data;
    } else {
      fetchError.value = payload.message ?? '未能获取健康检查数据';
    }
  } catch {
    fetchError.value = '暂未连接到本地后端服务，当前展示离线占位状态';
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  void loadHealth();
});
</script>

<template>
  <el-container class="admin-layout">
    <el-aside width="220px" class="admin-aside">
      <div class="admin-logo">麻油夜宵 · 管理端</div>
      <el-menu default-active="dashboard" class="admin-menu">
        <el-menu-item index="dashboard">待处理中心</el-menu-item>
        <el-menu-item index="orders" disabled>订单管理</el-menu-item>
        <el-menu-item index="vouchers" disabled>卡密库存池</el-menu-item>
        <el-menu-item index="catalog" disabled>商品目录</el-menu-item>
        <el-menu-item index="ops" disabled>运维与健康</el-menu-item>
      </el-menu>
    </el-aside>

    <el-container>
      <el-header class="admin-header">
        <span class="admin-header-title">运行概览与健康检查</span>
        <div class="admin-header-actions">
          <el-tag :type="statusTagType">系统状态：{{ health.status ?? 'UNKNOWN' }}</el-tag>
          <el-button size="small" :loading="loading" @click="loadHealth">刷新状态</el-button>
        </div>
      </el-header>

      <el-main class="admin-main">
        <el-alert
          v-if="fetchError"
          :title="fetchError"
          type="info"
          show-icon
          :closable="false"
          class="admin-alert"
        />

        <el-card shadow="never">
          <template #header>
            <div class="card-header">
              <span>服务健康检查</span>
              <el-tag :type="statusTagType" effect="light">{{ health.status ?? 'UNKNOWN' }}</el-tag>
            </div>
          </template>

          <el-descriptions :column="2" border>
            <el-descriptions-item label="总体状态">
              {{ health.status ?? '-' }}
            </el-descriptions-item>
            <el-descriptions-item label="数据库">
              {{ health.database ?? '-' }}
            </el-descriptions-item>
            <el-descriptions-item label="Redis">
              {{ health.redis ?? '-' }}
            </el-descriptions-item>
            <el-descriptions-item label="邮件服务">
              {{ health.mail ?? '-' }}
            </el-descriptions-item>
            <el-descriptions-item label="Outbox 积压数">
              {{ health.outboxBacklog ?? 0 }}
            </el-descriptions-item>
          </el-descriptions>
        </el-card>
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.admin-layout {
  min-height: 100vh;
  background-color: #f5f7fa;
}

.admin-aside {
  background-color: #ffffff;
  border-right: 1px solid #e4e7ed;
}

.admin-logo {
  height: 56px;
  display: flex;
  align-items: center;
  padding: 0 20px;
  font-size: 16px;
  font-weight: 700;
  color: #303133;
  border-bottom: 1px solid #ebeef5;
}

.admin-menu {
  border-right: none;
}

.admin-header {
  height: 56px;
  background-color: #ffffff;
  border-bottom: 1px solid #e4e7ed;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
}

.admin-header-title {
  font-size: 15px;
  font-weight: 600;
  color: #303133;
}

.admin-header-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.admin-main {
  padding: 24px;
}

.admin-alert {
  margin-bottom: 16px;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
</style>
