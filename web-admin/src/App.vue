<script setup lang="ts">
import { onMounted, watch } from 'vue';
import { registerAuthHandlers } from './api/client';
import AdminLayout from './components/AdminLayout.vue';
import { currentRoute, navigateTo } from './router';
import {
  authState,
  clearAdminSession,
  initAdminSession,
  markTotpRequired,
} from './stores/auth';
import CatalogView from './views/CatalogView.vue';
import DashboardView from './views/DashboardView.vue';
import FulfillmentSettingsView from './views/FulfillmentSettingsView.vue';
import LoginView from './views/LoginView.vue';
import ManualOrdersView from './views/ManualOrdersView.vue';
import OpsRefundsView from './views/OpsRefundsView.vue';
import OrderDetailView from './views/OrderDetailView.vue';
import OrdersView from './views/OrdersView.vue';
import PaymentSettingsView from './views/PaymentSettingsView.vue';
import SiteSettingsView from './views/SiteSettingsView.vue';
import VouchersView from './views/VouchersView.vue';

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
    <div class="boot-card">正在校验管理员会话...</div>
  </div>

  <LoginView v-else-if="currentRoute.name === 'login' || !authState.authenticated" />

  <AdminLayout v-else>
    <DashboardView v-if="currentRoute.name === 'dashboard'" />
    <OrdersView v-else-if="currentRoute.name === 'orders'" />
    <OrderDetailView
      v-else-if="currentRoute.name === 'order-detail'"
      :order-no="currentRoute.params.orderNo ?? ''"
    />
    <ManualOrdersView v-else-if="currentRoute.name === 'manual-orders'" />
    <VouchersView v-else-if="currentRoute.name === 'vouchers'" />
    <CatalogView v-else-if="currentRoute.name === 'catalog'" />
    <FulfillmentSettingsView v-else-if="currentRoute.name === 'settings-fulfillment'" />
    <PaymentSettingsView v-else-if="currentRoute.name === 'settings-payments'" />
    <SiteSettingsView v-else-if="currentRoute.name === 'settings-site'" />
    <OpsRefundsView v-else-if="currentRoute.name === 'ops-refunds'" />
  </AdminLayout>
</template>

<style scoped>
.boot-screen {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #f3f5f8;
}

.boot-card {
  padding: 18px 28px;
  border-radius: 10px;
  background: #ffffff;
  border: 1px solid #e5e7eb;
  font-size: 14px;
  color: #475569;
}
</style>
