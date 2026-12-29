<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import type { PaymentMethodAdminVO } from '@shop/api-types';
import {
  listPaymentMethods,
  updateGatewayConfig,
  updateManualQrConfig,
  updatePaymentMethod,
  uploadAdminFile,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { formatShanghaiTime } from '../utils/format';

const loading = ref(false);
const methods = ref<PaymentMethodAdminVO[]>([]);

async function fetchMethods(): Promise<void> {
  loading.value = true;
  try {
    methods.value = await listPaymentMethods();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载支付方式失败'));
  } finally {
    loading.value = false;
  }
}

async function handleToggleActive(item: PaymentMethodAdminVO, nextActive: boolean): Promise<void> {
  if (!item.id) return;
  try {
    await updatePaymentMethod(item.id, {
      name: item.name,
      description: item.description,
      active: nextActive,
      sortOrder: item.sortOrder,
    });
    item.active = nextActive;
    ElMessage.success(`${item.name} 已${nextActive ? '全局启用' : '全局停用'}`);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '更新开关失败'));
    await fetchMethods();
  }
}

// 基础信息编辑
const basicDialogVisible = ref(false);
const saving = ref(false);
const activeItem = ref<PaymentMethodAdminVO | null>(null);
const basicForm = reactive({
  name: '',
  description: '',
  active: false,
  sortOrder: 0,
});

function openBasicDialog(item: PaymentMethodAdminVO): void {
  activeItem.value = item;
  basicForm.name = item.name ?? '';
  basicForm.description = item.description ?? '';
  basicForm.active = Boolean(item.active);
  basicForm.sortOrder = item.sortOrder ?? 0;
  basicDialogVisible.value = true;
}

async function submitBasic(): Promise<void> {
  if (!activeItem.value?.id) return;
  saving.value = true;
  try {
    await updatePaymentMethod(activeItem.value.id, {
      name: basicForm.name.trim(),
      description: basicForm.description.trim() || undefined,
      active: basicForm.active,
      sortOrder: basicForm.sortOrder,
    });
    ElMessage.success('基础配置已保存');
    basicDialogVisible.value = false;
    await fetchMethods();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存基础配置失败'));
  } finally {
    saving.value = false;
  }
}

// 聚合支付脱敏配置
const gatewayDialogVisible = ref(false);
const gatewayForm = reactive({
  gatewayBaseUrl: '',
  pid: '',
  key: '',
  cid: '',
  checkoutMode: 'SUBMIT_POST',
  originalRefundEnabled: false,
});

function openGatewayDialog(item: PaymentMethodAdminVO): void {
  activeItem.value = item;
  gatewayForm.gatewayBaseUrl = item.gatewayBaseUrl ?? 'https://zpayz.cn';
  gatewayForm.pid = '';
  gatewayForm.key = '';
  gatewayForm.cid = item.gatewayCid ?? '';
  gatewayForm.checkoutMode = item.checkoutMode ?? 'SUBMIT_POST';
  gatewayForm.originalRefundEnabled = Boolean(item.originalRefundEnabled);
  gatewayDialogVisible.value = true;
}

async function submitGateway(): Promise<void> {
  if (!activeItem.value?.id) return;
  saving.value = true;
  try {
    await updateGatewayConfig(activeItem.value.id, {
      gatewayBaseUrl: gatewayForm.gatewayBaseUrl.trim() || undefined,
      pid: gatewayForm.pid.trim() || undefined,
      key: gatewayForm.key.trim() || undefined,
      cid: gatewayForm.cid.trim() || undefined,
      checkoutMode: gatewayForm.checkoutMode,
      originalRefundEnabled: gatewayForm.originalRefundEnabled,
    });
    ElMessage.success('聚合支付参数已加密更新');
    gatewayDialogVisible.value = false;
    await fetchMethods();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存聚合支付参数失败'));
  } finally {
    saving.value = false;
  }
}

// 人工收款码配置与图片上传
const qrDialogVisible = ref(false);
const uploadingQr = ref(false);
const qrForm = reactive({
  qrFileKey: '',
  previewUrl: '',
  receiverName: '',
  instructions: '',
});

