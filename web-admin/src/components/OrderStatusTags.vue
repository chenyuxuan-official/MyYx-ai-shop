<script setup lang="ts">
import { computed } from 'vue';
import {
  getAttentionReasonMeta,
  getFulfillmentStatusMeta,
  getOrderStatusMeta,
  getPaymentStatusMeta,
} from '../utils/format';

const props = withDefaults(
  defineProps<{
    orderStatus?: string;
    paymentStatus?: string;
    fulfillmentStatus?: string;
    needsAttention?: boolean;
    attentionReason?: string;
    compact?: boolean;
  }>(),
  {
    orderStatus: undefined,
    paymentStatus: undefined,
    fulfillmentStatus: undefined,
    needsAttention: false,
    attentionReason: undefined,
    compact: false,
  },
);

const orderMeta = computed(() => getOrderStatusMeta(props.orderStatus));
const paymentMeta = computed(() => getPaymentStatusMeta(props.paymentStatus));
const fulfillmentMeta = computed(() => getFulfillmentStatusMeta(props.fulfillmentStatus));
const attentionMeta = computed(() => getAttentionReasonMeta(props.attentionReason));
</script>

<template>
  <div class="status-tag-group" :class="{ 'is-compact': compact }">
    <el-tag size="small" :type="orderMeta.type" effect="dark">
      主：{{ orderMeta.label }}
    </el-tag>
    <el-tag size="small" :type="paymentMeta.type" effect="light">
      付：{{ paymentMeta.label }}
    </el-tag>
    <el-tag size="small" :type="fulfillmentMeta.type" effect="plain">
      履：{{ fulfillmentMeta.label }}
    </el-tag>
    <el-tag
      v-if="needsAttention || attentionReason"
      size="small"
      :type="attentionMeta.type"
      effect="dark"
    >
      ⚠ {{ attentionMeta.label }}
    </el-tag>
  </div>
</template>

<style scoped>
.status-tag-group {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.status-tag-group.is-compact {
  gap: 4px;
}
</style>
