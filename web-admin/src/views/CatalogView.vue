<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type {
  AdminCategoryVO,
  BrandVO,
  FulfillmentMethodVO,
  PaymentMethodAdminVO,
  SpecDetailVO,
  SpecFulfillmentBindItem,
  SpecSummaryVO,
} from '@shop/api-types';
import {
  bindSpecFulfillmentMethods,
  bindSpecPaymentMethods,
  createBrand,
  createCategory,
  createSpec,
  deleteBrand,
  deleteCategory,
  getSpecDetail,
  listBrands,
  listCategories,
  listFulfillmentMethods,
  listPaymentMethods,
  listSpecs,
  offlineSpec,
  publishSpec,
  updateBrand,
  updateCategory,
  updateSpec,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { navigateTo } from '../router';
import { formatAmount } from '../utils/format';

const activeTab = ref('specs');
const loading = ref(false);
const categories = ref<AdminCategoryVO[]>([]);
const brands = ref<BrandVO[]>([]);
const specs = ref<SpecSummaryVO[]>([]);
const allFulfillments = ref<FulfillmentMethodVO[]>([]);
const allPayments = ref<PaymentMethodAdminVO[]>([]);

const filterBrandId = ref('');

async function loadAll(): Promise<void> {
  loading.value = true;
  try {
    const [cats, brs, sps, fms, pms] = await Promise.all([
      listCategories(),
      listBrands(),
      listSpecs(filterBrandId.value || undefined),
      listFulfillmentMethods(),
      listPaymentMethods(),
    ]);
    categories.value = cats;
    brands.value = brs;
    specs.value = sps;
    allFulfillments.value = fms;
    allPayments.value = pms;
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载商品目录数据失败'));
  } finally {
    loading.value = false;
  }
}

async function reloadSpecs(): Promise<void> {
  try {
    specs.value = await listSpecs(filterBrandId.value || undefined);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '刷新规格列表失败'));
  }
}

function getBrandName(brandId?: string): string {
  return brands.value.find((b) => b.id === brandId)?.name ?? brandId ?? '-';
}

function getCategoryName(categoryId?: string): string {
  return categories.value.find((c) => c.id === categoryId)?.name ?? categoryId ?? '-';
}

// ==================== Category CRUD ====================
const catDialogVisible = ref(false);
const catSaving = ref(false);
const editingCatId = ref<string | null>(null);
const catForm = reactive({
  name: '',
  iconUrl: '',
  sortOrder: 0,
  status: 'ACTIVE',
});

function openCreateCat(): void {
  editingCatId.value = null;
  catForm.name = '';
  catForm.iconUrl = '';
  catForm.sortOrder = 0;
  catForm.status = 'ACTIVE';
  catDialogVisible.value = true;
}

function openEditCat(cat: AdminCategoryVO): void {
  editingCatId.value = cat.id ?? null;
  catForm.name = cat.name ?? '';
  catForm.iconUrl = cat.iconUrl ?? '';
  catForm.sortOrder = cat.sortOrder ?? 0;
  catForm.status = cat.status ?? 'ACTIVE';
  catDialogVisible.value = true;
}

async function submitCat(): Promise<void> {
  if (!catForm.name.trim()) {
    ElMessage.warning('请填写分类名称');
    return;
  }
  catSaving.value = true;
  try {
    const body = {
      name: catForm.name.trim(),
      iconUrl: catForm.iconUrl.trim() || undefined,
      sortOrder: catForm.sortOrder,
      status: catForm.status,
    };
    if (editingCatId.value) {
      await updateCategory(editingCatId.value, body);
      ElMessage.success('分类已更新');
    } else {
      await createCategory(body);
      ElMessage.success('分类已创建');
    }
    catDialogVisible.value = false;
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存分类失败'));
  } finally {
    catSaving.value = false;
  }
}