function openQrDialog(item: PaymentMethodAdminVO): void {
  activeItem.value = item;
  qrForm.qrFileKey = item.manualQrFileKey ?? '';
  qrForm.previewUrl = item.manualQrPublicUrl ?? '';
  qrForm.receiverName = item.manualQrReceiverName ?? '';
  qrForm.instructions = item.manualQrInstructions ?? '';
  qrDialogVisible.value = true;
}

async function handleQrFileUpload(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  if (file.size > 5 * 1024 * 1024) {
    ElMessage.warning('图片大小不能超过 5MB');
    input.value = '';
    return;
  }
  uploadingQr.value = true;
  try {
    const uploaded = await uploadAdminFile(file, 'MANUAL_QR', 'PUBLIC');
    qrForm.qrFileKey = uploaded.fileKey ?? '';
    qrForm.previewUrl = uploaded.publicUrl ?? '';
    ElMessage.success('收款码图片上传成功');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '上传收款码图片失败'));
  } finally {
    uploadingQr.value = false;
    input.value = '';
  }
}

async function submitQr(): Promise<void> {
  if (!activeItem.value?.id) return;
  saving.value = true;
  try {
    await updateManualQrConfig(activeItem.value.id, {
      qrFileKey: qrForm.qrFileKey.trim() || undefined,
      receiverName: qrForm.receiverName.trim() || undefined,
      instructions: qrForm.instructions.trim() || undefined,
    });
    ElMessage.success('人工收款码配置已保存');
    qrDialogVisible.value = false;
    await fetchMethods();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存人工收款码配置失败'));
  } finally {
    saving.value = false;
  }
}

onMounted(() => {
  void fetchMethods();
});
</script>

