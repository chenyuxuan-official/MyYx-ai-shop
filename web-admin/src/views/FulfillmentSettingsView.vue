<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import type { FulfillmentMethodVO, RequiredFieldVO } from '@shop/api-types';
import {
  createFulfillmentMethod,
  listFulfillmentMethods,
  updateFulfillmentMethod,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { formatAmount, formatShanghaiTime, getFulfillmentTypeMeta } from '../utils/format';

const emit = defineEmits<{
  updated: [];
}>();

const loading = ref(false);
const list = ref<FulfillmentMethodVO[]>([]);

const dialogVisible = ref(false);
const saving = ref(false);
const editingId = ref<string | null>(null);

const form = reactive({
  name: '',
  type: 'VOUCHER',
  description: '',
  priceDelta: 0,
  active: true,
  sortOrder: 0,
});

const fieldRows = ref<RequiredFieldVO[]>([]);

const serializedFieldsJson = computed(() => {
  const cleaned = fieldRows.value
    .filter((f) => (f.key ?? '').trim() !== '')
    .map((f) => ({
      key: (f.key ?? '').trim(),
      label: (f.label ?? '').trim() || (f.key ?? '').trim(),
      required: Boolean(f.required),
      secret: Boolean(f.secret),
      placeholder: (f.placeholder ?? '').trim() || undefined,
    }));
  return cleaned.length > 0 ? JSON.stringify(cleaned) : '';
});

function countConfiguredFields(raw?: string): number {
  if (!raw) return 0;
  try {
    const parsed = JSON.parse(raw) as unknown;
    return Array.isArray(parsed) ? parsed.length : 0;
  } catch {
    return 0;
  }
}

async function fetchList(): Promise<void> {
  loading.value = true;
  try {
    list.value = await listFulfillmentMethods();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载发货模板失败'));
  } finally {
    loading.value = false;
  }
}

function openCreate(): void {
  editingId.value = null;
  form.name = '';
  form.type = 'VOUCHER';
  form.description = '';
  form.priceDelta = 0;
  form.active = true;
  form.sortOrder = 0;
  fieldRows.value = [];
  dialogVisible.value = true;
}

function openEdit(item: FulfillmentMethodVO): void {
  editingId.value = item.id ?? null;
  form.name = item.name ?? '';
  form.type = item.type ?? 'VOUCHER';
  form.description = item.description ?? '';
  form.priceDelta = Number(item.priceDelta ?? 0);
  form.active = item.active !== false;
  form.sortOrder = item.sortOrder ?? 0;

  if (item.requiredFieldsJson) {
    try {
      const parsed = JSON.parse(item.requiredFieldsJson) as RequiredFieldVO[];
      fieldRows.value = Array.isArray(parsed)
        ? parsed.map((f) => ({
            key: f.key ?? '',
            label: f.label ?? '',
            required: Boolean(f.required),
            secret: Boolean(f.secret),
            placeholder: f.placeholder ?? '',
          }))
        : [];
    } catch {
      fieldRows.value = [];
    }
  } else {
    fieldRows.value = [];
  }
  dialogVisible.value = true;
}

function addFieldRow(): void {
  fieldRows.value.push({
    key: '',
    label: '',
    required: true,
    secret: false,
    placeholder: '',
  });
}

function removeFieldRow(index: number): void {
  fieldRows.value.splice(index, 1);
}

async function submitForm(): Promise<void> {
  if (!form.name.trim()) {
    ElMessage.warning('请填写发货模板名称');
    return;
  }
  saving.value = true;
  try {
    const body = {
      name: form.name.trim(),
      type: form.type,
      description: form.description.trim() || undefined,
      priceDelta: form.priceDelta,
      requiredFieldsJson: form.type === 'MANUAL' ? serializedFieldsJson.value || undefined : undefined,
      active: form.active,
      sortOrder: form.sortOrder,
    };
    if (editingId.value) {
      await updateFulfillmentMethod(editingId.value, body);
      ElMessage.success('发货模板已更新');
    } else {
      await createFulfillmentMethod(body);
      ElMessage.success('发货模板已创建');
    }
    dialogVisible.value = false;
    await fetchList();
    emit('updated');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存发货模板失败'));
  } finally {
    saving.value = false;
  }
}

onMounted(() => {
  void fetchList();
});
</script>

<template>
  <div class="page-stack">
    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-toolbar">
          <div>
            <span class="card-title">全局发货模板设置</span>
            <span class="muted-text" style="margin-left: 8px">
              维护自动发卡与人工代充模板，供新建或编辑商品规格时直接勾选绑定
            </span>
          </div>
          <div style="display: flex; gap: 8px">
            <el-button size="small" @click="fetchList">刷新</el-button>
            <el-button size="small" type="primary" @click="openCreate">+ 新建发货模板</el-button>
          </div>
        </div>
      </template>

      <el-table v-loading="loading" :data="list" stripe border style="width: 100%">
        <el-table-column prop="name" label="模板名称" min-width="160" />
        <el-table-column label="发货方式" width="120">
          <template #default="{ row }">
            <el-tag size="small" :type="getFulfillmentTypeMeta(row.type).type">
              {{ getFulfillmentTypeMeta(row.type).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="默认加价" width="110">
          <template #default="{ row }">+{{ formatAmount(row.priceDelta) }}</template>
        </el-table-column>
        <el-table-column prop="description" label="前台说明" min-width="180" />
        <el-table-column label="买家填写表单" width="120">
          <template #default="{ row }">
            <span v-if="row.type === 'MANUAL'" class="muted-text">
              {{ countConfiguredFields(row.requiredFieldsJson) }} 个字段
            </span>
            <span v-else class="muted-text">无需填写</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.active ? 'success' : 'info'">
              {{ row.active ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="165">
          <template #default="{ row }">{{ formatShanghaiTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="openEdit(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑发货模板' : '新建发货模板'"
      width="700px"
    >
      <el-form label-position="top">
        <div class="two-col">
          <el-form-item label="模板名称" required>
            <el-input v-model="form.name" placeholder="如：自动发卡 / 人工代充" />
          </el-form-item>
          <el-form-item label="发货方式" required>
            <el-select v-model="form.type" style="width: 100%">
              <el-option label="自动发卡" value="VOUCHER" />
              <el-option label="人工代充" value="MANUAL" />
            </el-select>
          </el-form-item>
        </div>

        <div class="three-col">
          <el-form-item label="默认加价（CNY）">
            <el-input-number v-model="form.priceDelta" :precision="2" style="width: 100%" />
          </el-form-item>
          <el-form-item label="排序">
            <el-input-number v-model="form.sortOrder" :min="0" style="width: 100%" />
          </el-form-item>
          <el-form-item label="是否启用">
            <el-switch v-model="form.active" />
          </el-form-item>
        </div>

        <el-form-item label="前台展示说明">
          <el-input v-model="form.description" placeholder="展示在顾客端发货方式选项下方" />
        </el-form-item>

        <template v-if="form.type === 'MANUAL'">
          <div class="card-toolbar" style="margin-bottom: 8px">
            <span class="card-title">人工代充买家表单字段</span>
            <el-button size="small" type="primary" plain @click="addFieldRow">+ 新增字段</el-button>
          </div>

          <div class="field-editor-list">
            <div v-for="(field, idx) in fieldRows" :key="idx" class="field-editor-row">
              <el-input v-model="field.key" size="small" placeholder="字段标识（如 account）" style="width: 135px" />
              <el-input v-model="field.label" size="small" placeholder="展示名称" style="width: 120px" />
              <el-input v-model="field.placeholder" size="small" placeholder="输入提示" style="flex: 1" />
              <el-checkbox v-model="field.required">必填</el-checkbox>
              <el-checkbox v-model="field.secret">
                <span style="color: #dc2626">加密敏感项</span>
              </el-checkbox>
              <el-button size="small" type="danger" text @click="removeFieldRow(idx)">删</el-button>
            </div>
          </div>

          <div class="muted-text" style="margin-top: 8px">
            已配置 {{ fieldRows.filter((f) => (f.key ?? '').trim() !== '').length }} 个表单字段，标记“加密敏感项”的字段在后台默认加密隐藏。
          </div>
        </template>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.three-col {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 12px;
}

.field-editor-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.field-editor-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #f8fafc;
}
</style>