async function handleDeleteCat(cat: AdminCategoryVO): Promise<void> {
  if (!cat.id) return;
  try {
    await ElMessageBox.confirm(`确认删除分类「${cat.name}」？`, '删除确认', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await deleteCategory(cat.id);
    ElMessage.success('分类已删除');
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '删除分类失败'));
  }
}

// ==================== Brand CRUD ====================
const brandDialogVisible = ref(false);
const brandSaving = ref(false);
const editingBrandId = ref<string | null>(null);
const brandForm = reactive({
  categoryId: '',
  name: '',
  subtitle: '',
  description: '',
  logoUrl: '',
  coverUrl: '',
  featured: false,
  sortOrder: 0,
  status: 'ACTIVE',
});

function openCreateBrand(): void {
  editingBrandId.value = null;
  brandForm.categoryId = categories.value[0]?.id ?? '';
  brandForm.name = '';
  brandForm.subtitle = '';
  brandForm.description = '';
  brandForm.logoUrl = '';
  brandForm.coverUrl = '';
  brandForm.featured = false;
  brandForm.sortOrder = 0;
  brandForm.status = 'ACTIVE';
  brandDialogVisible.value = true;
}

function openEditBrand(brand: BrandVO): void {
  editingBrandId.value = brand.id ?? null;
  brandForm.categoryId = brand.categoryId ?? '';
  brandForm.name = brand.name ?? '';
  brandForm.subtitle = brand.subtitle ?? '';
  brandForm.description = brand.description ?? '';
  brandForm.logoUrl = brand.logoUrl ?? '';
  brandForm.coverUrl = brand.coverUrl ?? '';
  brandForm.featured = Boolean(brand.featured);
  brandForm.sortOrder = brand.sortOrder ?? 0;
  brandForm.status = brand.status ?? 'ACTIVE';
  brandDialogVisible.value = true;
}

async function submitBrand(): Promise<void> {
  if (!brandForm.categoryId || !brandForm.name.trim()) {
    ElMessage.warning('请选择所属分类并填写品牌名称');
    return;
  }
  brandSaving.value = true;
  try {
    const body = {
      categoryId: brandForm.categoryId,
      name: brandForm.name.trim(),
      subtitle: brandForm.subtitle.trim() || undefined,
      description: brandForm.description.trim() || undefined,
      logoUrl: brandForm.logoUrl.trim() || undefined,
      coverUrl: brandForm.coverUrl.trim() || undefined,
      featured: brandForm.featured,
      sortOrder: brandForm.sortOrder,
      status: brandForm.status,
    };
    if (editingBrandId.value) {
      await updateBrand(editingBrandId.value, body);
      ElMessage.success('品牌已更新');
    } else {
      await createBrand(body);
      ElMessage.success('品牌已创建');
    }
    brandDialogVisible.value = false;
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存品牌失败'));
  } finally {
    brandSaving.value = false;
  }
}

async function handleDeleteBrand(brand: BrandVO): Promise<void> {
  if (!brand.id) return;
  try {
    await ElMessageBox.confirm(`确认删除品牌「${brand.name}」？`, '删除确认', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await deleteBrand(brand.id);
    ElMessage.success('品牌已删除');
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '删除品牌失败'));
  }
}

// ==================== Spec CRUD + GAP-06 Binding ====================
interface FulfillmentRowState {
  methodId: string;
  methodName: string;
  methodType: string;
  defaultPriceDelta: string;
  enabled: boolean;
  priceDeltaOverrideText: string;
  manualStockMode: string;
  manualStockQty: number;
  sortOrder: number;
}

const specDrawerVisible = ref(false);
const specDrawerLoading = ref(false);
const specSaving = ref(false);
const editingSpecId = ref<string | null>(null);
const highlightSection = ref<'' | 'fulfillment' | 'payment' | 'voucher'>('');
const publishErrorText = ref('');

const specForm = reactive({
  brandId: '',
  name: '',
  description: '',
  intro: '',
  price: 0,
  costPrice: 0,
  upstreamCode: '',
  mustRead: '',
  mustReadAck: false,
  redeemUrl: '',
  redeemBtnText: '',
  redeemGuide: '',
  sortOrder: 0,
});

