<script setup lang="ts">
import { defineAsyncComponent, onMounted, watch } from 'vue';
import { registerAuthHandlers } from './api/client';
import AdminLayout from './components/AdminLayout.vue';
import { currentRoute, navigateTo } from './router';
import {
  authState,
  clearAdminSession,
  initAdminSession,
  markTotpRequired,
} from './stores/auth';

const LoginView = defineAsyncComponent(() => import('./views/LoginView.vue'));
const DashboardView = defineAsyncComponent(() => import('./views/DashboardView.vue'));
const OrdersView = defineAsyncComponent(() => import('./views/OrdersView.vue'));
const OrderDetailView = defineAsyncComponent(() => import('./views/OrderDetailView.vue'));
const VouchersView = defineAsyncComponent(() => import('./views/VouchersView.vue'));
const CatalogView = defineAsyncComponent(() => import('./views/CatalogView.vue'));
const UpstreamChannelsView = defineAsyncComponent(() => import('./views/UpstreamChannelsView.vue'));
const PaymentSettingsView = defineAsyncComponent(() => import('./views/PaymentSettingsView.vue'));
const SiteSettingsView = defineAsyncComponent(() => import('./views/SiteSettingsView.vue'));
const SecuritySettingsView = defineAsyncComponent(() => import('./views/SecuritySettingsView.vue'));
const OpsRefundsView = defineAsyncComponent(() => import('./views/OpsRefundsView.vue'));

registerAuthHandlers({
  onUnauthorized: () => {
    clearAdminSession(true);
  },
  onTotpRequired: () => {
    markTotpRequired();
  },
});

watch(
  () => currentRoute.value.name,
  (name) => {
    if (!authState.bootstrapped) return;
    if (name !== 'login' && !authState.authenticated) {
      navigateTo('/login', { replace: true });
    } else if (name === 'login' && authState.authenticated) {
      navigateTo('/dashboard', { replace: true });
    }
  },
);

onMounted(() => {
  void initAdminSession();
});
</script>

<template>
  <div v-if="!authState.bootstrapped" class="boot-screen">
    <div class="boot-card">
      <span class="boot-mark">宵</span>
      <span>正在校验管理员会话...</span>
    </div>
  </div>

  <LoginView v-else-if="currentRoute.name === 'login' || !authState.authenticated" />

  <AdminLayout v-else>
    <Suspense>
      <template #default>
        <DashboardView v-if="currentRoute.name === 'dashboard'" />
        <OrdersView v-else-if="currentRoute.name === 'orders'" />
        <OrderDetailView
          v-else-if="currentRoute.name === 'order-detail'"
          :order-no="currentRoute.params.orderNo ?? ''"
        />
        <VouchersView v-else-if="currentRoute.name === 'vouchers'" />
        <CatalogView v-else-if="currentRoute.name === 'catalog'" />
        <UpstreamChannelsView v-else-if="currentRoute.name === 'settings-upstream'" />
        <PaymentSettingsView v-else-if="currentRoute.name === 'settings-payments'" />
        <SiteSettingsView v-else-if="currentRoute.name === 'settings-site'" />
        <SecuritySettingsView v-else-if="currentRoute.name === 'settings-security'" />
        <OpsRefundsView v-else-if="currentRoute.name === 'ops-refunds'" />
      </template>
      <template #fallback>
        <div class="view-loading-card">正在加载页面模块...</div>
      </template>
    </Suspense>
  </AdminLayout>
</template>

<style scoped>
.boot-screen {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--admin-bg-canvas);
}

.boot-card {
  padding: 18px 26px;
  border-radius: 12px;
  background: var(--admin-bg-surface);
  border: 1px solid var(--admin-border);
  font-size: 14px;
  color: var(--admin-text-secondary);
  display: inline-flex;
  align-items: center;
  gap: 10px;
  box-shadow: 0 4px 16px rgba(28, 25, 23, 0.06);
}

.boot-mark {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  background: linear-gradient(145deg, #26221e, #141210);
  color: #f0b854;
  font-size: 14px;
  font-weight: 800;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.view-loading-card {
  padding: 36px 24px;
  text-align: center;
  border-radius: 14px;
  background: var(--admin-bg-surface);
  border: 1px solid var(--admin-border);
  color: var(--admin-text-muted);
  font-size: 13px;
}
</style>