<template>
  <div class="page-stack">
    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <span class="card-title">支付渠道配置（聚合支付脱敏参数 / 人工收款码备用开关）</span>
          <el-button size="small" :loading="loading" @click="fetchMethods">刷新</el-button>
        </div>
      </template>

      <el-table v-loading="loading" :data="methods" stripe border style="width: 100%">
        <el-table-column prop="name" label="支付方式" min-width="150" />
        <el-table-column label="通道类型" width="170">
          <template #default="{ row }">
            <el-tag size="small" :type="row.channelType === 'MANUAL_QR' ? 'warning' : 'primary'">
              {{ row.channelType }}
            </el-tag>
            <span class="muted-text" style="margin-left: 6px">
              {{ row.providerCode || row.subChannel || '' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="配置摘要（脱敏）" min-width="260">
          <template #default="{ row }">
            <template v-if="row.channelType === 'MANUAL_QR'">
              <div>收款人：{{ row.manualQrReceiverName || '-' }}</div>
              <div class="muted-text">
                收款码：{{ row.manualQrFileKey ? '已上传' : '未上传' }}
              </div>
            </template>
            <template v-else>
              <div>
                网关：{{ row.gatewayBaseUrl || '-' }} · PID：{{ row.gatewayPidMasked || '未配置' }}
              </div>
              <div class="muted-text">
                密钥：{{ row.gatewayKeyConfigured ? '已加密配置' : '未配置' }} ·
                原路退款：{{ row.originalRefundEnabled ? '已开启' : '默认关闭' }}
              </div>
            </template>
          </template>
        </el-table-column>
        <el-table-column label="全局启停开关" width="120">
          <template #default="{ row }">
            <el-switch
              :model-value="Boolean(row.active)"
              @change="(val: string | number | boolean) => handleToggleActive(row, Boolean(val))"
            />
          </template>
        </el-table-column>
        <el-table-column prop="sortOrder" label="排序" width="75" />
        <el-table-column label="更新时间" width="165">
          <template #default="{ row }">{{ formatShanghaiTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="210" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="openBasicDialog(row)">名称/排序</el-button>
            <el-button
              v-if="row.channelType === 'MANUAL_QR'"
              size="small"
              type="warning"
              @click="openQrDialog(row)"
            >
              配置收款码
            </el-button>
            <el-button
              v-else
              size="small"
              type="primary"
              @click="openGatewayDialog(row)"
            >
              网关参数
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 基础信息弹窗 -->
    <el-dialog v-model="basicDialogVisible" title="编辑支付方式基础信息" width="440px">
      <el-form label-position="top">
        <el-form-item label="展示名称">
          <el-input v-model="basicForm.name" />
        </el-form-item>
        <el-form-item label="前端提示说明">
          <el-input v-model="basicForm.description" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item label="排序值">
          <el-input-number v-model="basicForm.sortOrder" :min="0" />
        </el-form-item>
        <el-form-item label="全局启用">
          <el-switch v-model="basicForm.active" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="basicDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitBasic">保存</el-button>
      </template>
    </el-dialog>

    <!-- 聚合支付脱敏配置弹窗 -->
    <el-dialog v-model="gatewayDialogVisible" title="聚合支付网关参数（脱敏写入）" width="520px">
      <el-alert
        type="info"
        show-icon
        :closable="false"
        style="margin-bottom: 14px"
        :title="`当前 PID：${activeItem?.gatewayPidMasked || '未配置'} ｜ 密钥状态：${activeItem?.gatewayKeyConfigured ? '已加密配置' : '未配置'}`"
        description="PID 与 Key 留空提交将保留原加密配置，不会覆盖清空。"
      />
      <el-form label-position="top">
        <el-form-item label="网关域名（gatewayBaseUrl）">
          <el-input v-model="gatewayForm.gatewayBaseUrl" placeholder="https://zpayz.cn" />
        </el-form-item>
        <el-form-item label="商户 PID（留空则不修改）">
          <el-input v-model="gatewayForm.pid" placeholder="输入新 PID 覆盖" />
        </el-form-item>
        <el-form-item label="商户密钥 Key（留空则不修改）">
          <el-input v-model="gatewayForm.key" type="password" show-password placeholder="输入新密钥覆盖" />
        </el-form-item>
        <el-form-item label="渠道 CID（可选）">
          <el-input v-model="gatewayForm.cid" />
        </el-form-item>
        <el-form-item label="收银台模式">
          <el-select v-model="gatewayForm.checkoutMode" style="width: 100%">
            <el-option label="表单跳转（SUBMIT_POST）" value="SUBMIT_POST" />
            <el-option label="接口下单（MAPI）" value="MAPI" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="gatewayForm.originalRefundEnabled">
            开启原路退款接口（originalRefundEnabled，默认关闭）
          </el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="gatewayDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitGateway">加密保存</el-button>
      </template>
    </el-dialog>

    <!-- 人工收款码配置弹窗 -->
    <el-dialog v-model="qrDialogVisible" title="人工收款码配置与图片上传" width="520px">
      <el-form label-position="top">
        <el-form-item label="上传收款码图片（PNG/JPG/WEBP ≤5MB）">
          <input
            type="file"
            accept="image/png,image/jpeg,image/webp"
            :disabled="uploadingQr"
            @change="handleQrFileUpload"
          />
          <div v-if="uploadingQr" class="muted-text" style="margin-top: 6px">正在上传...</div>
          <div v-if="qrForm.previewUrl" style="margin-top: 10px">
            <el-image
              :src="qrForm.previewUrl"
              :preview-src-list="[qrForm.previewUrl]"
              fit="contain"
              style="width: 180px; height: 180px; border: 1px solid #e2e8f0; border-radius: 8px"
            />
          </div>
          <div v-if="qrForm.qrFileKey" class="muted-text mono-text" style="margin-top: 4px">
            fileKey: {{ qrForm.qrFileKey }}
          </div>
        </el-form-item>

        <el-form-item label="收款人显示名称">
          <el-input v-model="qrForm.receiverName" placeholder="如：麻油夜宵AI小铺" />
        </el-form-item>

        <el-form-item label="转账说明（展示在收银台）">
          <el-input
            v-model="qrForm.instructions"
            type="textarea"
            :rows="3"
            placeholder="请核对金额后扫码支付，付款后上传截图并填写转账单号"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="qrDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitQr">保存收款码配置</el-button>
      </template>
    </el-dialog>
  </div>
</template>