const fulfillmentRows = ref<FulfillmentRowState[]>([]);
const selectedPaymentIds = ref<string[]>([]);

function buildFulfillmentRows(detail?: SpecDetailVO): FulfillmentRowState[] {
  const existingMap = new Map(
    (detail?.fulfillmentMethods ?? []).map((b) => [b.methodId ?? '', b]),
  );
  return allFulfillments.value.map((fm, idx) => {
    const bound = existingMap.get(fm.id ?? '');
    return {
      methodId: fm.id ?? '',
      methodName: fm.name ?? '',
      methodType: fm.type ?? 'VOUCHER',
      defaultPriceDelta: fm.priceDelta ?? '0.00',
      enabled: Boolean(bound && bound.active !== false),
      priceDeltaOverrideText:
        bound?.priceDeltaOverride !== undefined && bound.priceDeltaOverride !== null
          ? String(bound.priceDeltaOverride)
          : '',
      manualStockMode: bound?.manualStockMode ?? 'UNLIMITED',
      manualStockQty: bound?.manualStockQty ?? 0,
      sortOrder: bound?.sortOrder ?? idx,
    };
  });
}

function openCreateSpec(): void {
  editingSpecId.value = null;
  highlightSection.value = '';
  publishErrorText.value = '';
  specForm.brandId = brands.value[0]?.id ?? '';
  specForm.name = '';
  specForm.description = '';
  specForm.intro = '';
  specForm.price = 0;
  specForm.costPrice = 0;
  specForm.upstreamCode = '';
  specForm.mustRead = '';
  specForm.mustReadAck = false;
  specForm.redeemUrl = '';
  specForm.redeemBtnText = '';
  specForm.redeemGuide = '';
  specForm.sortOrder = 0;
  fulfillmentRows.value = buildFulfillmentRows();
  selectedPaymentIds.value = [];
  specDrawerVisible.value = true;
}

async function openEditSpec(
  specId: string,
  focusHighlight: '' | 'fulfillment' | 'payment' | 'voucher' = '',
  errorHint = '',
): Promise<void> {
  editingSpecId.value = specId;
  highlightSection.value = focusHighlight;
  publishErrorText.value = errorHint;
  specDrawerVisible.value = true;
  specDrawerLoading.value = true;
  try {
    const detail = await getSpecDetail(specId);
    specForm.brandId = detail.brandId ?? '';
    specForm.name = detail.name ?? '';
    specForm.description = detail.description ?? '';
    specForm.intro = detail.intro ?? '';
    specForm.price = Number(detail.price ?? 0);
    specForm.costPrice = Number(detail.costPrice ?? 0);
    specForm.upstreamCode = detail.upstreamCode ?? '';
    specForm.mustRead = detail.mustRead ?? '';
    specForm.mustReadAck = Boolean(detail.mustReadAck);
    specForm.redeemUrl = detail.redeemUrl ?? '';
    specForm.redeemBtnText = detail.redeemBtnText ?? '';
    specForm.redeemGuide = detail.redeemGuide ?? '';
    specForm.sortOrder = detail.sortOrder ?? 0;
    fulfillmentRows.value = buildFulfillmentRows(detail);
    selectedPaymentIds.value = [...(detail.paymentMethodIds ?? [])];
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载规格详情失败'));
    specDrawerVisible.value = false;
  } finally {
    specDrawerLoading.value = false;
  }
}

