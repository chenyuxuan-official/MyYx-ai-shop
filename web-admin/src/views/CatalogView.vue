<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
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
import { currentRoute, navigateTo } from '../router';
import {
  formatAmount,
  getFulfillmentTypeMeta,
  getPaymentChannelLabel,
  getSpecStatusMeta,
} from '../utils/format';
import FulfillmentSettingsView from './FulfillmentSettingsView.vue';

const VALID_TABS = new Set(['specs', 'brands', 'categories', 'fulfillment-templates']);

const activeTab = ref('specs');
const loading = ref(false);
const categories = ref<AdminCategoryVO[]>([]);
const brands = ref<BrandVO[]>([]);
const specs = ref<SpecSummaryVO[]>([]);
const allFulfillments = ref<FulfillmentMethodVO[]>([]);
const allPayments = ref<PaymentMethodAdminVO[]>([]);

const filterBrandId = ref('');

function syncTabFromQuery(): void {
  const tab = currentRoute.value.query.tab;
  if (tab && VALID_TABS.has(tab)) {
    activeTab.value = tab;
  }
}

function handleTabChange(name: string | number): void {
  const tab = String(name);
  activeTab.value = tab;
  navigateTo('/catalog', {
    replace: true,
    query: tab === 'specs' ? undefined : { tab },
  });
}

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
    ElMessage.error(getErrorMessage(err, '加载商品管理数据失败'));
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
  status: 'ON_SALE',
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
  brandForm.status = 'ON_SALE';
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

// ==================== Spec CRUD + 上架发货方式与支付绑定 ====================
interface FulfillmentRowState {
  methodId: string;
  methodName: string;
  methodType: string;
  description: string;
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
  demoVideoUrl: '',
  sortOrder: 0,
});

const fulfillmentRows = ref<FulfillmentRowState[]>([]);
const defaultFulfillmentMethodId = ref('');
const selectedPaymentIds = ref<string[]>([]);

const hasVoucherEnabled = computed(() =>
  fulfillmentRows.value.some((row) => row.enabled && row.methodType === 'VOUCHER'),
);

const enabledFulfillmentCount = computed(
  () => fulfillmentRows.value.filter((row) => row.enabled).length,
);

function handleFulfillmentToggle(row: FulfillmentRowState): void {
  const enabledRows = fulfillmentRows.value.filter((r) => r.enabled);
  if (row.enabled && !defaultFulfillmentMethodId.value) {
    defaultFulfillmentMethodId.value = row.methodId;
  } else if (!row.enabled && defaultFulfillmentMethodId.value === row.methodId) {
    defaultFulfillmentMethodId.value = enabledRows[0]?.methodId ?? '';
  }
}

