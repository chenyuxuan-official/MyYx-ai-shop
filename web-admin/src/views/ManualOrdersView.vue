<script setup lang="ts">
import { onMounted } from 'vue';
import { currentRoute, navigateTo } from '../router';

onMounted(() => {
  const legacyId = currentRoute.value.query.id || currentRoute.value.query.workOrderId;
  navigateTo('/orders', {
    replace: true,
    query: {
      fulfillmentType: 'MANUAL',
      workOrderId: legacyId || undefined,
    },
  });
});
</script>

<template>
  <div class="muted-text" style="padding: 24px">正在跳转至订单管理（人工代充）...</div>
</template>