async function submitSpecAll(): Promise<void> {
  if (!specForm.brandId || !specForm.name.trim()) {
    ElMessage.warning('请选择所属品牌并填写规格名称');
    return;
  }
  specSaving.value = true;
  try {
    const body = {
      brandId: specForm.brandId,
      name: specForm.name.trim(),
      description: specForm.description.trim() || undefined,
      intro: specForm.intro.trim() || undefined,
      price: specForm.price,
      costPrice: specForm.costPrice,
      upstreamCode: specForm.upstreamCode.trim() || undefined,
      mustRead: specForm.mustRead.trim() || undefined,
      mustReadAck: specForm.mustReadAck,
      redeemUrl: specForm.redeemUrl.trim() || undefined,
      redeemBtnText: specForm.redeemBtnText.trim() || undefined,
      redeemGuide: specForm.redeemGuide.trim() || undefined,
      sortOrder: specForm.sortOrder,
    };

    let savedId = editingSpecId.value;
    if (savedId) {
      await updateSpec(savedId, body);
    } else {
      const created = await createSpec(body);
      savedId = created.id ?? null;
      editingSpecId.value = savedId;
    }

    if (savedId) {
      const items: SpecFulfillmentBindItem[] = fulfillmentRows.value
        .filter((row) => row.enabled)
        .map((row) => ({
          methodId: row.methodId,
          priceDeltaOverride:
            row.priceDeltaOverrideText.trim() !== ''
              ? Number(row.priceDeltaOverrideText.trim())
              : undefined,
          manualStockMode: row.methodType === 'MANUAL' ? row.manualStockMode : undefined,
          manualStockQty:
            row.methodType === 'MANUAL' && row.manualStockMode === 'LIMITED'
              ? row.manualStockQty
              : undefined,
          active: true,
          sortOrder: row.sortOrder,
        }));

      await Promise.all([
        bindSpecFulfillmentMethods(savedId, { items }),
        bindSpecPaymentMethods(savedId, { paymentMethodIds: selectedPaymentIds.value }),
      ]);
    }

    ElMessage.success('规格及发货/支付绑定已保存');
    specDrawerVisible.value = false;
    await reloadSpecs();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存规格失败'));
  } finally {
    specSaving.value = false;
  }
}

async function handlePublishSpec(spec: SpecSummaryVO): Promise<void> {
  if (!spec.id) return;
  try {
    await publishSpec(spec.id);
    ElMessage.success(`规格「${spec.name}」已上架`);
    await reloadSpecs();
  } catch (err) {
    const msg = getErrorMessage(err, '上架校验未通过');
    ElMessage.error(msg);
    if (msg.includes('卡密') || msg.includes('库存池')) {
      void openEditSpec(spec.id, 'voucher', msg);
    } else if (msg.includes('支付')) {
      void openEditSpec(spec.id, 'payment', msg);
    } else {
      void openEditSpec(spec.id, 'fulfillment', msg);
    }
  }
}

async function handleOfflineSpec(spec: SpecSummaryVO): Promise<void> {
  if (!spec.id) return;
  try {
    await offlineSpec(spec.id);
    ElMessage.success(`规格「${spec.name}」已下架`);
    await reloadSpecs();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '下架失败'));
  }
}

onMounted(() => {
  void loadAll();
});
</script>