function buildFulfillmentRows(detail?: SpecDetailVO): FulfillmentRowState[] {
  const existingMap = new Map(
    (detail?.fulfillmentMethods ?? []).map((b) => [b.methodId ?? '', b]),
  );
  const rows = allFulfillments.value.map((fm, idx) => {
    const bound = existingMap.get(fm.id ?? '');
    return {
      methodId: fm.id ?? '',
      methodName: fm.name ?? '',
      methodType: fm.type ?? 'VOUCHER',
      description: fm.description ?? '',
      defaultPriceDelta: fm.priceDelta ?? '0.00',
      enabled: Boolean(bound && bound.active !== false),
      priceDeltaOverrideText:
        bound?.priceDeltaOverride !== undefined && bound.priceDeltaOverride !== null
          ? String(bound.priceDeltaOverride)
          : '',
      manualStockMode: bound?.manualStockMode ?? 'UNLIMITED',
      manualStockQty: bound?.manualStockQty ?? 0,
      sortOrder: bound?.sortOrder ?? idx + 1,
    };
  });

  // 默认方式为已启用项中 sortOrder 最小者
  const enabledSorted = rows
    .filter((r) => r.enabled)
    .sort((a, b) => a.sortOrder - b.sortOrder);
  defaultFulfillmentMethodId.value = enabledSorted[0]?.methodId ?? '';

  return rows;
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
  specForm.demoVideoUrl = '';
  specForm.sortOrder = 0;
  fulfillmentRows.value = buildFulfillmentRows();
  selectedPaymentIds.value = allPayments.value
    .filter((pm) => pm.active && pm.id)
    .map((pm) => pm.id as string);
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
    specForm.demoVideoUrl = detail.demoVideoUrl ?? '';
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

  const trimmedDemoVideoUrl = specForm.demoVideoUrl.trim();
  if (trimmedDemoVideoUrl !== '' && !/^https?:\/\//i.test(trimmedDemoVideoUrl)) {
    ElMessage.warning('演示视频跳转链接须以 http:// 或 https:// 开头');
    return;
  }

  // 先在前端完成发货方式加价微调等全量校验，避免非法输入导致先落库 DRAFT 规格草稿
  const enabledRows = fulfillmentRows.value.filter((row) => row.enabled);
  const orderedRows = [...enabledRows].sort((a, b) => {
    if (a.methodId === defaultFulfillmentMethodId.value) return -1;
    if (b.methodId === defaultFulfillmentMethodId.value) return 1;
    return a.sortOrder - b.sortOrder;
  });

  const fulfillmentItems: SpecFulfillmentBindItem[] = [];
  for (let idx = 0; idx < orderedRows.length; idx += 1) {
    const row = orderedRows[idx];
    const trimmedDelta = row.priceDeltaOverrideText.trim();
    let parsedDelta: number | undefined;
    if (trimmedDelta !== '') {
      const num = Number(trimmedDelta);
      if (!Number.isFinite(num)) {
        ElMessage.warning(`发货方式「${row.methodName}」的加价微调必须是合法数字`);
        return;
      }
      parsedDelta = num;
    }
    fulfillmentItems.push({
      methodId: row.methodId,
      priceDeltaOverride: parsedDelta,
      manualStockMode: row.methodType === 'MANUAL' ? row.manualStockMode : undefined,
      manualStockQty:
        row.methodType === 'MANUAL' && row.manualStockMode === 'LIMITED'
          ? row.manualStockQty
          : undefined,
      active: true,
      sortOrder: idx,
    });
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
      demoVideoUrl: trimmedDemoVideoUrl,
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
      // 串行完成发货方式绑定 + 支付方式绑定
      await bindSpecFulfillmentMethods(savedId, { items: fulfillmentItems });
      await bindSpecPaymentMethods(savedId, { paymentMethodIds: selectedPaymentIds.value });
    }

    ElMessage.success('规格及发货/支付配置已保存');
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

function goFulfillmentTemplatesTab(): void {
  specDrawerVisible.value = false;
  handleTabChange('fulfillment-templates');
}

watch(
  () => currentRoute.value.query.tab,
  () => {
    if (currentRoute.value.name === 'catalog') {
      syncTabFromQuery();
    }
  },
);

onMounted(() => {
  syncTabFromQuery();
  void loadAll();
});
</script>

<template>
  <div class="page-stack">
    <el-tabs :model-value="activeTab" @tab-change="handleTabChange">
      <!-- 规格管理 -->
      <el-tab-pane label="商品规格" name="specs">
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
            <el-table-column prop="name" label="规格名称" min-width="200">
              <template #default="{ row }">
                <div style="display: flex; align-items: center; gap: 6px; flex-wrap: wrap">
                  <span>{{ row.name }}</span>
                  <el-tag v-if="row.demoVideoUrl" size="small" type="warning" effect="plain">
                    演示视频
                  </el-tag>
                </div>
              </template>
            </el-table-column>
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
                <el-tag size="small" :type="getSpecStatusMeta(row.status).type">
                  {{ getSpecStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="sortOrder" label="排序" width="75" />
            <el-table-column label="操作" width="220" fixed="right">
              <template #default="{ row }">
                <el-button size="small" type="primary" plain @click="openEditSpec(row.id)">
                  编辑/配置
                </el-button>
                <el-button
                  v-if="row.status !== 'ON_SALE'"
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
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="getSpecStatusMeta(row.status).type">
                  {{ getSpecStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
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
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="getSpecStatusMeta(row.status).type">
                  {{ getSpecStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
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

      <!-- 次级 Tab：发货模板设置 -->
      <el-tab-pane label="发货模板设置" name="fulfillment-templates">
        <FulfillmentSettingsView @updated="loadAll" />
      </el-tab-pane>
    </el-tabs>

    <!-- 新增/编辑商品规格抽屉（一站式配置基础信息 + 上架发货方式 + 支付方式） -->
    <el-drawer
      v-model="specDrawerVisible"
      :title="editingSpecId ? '编辑商品规格与上架配置' : '新建商品规格'"
      size="740px"
    >
      <div v-loading="specDrawerLoading" class="page-stack">
        <el-alert
          v-if="publishErrorText"
          type="error"
          show-icon
          :closable="false"
          title="上架校验未通过，请完善高亮配置项："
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
                  navigateTo('/vouchers', {
                    query: editingSpecId ? { specId: editingSpecId } : undefined,
                  });
                "
              >
                前往卡密库存池创建并补货 →
              </el-button>
            </div>
          </template>
        </el-alert>

        <!-- 区块 1：基础信息与售价 -->
        <el-card shadow="never" class="section-card">
          <template #header><span class="card-title">① 基础信息与定价</span></template>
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
                <el-input v-model="specForm.upstreamCode" placeholder="选填上游编码" />
              </el-form-item>
            </div>

            <el-form-item label="卖点描述">
              <el-input v-model="specForm.description" placeholder="展示在规格卡片上的简短卖点" />
            </el-form-item>

            <el-form-item label="演示视频跳转链接（选填）">
              <el-input
                v-model="specForm.demoVideoUrl"
                clearable
                placeholder="https://...（支持 B站 / 抖音 / YouTube 或 mp4/webm 直链，留空则隐藏）"
              />
            </el-form-item>

            <el-form-item label="购买须知">
              <el-input v-model="specForm.mustRead" type="textarea" :rows="2" />
            </el-form-item>

            <div class="two-col">
              <el-form-item>
                <el-checkbox v-model="specForm.mustReadAck">
                  下单前强制勾选同意购买须知
                </el-checkbox>
              </el-form-item>
              <el-form-item label="排序值">
                <el-input-number v-model="specForm.sortOrder" :min="0" />
              </el-form-item>
            </div>
          </el-form>
        </el-card>

        <!-- 区块 2：上架发货方式选择区 -->
        <el-card
          shadow="never"
          class="section-card"
          :class="{ 'highlight-box': highlightSection === 'fulfillment' }"
        >
          <template #header>
            <div class="card-toolbar">
              <div>
                <span class="card-title">② 上架发货方式</span>
                <span class="muted-text" style="margin-left: 8px">
                  可单选自动发卡、单选人工代充或双选并存
                </span>
              </div>
              <el-button text size="small" type="primary" @click="goFulfillmentTemplatesTab">
                维护发货模板 →
              </el-button>
            </div>
          </template>

          <div class="fulfillment-list">
            <div
              v-for="row in fulfillmentRows"
              :key="row.methodId"
              class="fulfillment-row"
              :class="{ 'is-checked': row.enabled }"
            >
              <div class="fulfillment-head">
                <div class="fulfillment-head-left">
                  <el-checkbox v-model="row.enabled" @change="handleFulfillmentToggle(row)">
                    <strong>{{ row.methodName }}</strong>
                  </el-checkbox>
                  <el-tag size="small" :type="getFulfillmentTypeMeta(row.methodType).type">
                    {{ getFulfillmentTypeMeta(row.methodType).label }}
                  </el-tag>
                  <el-tag
                    v-if="row.enabled && defaultFulfillmentMethodId === row.methodId"
                    size="small"
                    type="primary"
                    effect="dark"
                  >
                    默认方式
                  </el-tag>
                </div>

                <div class="fulfillment-head-right">
                  <span class="muted-text">模板默认加价 +¥{{ row.defaultPriceDelta }}</span>
                  <el-button
                    v-if="
                      row.enabled &&
                      enabledFulfillmentCount > 1 &&
                      defaultFulfillmentMethodId !== row.methodId
                    "
                    size="small"
                    text
                    type="primary"
                    @click="defaultFulfillmentMethodId = row.methodId"
                  >
                    设为默认
                  </el-button>
                </div>
              </div>

              <div v-if="row.enabled" class="fulfillment-controls">
                <div class="control-item">
                  <span class="control-label">加价微调（元）</span>
                  <el-input
                    v-model="row.priceDeltaOverrideText"
                    size="small"
                    :placeholder="`留空继承 +¥${row.defaultPriceDelta}`"
                    style="width: 170px"
                  />
                </div>

                <template v-if="row.methodType === 'MANUAL'">
                  <div class="control-item">
                    <span class="control-label">人工接单额度</span>
                    <el-select v-model="row.manualStockMode" size="small" style="width: 110px">
                      <el-option label="不限量" value="UNLIMITED" />
                      <el-option label="限量" value="LIMITED" />
                    </el-select>
                  </div>
                  <div v-if="row.manualStockMode === 'LIMITED'" class="control-item">
                    <span class="control-label">可接单余量</span>
                    <el-input-number
                      v-model="row.manualStockQty"
                      size="small"
                      :min="0"
                      style="width: 110px"
                    />
                  </div>
                </template>
              </div>
            </div>
          </div>

          <!-- 自动发卡兑换指引（勾选自动发卡或已有配置时同屏展示） -->
          <div
            v-if="hasVoucherEnabled || specForm.redeemUrl || specForm.redeemGuide"
            class="redeem-sub-panel"
          >
            <div class="redeem-sub-title">自动发卡兑换指引（展示在顾客发卡成功页与邮件中）</div>
            <el-form label-position="top">
              <div class="two-col">
                <el-form-item label="外部兑换页链接">
                  <el-input v-model="specForm.redeemUrl" placeholder="https://..." />
                </el-form-item>
                <el-form-item label="兑换按钮文案">
                  <el-input v-model="specForm.redeemBtnText" placeholder="如：前往兑换页面" />
                </el-form-item>
              </div>
              <el-form-item label="兑换图文指引（支持换行）" style="margin-bottom: 0">
                <el-input
                  v-model="specForm.redeemGuide"
                  type="textarea"
                  :rows="3"
                  placeholder="填写买家拿到卡密后的兑换步骤说明"
                />
              </el-form-item>
            </el-form>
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
              <span class="card-title">③ 支持的支付方式</span>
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
              {{ pm.name }}（{{ getPaymentChannelLabel(pm.channelType) }} ·
              {{ pm.active ? '全局启用' : '全局停用' }}）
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
            <el-radio value="ACTIVE">启用</el-radio>
            <el-radio value="OFFLINE">停用</el-radio>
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
            <el-checkbox v-model="brandForm.featured">首页精选推荐</el-checkbox>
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
  padding: 12px 14px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.fulfillment-row.is-checked {
  border-color: #93c5fd;
  background: #f0f7ff;
}

.fulfillment-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.fulfillment-head-left,
.fulfillment-head-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.fulfillment-controls {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed #cbd5e1;
}

.control-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.control-label {
  font-size: 12px;
  color: #475569;
}

.redeem-sub-panel {
  margin-top: 14px;
  padding: 12px 14px;
  border: 1px solid #dbeafe;
  border-radius: 10px;
  background: #f8fafc;
}

.redeem-sub-title {
  font-size: 13px;
  font-weight: 700;
  color: #1e3a8a;
  margin-bottom: 10px;
}

.highlight-box {
  border: 2px solid #dc2626 !important;
  background: #fef2f2;
}
</style>