<template>
  <div class="page-stack">
    <el-tabs v-model="activeTab">
      <!-- 规格管理 -->
      <el-tab-pane label="商品规格（SKU）" name="specs">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-select
              v-model="filterBrandId"
              placeholder="按品牌筛选"
              clearable
              style="width: 200px"
              @change="reloadSpecs"
            >
              <el-option
                v-for="b in brands"
                :key="b.id"
                :label="b.name || ''"
                :value="b.id || ''"
              />
            </el-select>
            <el-button @click="loadAll">刷新</el-button>
            <el-button type="primary" @click="openCreateSpec">+ 新建规格</el-button>
          </div>

          <el-table v-loading="loading" :data="specs" stripe border style="width: 100%">
            <el-table-column prop="name" label="规格名称" min-width="180" />
            <el-table-column label="所属品牌" width="140">
              <template #default="{ row }">{{ getBrandName(row.brandId) }}</template>
            </el-table-column>
            <el-table-column label="售价 / 参考成本" width="160">
              <template #default="{ row }">
                <strong>{{ formatAmount(row.price) }}</strong>
                <span class="muted-text"> / {{ formatAmount(row.costPrice) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="upstreamCode" label="上游编码（仅后台）" width="150" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag size="small" :type="row.status === 'PUBLISHED' ? 'success' : 'info'">
                  {{ row.status === 'PUBLISHED' ? '已上架' : row.status }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="sortOrder" label="排序" width="75" />
            <el-table-column label="操作" width="220" fixed="right">
              <template #default="{ row }">
                <el-button size="small" type="primary" plain @click="openEditSpec(row.id)">
                  编辑/绑定
                </el-button>
                <el-button
                  v-if="row.status !== 'PUBLISHED'"
                  size="small"
                  type="success"
                  @click="handlePublishSpec(row)"
                >
                  上架
                </el-button>
                <el-button
                  v-else
                  size="small"
                  type="warning"
                  plain
                  @click="handleOfflineSpec(row)"
                >
                  下架
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>

      <!-- 品牌管理 -->
      <el-tab-pane label="商品品牌" name="brands">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-button type="primary" @click="openCreateBrand">+ 新建品牌</el-button>
          </div>
          <el-table v-loading="loading" :data="brands" stripe border>
            <el-table-column prop="name" label="品牌名称" min-width="150" />
            <el-table-column label="所属分类" width="140">
              <template #default="{ row }">{{ getCategoryName(row.categoryId) }}</template>
            </el-table-column>
            <el-table-column prop="subtitle" label="副标题" min-width="180" />
            <el-table-column label="推荐" width="80">
              <template #default="{ row }">
                <el-tag size="small" :type="row.featured ? 'warning' : 'info'">
                  {{ row.featured ? '精选' : '普通' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="100" />
            <el-table-column label="操作" width="160" fixed="right">
              <template #default="{ row }">
                <el-button size="small" @click="openEditBrand(row)">编辑</el-button>
                <el-button size="small" type="danger" plain @click="handleDeleteBrand(row)">
                  删除
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>

      <!-- 分类管理 -->
      <el-tab-pane label="商品分类" name="categories">
        <el-card shadow="never" class="section-card">
          <div class="filter-bar">
            <el-button type="primary" @click="openCreateCat">+ 新建分类</el-button>
          </div>
          <el-table v-loading="loading" :data="categories" stripe border>
            <el-table-column prop="name" label="分类名称" min-width="160" />
            <el-table-column prop="iconUrl" label="图标 URL" min-width="200" />
            <el-table-column prop="sortOrder" label="排序" width="85" />
            <el-table-column prop="status" label="状态" width="100" />
            <el-table-column label="操作" width="160" fixed="right">
              <template #default="{ row }">
                <el-button size="small" @click="openEditCat(row)">编辑</el-button>
                <el-button size="small" type="danger" plain @click="handleDeleteCat(row)">
                  删除
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-tab-pane>
    </el-tabs>

    <!-- 规格编辑抽屉（GAP-06 嵌套回显） -->
    <el-drawer
      v-model="specDrawerVisible"
      :title="editingSpecId ? '编辑规格与发货/支付绑定' : '新建商品规格'"
      size="720px"
    >
      <div v-loading="specDrawerLoading" class="page-stack">
        <el-alert
          v-if="publishErrorText"
          type="error"
          show-icon
          :closable="false"
          title="上架校验未通过，请修复高亮配置项："
          :description="publishErrorText"
        >
          <template #default>
            <div style="margin-top: 8px">
              <el-button
                v-if="highlightSection === 'voucher'"
                size="small"
                type="danger"
                @click="
                  specDrawerVisible = false;
                  navigateTo('/vouchers');
                "
              >
                前往卡密库存池创建并绑定 →
              </el-button>
            </div>
          </template>
        </el-alert>

        <!-- 区块 1：基础信息与外部兑换指引 -->
        <el-card shadow="never" class="section-card">
          <template #header><span class="card-title">① 基础信息、成本与外部兑换指引</span></template>
          <el-form label-position="top">
            <div class="two-col">
              <el-form-item label="所属品牌" required>
                <el-select v-model="specForm.brandId" style="width: 100%">
                  <el-option
                    v-for="b in brands"
                    :key="b.id"
                    :label="b.name || ''"
                    :value="b.id || ''"
                  />
                </el-select>
              </el-form-item>
              <el-form-item label="规格名称" required>
                <el-input v-model="specForm.name" placeholder="如：Plus 月卡（30天）" />
              </el-form-item>
            </div>

            <div class="three-col">
              <el-form-item label="基础售价（CNY）" required>
                <el-input-number v-model="specForm.price" :min="0" :precision="2" style="width: 100%" />
              </el-form-item>
              <el-form-item label="参考成本价（仅后台可见）">
                <el-input-number
                  v-model="specForm.costPrice"
                  :min="0"
                  :precision="2"
                  style="width: 100%"
                />
              </el-form-item>
              <el-form-item label="上游编码（仅后台可见）">
                <el-input v-model="specForm.upstreamCode" placeholder="选填上游 SKU 编码" />
              </el-form-item>
            </div>

            <el-form-item label="简短描述">
              <el-input v-model="specForm.description" placeholder="展示在规格卡片上的卖点描述" />
            </el-form-item>

            <div class="two-col">
              <el-form-item label="外部兑换页 URL">
                <el-input v-model="specForm.redeemUrl" placeholder="https://..." />
              </el-form-item>
              <el-form-item label="兑换按钮文案">
                <el-input v-model="specForm.redeemBtnText" placeholder="如：前往兑换页面" />
              </el-form-item>
            </div>

            <el-form-item label="外部兑换图文指引（支持 Markdown/换行）">
              <el-input v-model="specForm.redeemGuide" type="textarea" :rows="3" />
            </el-form-item>

            <el-form-item label="购买须知">
              <el-input v-model="specForm.mustRead" type="textarea" :rows="2" />
            </el-form-item>

            <div class="two-col">
              <el-form-item>
                <el-checkbox v-model="specForm.mustReadAck">
                  下单前强制勾选同意购买须知（mustReadAck）
                </el-checkbox>
              </el-form-item>
              <el-form-item label="排序值">
                <el-input-number v-model="specForm.sortOrder" :min="0" />
              </el-form-item>
            </div>
          </el-form>
        </el-card>

        <!-- 区块 2：发货方式关联表 -->
        <el-card
          shadow="never"
          class="section-card"
          :class="{ 'highlight-box': highlightSection === 'fulfillment' }"
        >
          <template #header>
            <div class="card-toolbar">
              <span class="card-title">② 发货方式关联与单规格覆写</span>
              <el-button text size="small" type="primary" @click="navigateTo('/settings/fulfillment')">
                管理全局发货方式库 →
              </el-button>
            </div>
          </template>

          <div class="fulfillment-list">
            <div v-for="row in fulfillmentRows" :key="row.methodId" class="fulfillment-row">
              <div class="fulfillment-head">
                <el-checkbox v-model="row.enabled">
                  <strong>{{ row.methodName }}</strong>
                  <el-tag size="small" style="margin-left: 6px">{{ row.methodType }}</el-tag>
                </el-checkbox>
                <span class="muted-text">全局默认价差：+¥{{ row.defaultPriceDelta }}</span>
              </div>

              <div v-if="row.enabled" class="fulfillment-controls">
                <el-input
                  v-model="row.priceDeltaOverrideText"
                  size="small"
                  :placeholder="`留空则继承全局默认价差 +¥${row.defaultPriceDelta}`"
                  style="width: 240px"
                />
                <template v-if="row.methodType === 'MANUAL'">
                  <el-select v-model="row.manualStockMode" size="small" style="width: 130px">
                    <el-option label="不限量（UNLIMITED）" value="UNLIMITED" />
                    <el-option label="限量（LIMITED）" value="LIMITED" />
                  </el-select>
                  <el-input-number
                    v-if="row.manualStockMode === 'LIMITED'"
                    v-model="row.manualStockQty"
                    size="small"
                    :min="0"
                    placeholder="可接单余量"
                  />
                </template>
              </div>
            </div>
          </div>
        </el-card>

        <!-- 区块 3：支付方式绑定 -->
        <el-card
          shadow="never"
          class="section-card"
          :class="{ 'highlight-box': highlightSection === 'payment' }"
        >
          <template #header>
            <div class="card-toolbar">
              <span class="card-title">③ 支付方式关联勾选</span>
              <el-button text size="small" type="primary" @click="navigateTo('/settings/payments')">
                管理支付渠道 →
              </el-button>
            </div>
          </template>

          <el-checkbox-group v-model="selectedPaymentIds">
            <el-checkbox
              v-for="pm in allPayments"
              :key="pm.id"
              :value="pm.id || ''"
              style="margin-bottom: 8px"
            >
              {{ pm.name }}（{{ pm.channelType }} · {{ pm.active ? '全局启用' : '全局停用' }}）
            </el-checkbox>
          </el-checkbox-group>
        </el-card>

        <div style="display: flex; justify-content: flex-end; gap: 10px">
          <el-button @click="specDrawerVisible = false">取消</el-button>
          <el-button type="primary" :loading="specSaving" @click="submitSpecAll">
            保存规格与绑定
          </el-button>
        </div>
      </div>
    </el-drawer>

    <!-- 分类弹窗 -->
    <el-dialog v-model="catDialogVisible" :title="editingCatId ? '编辑分类' : '新建分类'" width="440px">
      <el-form label-position="top">
        <el-form-item label="分类名称" required>
          <el-input v-model="catForm.name" />
        </el-form-item>
        <el-form-item label="图标 URL（可选）">
          <el-input v-model="catForm.iconUrl" />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number v-model="catForm.sortOrder" :min="0" />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="catForm.status">
            <el-radio value="ACTIVE">ACTIVE</el-radio>
            <el-radio value="INACTIVE">INACTIVE</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="catDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="catSaving" @click="submitCat">保存</el-button>
      </template>
    </el-dialog>

    <!-- 品牌弹窗 -->
    <el-dialog v-model="brandDialogVisible" :title="editingBrandId ? '编辑品牌' : '新建品牌'" width="520px">
      <el-form label-position="top">
        <el-form-item label="所属分类" required>
          <el-select v-model="brandForm.categoryId" style="width: 100%">
            <el-option
              v-for="c in categories"
              :key="c.id"
              :label="c.name || ''"
              :value="c.id || ''"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="品牌名称" required>
          <el-input v-model="brandForm.name" placeholder="如：ChatGPT" />
        </el-form-item>
        <el-form-item label="副标题">
          <el-input v-model="brandForm.subtitle" />
        </el-form-item>
        <el-form-item label="品牌说明">
          <el-input v-model="brandForm.description" type="textarea" :rows="2" />
        </el-form-item>
        <div class="two-col">
          <el-form-item label="Logo URL">
            <el-input v-model="brandForm.logoUrl" />
          </el-form-item>
          <el-form-item label="封面 URL">
            <el-input v-model="brandForm.coverUrl" />
          </el-form-item>
        </div>
        <div class="two-col">
          <el-form-item>
            <el-checkbox v-model="brandForm.featured">首页精选推荐（featured）</el-checkbox>
          </el-form-item>
          <el-form-item label="排序">
            <el-input-number v-model="brandForm.sortOrder" :min="0" />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="brandDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="brandSaving" @click="submitBrand">保存</el-button>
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

.fulfillment-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.fulfillment-row {
  padding: 10px 12px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
}

.fulfillment-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.fulfillment-controls {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed #cbd5e1;
}

.highlight-box {
  border: 2px solid #dc2626 !important;
  background: #fef2f2;
}
</style>
