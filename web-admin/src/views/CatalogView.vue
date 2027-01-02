<script setup lang="ts">
import { computed, h, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type {
  AdminCategoryVO,
  InlineFulfillmentCommand,
  PaymentMethodAdminVO,
  RequiredFieldVO,
  SpecBody,
  SpecDetailVO,
  SpecFulfillmentBindingVO,
  SpecSummaryVO,
  UpstreamChannelVO,
  UpstreamSkuVO,
  VoucherPoolVO,
} from '@shop/api-types';
import {
  bindSpecPaymentMethods,
  createCategory,
  createSpec,
  deleteCategory,
  deleteSpec,
  getSpecDetail,
  getUpstreamChannelDashboard,
  listCategories,
  listPaymentMethods,
  listSpecs,
  listUpstreamChannelSkus,
  listVoucherPools,
  offlineSpec,
  publishSpec,
  updateCategory,
  updateSpec,
} from '../api/admin';
import { getErrorMessage } from '../api/client';
import { currentRoute, navigateTo } from '../router';
import { formatAmount, formatShanghaiTime, getSpecStatusMeta, toSafeNumber } from '../utils/format';

type ActiveTab = 'specs' | 'categories';
type FulfillmentChoice = 'AUTO_CARD' | 'MANUAL_TOPUP';

interface BuyerFieldRow {
  key: string;
  label: string;
  required: boolean;
  secret: boolean;
  placeholder: string;
}

const activeTab = ref<ActiveTab>('specs');
const loading = ref(false);
const categories = ref<AdminCategoryVO[]>([]);
const specs = ref<SpecSummaryVO[]>([]);
const voucherPools = ref<VoucherPoolVO[]>([]);
const paymentMethods = ref<PaymentMethodAdminVO[]>([]);
const upstreamChannels = ref<UpstreamChannelVO[]>([]);
const upstreamSkus = ref<UpstreamSkuVO[]>([]);
const upstreamSkusLoading = ref(false);

// 列表筛选
const selectedCategoryId = ref<string>('ALL');
const keyword = ref('');
const showArchived = ref(false);
const togglingSpecId = ref<string>('');
const deletingSpecId = ref<string>('');
const deletingCategoryId = ref<string>('');

function isArchivedSpec(spec: SpecSummaryVO): boolean {
  return spec.status === 'ARCHIVED';
}

function specRowClassName({ row }: { row: SpecSummaryVO }): string {
  return isArchivedSpec(row) ? 'is-archived-row' : '';
}

const categoryNameMap = computed(() => {
  const map = new Map<string, string>();
  for (const cat of categories.value) {
    if (cat.id) map.set(cat.id, cat.name || cat.id);
  }
  return map;
});

const voucherPoolBySpecId = computed(() => {
  const map = new Map<string, VoucherPoolVO>();
  for (const pool of voucherPools.value) {
    if (pool.specId) map.set(pool.specId, pool);
  }
  return map;
});

function resolvePrimaryFulfillment(
  list?: SpecFulfillmentBindingVO[],
): SpecFulfillmentBindingVO | null {
  if (!list || list.length === 0) return null;
  return list.find((item) => item.active !== false) ?? list[0] ?? null;
}

function resolveFulfillmentKind(
  binding: SpecFulfillmentBindingVO | null,
): FulfillmentChoice | null {
  if (!binding) return null;
  if (binding.fulfillmentType === 'MANUAL_TOPUP' || binding.methodType === 'MANUAL') {
    return 'MANUAL_TOPUP';
  }
  if (
    binding.fulfillmentType === 'AUTO_CARD' ||
    binding.fulfillmentType === 'UPSTREAM_API' ||
    binding.methodType === 'VOUCHER' ||
    binding.methodType === 'UPSTREAM_API'
  ) {
    return 'AUTO_CARD';
  }
  return null;
}

function isHybridBinding(binding: SpecFulfillmentBindingVO | null): boolean {
  if (!binding) return false;
  if (resolveFulfillmentKind(binding) !== 'AUTO_CARD') return false;
  return Boolean(
    binding.hybridEnabled ||
      binding.fulfillmentType === 'UPSTREAM_API' ||
      binding.methodType === 'UPSTREAM_API' ||
      (binding.upstreamChannelId && binding.upstreamSkuId),
  );
}

const filteredSpecs = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return specs.value.filter((spec) => {
    if (selectedCategoryId.value !== 'ALL' && spec.categoryId !== selectedCategoryId.value) {
      return false;
    }
    if (!kw) return true;
    const catName = spec.categoryId ? (categoryNameMap.value.get(spec.categoryId) ?? '') : '';
    return (
      (spec.name ?? '').toLowerCase().includes(kw) ||
      (spec.description ?? '').toLowerCase().includes(kw) ||
      (spec.upstreamCode ?? '').toLowerCase().includes(kw) ||
      catName.toLowerCase().includes(kw)
    );
  });
});

const activeSpecs = computed(() => specs.value.filter((s) => !isArchivedSpec(s)));

const publishedSpecCount = computed(
  () => activeSpecs.value.filter((s) => s.status === 'PUBLISHED' || s.status === 'ON_SALE').length,
);

const totalAutoCardAvailable = computed(() =>
  voucherPools.value.reduce((sum, pool) => sum + (pool.availableCount ?? 0), 0),
);

const manualSpecCount = computed(
  () =>
    activeSpecs.value.filter(
      (s) => resolveFulfillmentKind(resolvePrimaryFulfillment(s.fulfillmentMethods)) === 'MANUAL_TOPUP',
    ).length,
);

function syncTabFromRoute(): void {
  const rawTab = currentRoute.value.query.tab;
  activeTab.value = rawTab === 'categories' ? 'categories' : 'specs';
}

function handleSwitchTab(tab: ActiveTab): void {
  activeTab.value = tab;
  navigateTo('/catalog', {
    replace: true,
    query: tab === 'categories' ? { tab: 'categories' } : {},
  });
}

let loadSeq = 0;

async function loadAll(): Promise<void> {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const [catList, specList, poolList, payList, upstreamDash] = await Promise.all([
      listCategories(),
      listSpecs(undefined, showArchived.value),
      listVoucherPools(),
      listPaymentMethods(),
      getUpstreamChannelDashboard().catch(() => null),
    ]);
    if (seq !== loadSeq) return;
    categories.value = catList;
    specs.value = specList;
    voucherPools.value = poolList;
    paymentMethods.value = payList;
    upstreamChannels.value = upstreamDash?.channels ?? [];
  } catch (err) {
    if (seq !== loadSeq) return;
    ElMessage.error(getErrorMessage(err, '加载商品与分类数据失败'));
  } finally {
    if (seq === loadSeq) {
      loading.value = false;
    }
  }
}

async function loadUpstreamSkusForChannel(channelId: string): Promise<void> {
  if (!channelId) {
    upstreamSkus.value = [];
    return;
  }
  upstreamSkusLoading.value = true;
  try {
    upstreamSkus.value = await listUpstreamChannelSkus(channelId, { availableOnly: false });
  } catch (err) {
    upstreamSkus.value = [];
    ElMessage.error(getErrorMessage(err, '加载该渠道已同步 SKU 失败'));
  } finally {
    upstreamSkusLoading.value = false;
  }
}

// ==================== 商品上下架 / 分级删除 ====================
async function handleTogglePublish(spec: SpecSummaryVO, nextOn: boolean): Promise<void> {
  if (!spec.id || isArchivedSpec(spec)) return;
  togglingSpecId.value = spec.id;
  try {
    if (nextOn) {
      await publishSpec(spec.id);
      ElMessage.success(`「${spec.name}」已上架`);
    } else {
      await offlineSpec(spec.id);
      ElMessage.success(`「${spec.name}」已下架`);
    }
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, nextOn ? '上架失败，请检查配置' : '下架失败'));
  } finally {
    togglingSpecId.value = '';
  }
}

async function handleDeleteSpec(spec: SpecSummaryVO): Promise<void> {
  if (!spec.id || isArchivedSpec(spec) || deletingSpecId.value) return;
  const specName = spec.name || spec.id;
  try {
    await ElMessageBox.confirm(
      h('div', { style: 'line-height: 1.65; color: var(--admin-text-secondary, #4a443d);' }, [
        h('p', { style: 'margin: 0 0 8px; font-weight: 600; color: var(--admin-text-primary, #1c1917);' }, `确认删除商品「${specName}」？系统将按以下规则分级处理：`),
        h('ul', { style: 'margin: 0; padding-left: 18px;' }, [
          h('li', { style: 'margin-bottom: 4px;' }, '无历史订单：将彻底物理删除该商品及其空卡密池与相关配置；'),
          h('li', { style: 'margin-bottom: 4px;' }, '有历史订单：将自动归档隐藏且不影响对账，顾客端不可见且不可下单；'),
          h('li', null, '卡密库存保护：若卡密池仍有未发或锁定卡密，系统会自动拦截，需先前往「卡密管理」作废后再删除。'),
        ]),
      ]),
      '删除商品',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      },
    );
  } catch {
    return;
  }

  deletingSpecId.value = spec.id;
  try {
    const res = await deleteSpec(spec.id);
    if (res.action === 'DELETED') {
      ElMessage.success(res.message || `商品「${specName}」已彻底删除`);
    } else if (res.action === 'ARCHIVED') {
      ElMessage.success(res.message || `商品「${specName}」已归档隐藏`);
    } else {
      ElMessage.success(res.message || `商品「${specName}」处理完成`);
    }
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '删除商品失败'));
  } finally {
    deletingSpecId.value = '';
  }
}

// ==================== 商品新建 / 编辑抽屉 ====================
const specDrawerVisible = ref(false);
const specDrawerLoading = ref(false);
const specSaving = ref(false);
const editingSpecId = ref<string | null>(null);
const editingSpecStatus = ref<string>('DRAFT');
const editingLocalVoucherCount = ref<number>(0);
const advancedPanels = ref<string[]>([]);

const specForm = reactive({
  categoryId: '',
  name: '',
  price: 0,
  description: '',
  sortOrder: 0,
  // 进阶配置（折叠区）
  costPrice: undefined as number | undefined,
  upstreamCode: '',
  mustRead: '',
  mustReadAck: false,
  redeemUrl: '',
  redeemBtnText: '',
  redeemGuide: '',
  demoVideoUrl: '',
  // 发货方式二选一（自动发卡可选开启上游自动兜底）
  fulfillmentType: 'AUTO_CARD' as FulfillmentChoice,
  autoDescription: '',
  allowBackorder: false,
  upstreamFallbackEnabled: false,
  upstreamChannelId: '',
  upstreamSkuId: '',
  upstreamProductId: '',
  maxCostPrice: undefined as number | undefined,
  upstreamCurrentPriceSnapshot: null as string | null,
  manualDescription: '',
  manualDailyLimit: undefined as number | undefined,
  manualTotalLimit: undefined as number | undefined,
  // 支付渠道
  paymentMethodIds: [] as string[],
});

const selectedUpstreamChannel = computed(
  () => upstreamChannels.value.find((ch) => ch.id === specForm.upstreamChannelId) ?? null,
);

const selectedUpstreamSku = computed(
  () => upstreamSkus.value.find((sku) => sku.upstreamSkuId === specForm.upstreamSkuId) ?? null,
);

const upstreamCurrentPriceNum = computed<number | null>(() => {
  if (selectedUpstreamSku.value?.upstreamPrice) {
    return toSafeNumber(selectedUpstreamSku.value.upstreamPrice);
  }
  if (specForm.upstreamCurrentPriceSnapshot) {
    return toSafeNumber(specForm.upstreamCurrentPriceSnapshot);
  }
  return null;
});

const estimatedGrossProfit = computed<number | null>(() => {
  if (upstreamCurrentPriceNum.value === null) return null;
  return Number((toSafeNumber(specForm.price) - upstreamCurrentPriceNum.value).toFixed(2));
});

const estimatedGrossMarginPct = computed<number | null>(() => {
  const sale = toSafeNumber(specForm.price);
  if (estimatedGrossProfit.value === null || sale <= 0) return null;
  return Math.round((estimatedGrossProfit.value / sale) * 100);
});

const minGuaranteedProfit = computed<number | null>(() => {
  if (specForm.maxCostPrice === undefined || specForm.maxCostPrice === null) return null;
  return Number((toSafeNumber(specForm.price) - toSafeNumber(specForm.maxCostPrice)).toFixed(2));
});

function handleUpstreamFallbackToggle(enabled: string | number | boolean): void {
  const on = Boolean(enabled);
  specForm.upstreamFallbackEnabled = on;
  if (on) {
    // 开启上游自动兜底后，物理互斥自动关闭 0 库存欠单模式
    specForm.allowBackorder = false;
    if (!specForm.upstreamChannelId) {
      specForm.upstreamChannelId = upstreamChannels.value.find((c) => c.active)?.id ?? '';
    }
    if (specForm.upstreamChannelId && upstreamSkus.value.length === 0) {
      void loadUpstreamSkusForChannel(specForm.upstreamChannelId);
    }
  }
}

function handleUpstreamChannelChange(channelId: string): void {
  specForm.upstreamSkuId = '';
  specForm.upstreamProductId = '';
  specForm.upstreamCurrentPriceSnapshot = null;
  void loadUpstreamSkusForChannel(channelId);
}

function handleUpstreamSkuChange(skuId: string): void {
  const sku = upstreamSkus.value.find((item) => item.upstreamSkuId === skuId);
  if (sku) {
    specForm.upstreamProductId = sku.upstreamProductId ?? '';
    specForm.upstreamCurrentPriceSnapshot = sku.upstreamPrice ?? null;
  } else {
    specForm.upstreamProductId = '';
    specForm.upstreamCurrentPriceSnapshot = null;
  }
}

const buyerFields = ref<BuyerFieldRow[]>([]);

function parseRequiredFields(raw?: string): BuyerFieldRow[] {
  if (!raw) return [];
  try {
    const parsed = JSON.parse(raw) as RequiredFieldVO[];
    if (!Array.isArray(parsed)) return [];
    return parsed.map((item) => ({
      key: item.key ?? '',
      label: item.label ?? '',
      required: item.required !== false,
      secret: Boolean(item.secret),
      placeholder: item.placeholder ?? '',
    }));
  } catch {
    return [];
  }
}

function serializeBuyerFields(): string {
  const cleaned = buyerFields.value
    .filter((f) => f.key.trim() !== '' || f.label.trim() !== '')
    .map((f, idx) => {
      const label = f.label.trim() || f.key.trim() || `字段${idx + 1}`;
      const key = f.key.trim() || `field_${idx + 1}`;
      return {
        key,
        label,
        required: Boolean(f.required),
        secret: Boolean(f.secret),
        placeholder: f.placeholder.trim() || undefined,
      };
    });
  return JSON.stringify(cleaned);
}

function findDuplicateBuyerFieldKey(): string | null {
  const seen = new Set<string>();
  const nonEmpty = buyerFields.value.filter(
    (f) => f.key.trim() !== '' || f.label.trim() !== '',
  );
  for (let idx = 0; idx < nonEmpty.length; idx += 1) {
    const key = nonEmpty[idx].key.trim() || `field_${idx + 1}`;
    if (seen.has(key)) {
      return key;
    }
    seen.add(key);
  }
  return null;
}

function addQuickBuyerField(preset: 'email' | 'password' | 'note' | 'custom'): void {
  const presets: Record<typeof preset, BuyerFieldRow> = {
    email: {
      key: 'account_email',
      label: '登录邮箱',
      required: true,
      secret: false,
      placeholder: '请输入需代充账号的登录邮箱',
    },
    password: {
      key: 'account_password',
      label: '账号密码',
      required: true,
      secret: true,
      placeholder: '敏感信息自动 AES-256 加密保存',
    },
    note: {
      key: 'remark',
      label: '备注说明',
      required: false,
      secret: false,
      placeholder: '如有特殊要求可在此备注',
    },
    custom: {
      key: '',
      label: '',
      required: true,
      secret: false,
      placeholder: '',
    },
  };
  const next = presets[preset];
  if (preset !== 'custom' && buyerFields.value.some((row) => row.key === next.key)) {
    ElMessage.info(`已存在「${next.label}」字段`);
    return;
  }
  buyerFields.value.push({ ...next });
}

function removeBuyerField(index: number): void {
  buyerFields.value.splice(index, 1);
}

function getDefaultEnabledPaymentIds(): string[] {
  return paymentMethods.value
    .filter((pm) => pm.active && pm.id)
    .map((pm) => pm.id as string);
}

function resetSpecForm(): void {
  editingSpecId.value = null;
  editingSpecStatus.value = 'DRAFT';
  editingLocalVoucherCount.value = 0;
  advancedPanels.value = [];
  upstreamSkus.value = [];

  const activeCategory = categories.value.find((c) => c.status !== 'OFFLINE') ?? categories.value[0];
  specForm.categoryId =
    selectedCategoryId.value !== 'ALL' ? selectedCategoryId.value : (activeCategory?.id ?? '');
  specForm.name = '';
  specForm.price = 0;
  specForm.description = '';
  specForm.sortOrder = 0;
  specForm.costPrice = undefined;
  specForm.upstreamCode = '';
  specForm.mustRead = '';
  specForm.mustReadAck = false;
  specForm.redeemUrl = '';
  specForm.redeemBtnText = '';
  specForm.redeemGuide = '';
  specForm.demoVideoUrl = '';
  specForm.fulfillmentType = 'AUTO_CARD';
  specForm.autoDescription = '付款后秒发卡密与兑换指引，同步发送至收货邮箱';
  specForm.allowBackorder = false;
  specForm.upstreamFallbackEnabled = false;
  specForm.upstreamChannelId = '';
  specForm.upstreamSkuId = '';
  specForm.upstreamProductId = '';
  specForm.maxCostPrice = undefined;
  specForm.upstreamCurrentPriceSnapshot = null;
  specForm.manualDescription = '付款后店主人工接单处理，支持交付后一键擦除敏感资料';
  specForm.manualDailyLimit = undefined;
  specForm.manualTotalLimit = undefined;
  specForm.paymentMethodIds = getDefaultEnabledPaymentIds();
  buyerFields.value = [
    {
      key: 'account_email',
      label: '登录邮箱',
      required: true,
      secret: false,
      placeholder: '请输入需代充账号的登录邮箱',
    },
    {
      key: 'account_password',
      label: '账号密码',
      required: true,
      secret: true,
      placeholder: '敏感信息自动 AES-256 加密保存',
    },
  ];
}

function openCreateSpec(): void {
  if (categories.value.length === 0) {
    ElMessage.warning('请先创建一个商品分类，再新建商品');
    handleSwitchTab('categories');
    openCreateCategory();
    return;
  }
  resetSpecForm();
  specDrawerVisible.value = true;
}

async function openEditSpec(spec: SpecSummaryVO): Promise<void> {
  if (!spec.id || isArchivedSpec(spec)) return;
  resetSpecForm();
  editingSpecId.value = spec.id;
  specDrawerVisible.value = true;
  specDrawerLoading.value = true;
  try {
    const detail: SpecDetailVO = await getSpecDetail(spec.id);
    editingSpecStatus.value = detail.status ?? 'DRAFT';
    editingLocalVoucherCount.value =
      detail.localAvailableVoucherCount ??
      spec.localAvailableVoucherCount ??
      voucherPoolBySpecId.value.get(spec.id)?.availableCount ??
      0;
    specForm.categoryId = detail.categoryId ?? spec.categoryId ?? '';
    specForm.name = detail.name ?? '';
    specForm.price = detail.price ? Number(detail.price) : 0;
    specForm.description = (detail.description ?? '').trim()
      ? (detail.description ?? '')
      : (detail.intro ?? '');
    specForm.sortOrder = detail.sortOrder ?? 0;

    specForm.costPrice =
      detail.costPrice !== undefined && detail.costPrice !== null && detail.costPrice !== ''
        ? Number(detail.costPrice)
        : undefined;
    specForm.upstreamCode = detail.upstreamCode ?? '';
    specForm.mustRead = detail.mustRead ?? '';
    specForm.mustReadAck = Boolean(detail.mustReadAck);
    specForm.redeemUrl = detail.redeemUrl ?? '';
    specForm.redeemBtnText = detail.redeemBtnText ?? '';
    specForm.redeemGuide = detail.redeemGuide ?? '';
    specForm.demoVideoUrl = detail.demoVideoUrl ?? '';

    const primary = resolvePrimaryFulfillment(detail.fulfillmentMethods);
    const kind = resolveFulfillmentKind(primary) ?? 'AUTO_CARD';
    specForm.fulfillmentType = kind;
    if (kind === 'AUTO_CARD') {
      const hybrid = isHybridBinding(primary);
      specForm.upstreamFallbackEnabled = hybrid;
      specForm.autoDescription = primary?.description ?? '';
      specForm.allowBackorder = hybrid ? false : Boolean(primary?.allowBackorder);
      specForm.upstreamChannelId = primary?.upstreamChannelId ?? '';
      specForm.upstreamSkuId = primary?.upstreamSkuId ?? '';
      specForm.upstreamProductId = primary?.upstreamProductId ?? '';
      specForm.maxCostPrice =
        primary?.maxCostPrice !== undefined &&
        primary?.maxCostPrice !== null &&
        primary?.maxCostPrice !== ''
          ? Number(primary.maxCostPrice)
          : undefined;
      specForm.upstreamCurrentPriceSnapshot = primary?.upstreamCurrentPrice ?? null;
      if (hybrid && specForm.upstreamChannelId) {
        void loadUpstreamSkusForChannel(specForm.upstreamChannelId);
      }
    } else {
      specForm.upstreamFallbackEnabled = false;
      specForm.allowBackorder = false;
      specForm.manualDescription = primary?.description ?? '';
      specForm.manualDailyLimit =
        primary?.dailyLimit !== undefined && primary?.dailyLimit !== null
          ? Number(primary.dailyLimit)
          : undefined;
      specForm.manualTotalLimit =
        primary?.totalLimit !== undefined && primary?.totalLimit !== null
          ? Number(primary.totalLimit)
          : undefined;
      buyerFields.value = parseRequiredFields(primary?.requiredFieldsJson);
    }

    specForm.paymentMethodIds =
      detail.paymentMethodIds && detail.paymentMethodIds.length > 0
        ? [...detail.paymentMethodIds]
        : getDefaultEnabledPaymentIds();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '读取商品详情失败'));
    specDrawerVisible.value = false;
  } finally {
    specDrawerLoading.value = false;
  }
}

function buildSpecPayload(): SpecBody {
  let inlineItem: InlineFulfillmentCommand;
  if (specForm.fulfillmentType === 'AUTO_CARD') {
    if (specForm.upstreamFallbackEnabled) {
      inlineItem = {
        fulfillmentType: 'AUTO_CARD',
        description: specForm.autoDescription.trim() || undefined,
        allowBackorder: false,
        upstreamChannelId: specForm.upstreamChannelId || undefined,
        upstreamSkuId: specForm.upstreamSkuId || undefined,
        upstreamProductId: specForm.upstreamProductId || undefined,
        maxCostPrice:
          specForm.maxCostPrice !== undefined && !Number.isNaN(specForm.maxCostPrice)
            ? Number(specForm.maxCostPrice)
            : undefined,
        active: true,
        sortOrder: 0,
      };
    } else {
      inlineItem = {
        fulfillmentType: 'AUTO_CARD',
        description: specForm.autoDescription.trim() || undefined,
        allowBackorder: Boolean(specForm.allowBackorder),
        upstreamChannelId: undefined,
        upstreamSkuId: undefined,
        upstreamProductId: undefined,
        maxCostPrice: undefined,
        active: true,
        sortOrder: 0,
      };
    }
  } else {
    inlineItem = {
      fulfillmentType: 'MANUAL_TOPUP',
      description: specForm.manualDescription.trim() || undefined,
      dailyLimit:
        specForm.manualDailyLimit !== undefined && specForm.manualDailyLimit > 0
          ? Math.floor(specForm.manualDailyLimit)
          : undefined,
      totalLimit:
        specForm.manualTotalLimit !== undefined && specForm.manualTotalLimit > 0
          ? Math.floor(specForm.manualTotalLimit)
          : undefined,
      requiredFieldsJson: serializeBuyerFields(),
      active: true,
      sortOrder: 0,
    };
  }

  return {
    categoryId: specForm.categoryId,
    name: specForm.name.trim(),
    price: Number(specForm.price),
    description: specForm.description.trim(),
    intro: '',
    sortOrder: Number(specForm.sortOrder || 0),
    costPrice:
      specForm.costPrice !== undefined && !Number.isNaN(specForm.costPrice)
        ? Number(specForm.costPrice)
        : undefined,
    upstreamCode: specForm.upstreamCode.trim() || undefined,
    mustRead: specForm.mustRead.trim() || undefined,
    mustReadAck: Boolean(specForm.mustReadAck),
    redeemUrl: specForm.redeemUrl.trim() || undefined,
    redeemBtnText: specForm.redeemBtnText.trim() || undefined,
    redeemGuide: specForm.redeemGuide.trim() || undefined,
    demoVideoUrl: specForm.demoVideoUrl.trim() || undefined,
    fulfillmentMethods: [inlineItem],
  };
}

async function submitSpec(publishImmediately: boolean): Promise<void> {
  if (!specForm.categoryId) {
    ElMessage.warning('请选择所属商品分类');
    return;
  }
  if (!specForm.name.trim()) {
    ElMessage.warning('请填写商品名称');
    return;
  }
  if (specForm.price === undefined || specForm.price <= 0) {
    ElMessage.warning('请填写大于 0 的商品售价');
    return;
  }
  if (specForm.fulfillmentType === 'AUTO_CARD' && specForm.upstreamFallbackEnabled) {
    if (!specForm.upstreamChannelId) {
      ElMessage.warning('请选择绑定的上游渠道');
      return;
    }
    if (!specForm.upstreamSkuId) {
      ElMessage.warning('请选择绑定的上游商品 SKU');
      return;
    }
  }
  if (specForm.fulfillmentType === 'MANUAL_TOPUP') {
    const duplicateKey = findDuplicateBuyerFieldKey();
    if (duplicateKey) {
      ElMessage.warning(`买家下单字段键「${duplicateKey}」重复，请修改后再保存`);
      return;
    }
  }
  if (publishImmediately && specForm.paymentMethodIds.length === 0) {
    ElMessage.warning('立即上架前请至少勾选 1 种支付方式');
    return;
  }

  specSaving.value = true;
  try {
    const payload = buildSpecPayload();
    const saved = editingSpecId.value
      ? await updateSpec(editingSpecId.value, payload)
      : await createSpec(payload);

    const specId = saved.id ?? editingSpecId.value;
    if (!specId) {
      throw new Error('后端未返回商品编号');
    }

    await bindSpecPaymentMethods(specId, {
      paymentMethodIds: specForm.paymentMethodIds,
    });

    if (publishImmediately) {
      try {
        await publishSpec(specId);
        ElMessage.success(editingSpecId.value ? '商品已更新并上架' : '商品已创建并立即上架');
      } catch (pubErr) {
        ElMessage.warning(
          `商品已保存，但未能自动上架：${getErrorMessage(pubErr, '请检查支付或库存配置')}`,
        );
      }
    } else {
      ElMessage.success(editingSpecId.value ? '商品修改已保存' : '商品已存为草稿');
    }

    specDrawerVisible.value = false;
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存商品失败'));
  } finally {
    specSaving.value = false;
  }
}

// ==================== 商品分类 CRUD ====================
const catDialogVisible = ref(false);
const catSaving = ref(false);
const editingCategoryId = ref<string | null>(null);
const catForm = reactive({
  name: '',
  iconUrl: '',
  sortOrder: 0,
  status: 'ACTIVE',
});

function openCreateCategory(): void {
  editingCategoryId.value = null;
  catForm.name = '';
  catForm.iconUrl = '';
  catForm.sortOrder = categories.value.length;
  catForm.status = 'ACTIVE';
  catDialogVisible.value = true;
}

function openEditCategory(cat: AdminCategoryVO): void {
  editingCategoryId.value = cat.id ?? null;
  catForm.name = cat.name ?? '';
  catForm.iconUrl = cat.iconUrl ?? '';
  catForm.sortOrder = cat.sortOrder ?? 0;
  catForm.status = cat.status === 'OFFLINE' ? 'OFFLINE' : 'ACTIVE';
  catDialogVisible.value = true;
}

async function submitCategory(): Promise<void> {
  if (!catForm.name.trim()) {
    ElMessage.warning('请填写分类名称');
    return;
  }
  catSaving.value = true;
  try {
    const body = {
      name: catForm.name.trim(),
      iconUrl: catForm.iconUrl.trim() || undefined,
      sortOrder: Number(catForm.sortOrder || 0),
      status: catForm.status,
    };
    if (editingCategoryId.value) {
      await updateCategory(editingCategoryId.value, body);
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

async function handleDeleteCategory(cat: AdminCategoryVO): Promise<void> {
  if (!cat.id || deletingCategoryId.value) return;
  const catName = cat.name || cat.id;
  try {
    await ElMessageBox.confirm(
      `确认删除分类「${catName}」？若分类下已无商品（含已归档商品），将彻底物理删除；若仍有关联商品，将自动停用下线且不影响历史记录。`,
      '删除商品分类',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      },
    );
  } catch {
    return;
  }
  deletingCategoryId.value = cat.id;
  try {
    const res = await deleteCategory(cat.id);
    if (res.action === 'DELETED') {
      ElMessage.success(res.message || `空分类「${catName}」已彻底删除`);
      if (selectedCategoryId.value === cat.id) {
        selectedCategoryId.value = 'ALL';
      }
    } else if (res.action === 'OFFLINED') {
      ElMessage.success(res.message || `分类「${catName}」仍有关联商品，已自动停用下线`);
    } else {
      ElMessage.success(res.message || '分类处理完成');
    }
    await loadAll();
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '删除分类失败'));
  } finally {
    deletingCategoryId.value = '';
  }
}

watch(
  () => currentRoute.value.query.tab,
  () => syncTabFromRoute(),
);

onMounted(() => {
  syncTabFromRoute();
  void loadAll();
});
</script>

<template>
  <div class="catalog-page">
    <!-- 顶部 2 Tab 切换栏（仅商品列表 / 商品分类） -->
    <div class="catalog-tabs-bar">
      <div class="tabs-group">
        <button
          type="button"
          class="tab-pill"
          :class="{ 'is-active': activeTab === 'specs' }"
          @click="handleSwitchTab('specs')"
        >
          <span>商品列表</span>
          <span class="tab-count mono-text">{{ activeSpecs.length }}</span>
        </button>
        <button
          type="button"
          class="tab-pill"
          :class="{ 'is-active': activeTab === 'categories' }"
          @click="handleSwitchTab('categories')"
        >
          <span>商品分类</span>
          <span class="tab-count mono-text">{{ categories.length }}</span>
        </button>
      </div>

      <div class="tabs-actions">
        <el-button size="default" :loading="loading" @click="loadAll">刷新</el-button>
        <button
          v-if="activeTab === 'specs'"
          type="button"
          class="cta-dark-btn"
          @click="openCreateSpec"
        >
          <span class="plus-gold">+</span>
          <span>新建商品</span>
        </button>
        <button
          v-else
          type="button"
          class="cta-dark-btn"
          @click="openCreateCategory"
        >
          <span class="plus-gold">+</span>
          <span>新建分类</span>
        </button>
      </div>
    </div>

    <!-- Tab 1: 商品列表 -->
    <template v-if="activeTab === 'specs'">
      <div class="metrics-grid">
        <div class="metric-card">
          <div>
            <div class="metric-label">在售商品</div>
            <div class="metric-value mono-text">
              {{ publishedSpecCount }}
              <span class="metric-total">/ {{ activeSpecs.length }}</span>
            </div>
          </div>
          <span class="metric-badge">{{ categories.length }} 个分类</span>
        </div>

        <div class="metric-card">
          <div>
            <div class="metric-label">自动发卡可用库存</div>
            <div class="metric-value mono-text">{{ totalAutoCardAvailable }}</div>
          </div>
          <button
            type="button"
            class="metric-link-badge"
            @click="navigateTo('/vouchers')"
          >
            前往卡密管理 →
          </button>
        </div>

        <div class="metric-card">
          <div>
            <div class="metric-label">人工代充商品</div>
            <div class="metric-value mono-text">
              {{ manualSpecCount }}
              <span class="metric-total">款</span>
            </div>
          </div>
          <span class="metric-badge">二选一极简履约</span>
        </div>
      </div>

      <!-- 分类筛选胶囊 + 搜索 -->
      <div class="filter-toolbar">
        <div class="category-pills">
          <button
            type="button"
            class="cat-pill"
            :class="{ 'is-active': selectedCategoryId === 'ALL' }"
            @click="selectedCategoryId = 'ALL'"
          >
            全部
          </button>
          <button
            v-for="cat in categories"
            :key="cat.id"
            type="button"
            class="cat-pill"
            :class="{ 'is-active': selectedCategoryId === cat.id }"
            @click="selectedCategoryId = cat.id || 'ALL'"
          >
            {{ cat.name }}
          </button>
        </div>

        <div class="filter-controls">
          <label class="archived-toggle">
            <el-switch v-model="showArchived" size="small" @change="loadAll" />
            <span>显示已归档</span>
          </label>
          <el-input
            v-model="keyword"
            placeholder="搜索商品名称、分类或编码..."
            clearable
            style="width: 240px"
          />
        </div>
      </div>

      <!-- 商品表格 -->
      <el-card shadow="never" class="section-card">
        <el-table
          v-loading="loading"
          :data="filteredSpecs"
          :row-class-name="specRowClassName"
          style="width: 100%"
        >
          <el-table-column label="商品名称 / 分类" min-width="260">
            <template #default="{ row }">
              <div class="spec-name-cell">
                <div class="spec-name-row">
                  <span class="spec-name">{{ row.name }}</span>
                  <el-tag
                    v-if="isArchivedSpec(row)"
                    :type="getSpecStatusMeta('ARCHIVED').type"
                    size="small"
                    effect="plain"
                  >
                    {{ getSpecStatusMeta('ARCHIVED').label }}
                  </el-tag>
                </div>
                <div class="spec-sub-row">
                  <span class="cat-badge">
                    {{ (row.categoryId && categoryNameMap.get(row.categoryId)) || '未分类' }}
                  </span>
                  <span v-if="isArchivedSpec(row) && row.archivedAt" class="muted-text mono-text">
                    归档于 {{ formatShanghaiTime(row.archivedAt, false) }}
                  </span>
                  <span v-else-if="row.upstreamCode" class="muted-text mono-text">
                    {{ row.upstreamCode }}
                  </span>
                  <span v-else-if="row.description" class="muted-text spec-desc-clip">
                    {{ row.description }}
                  </span>
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="发货模式" width="150">
            <template #default="{ row }">
              <span
                v-if="
                  resolveFulfillmentKind(resolvePrimaryFulfillment(row.fulfillmentMethods)) === 'AUTO_CARD' &&
                  isHybridBinding(resolvePrimaryFulfillment(row.fulfillmentMethods))
                "
                class="fulfill-tag is-upstream"
              >
                ⚡ 混合自动发卡
              </span>
              <span
                v-else-if="resolveFulfillmentKind(resolvePrimaryFulfillment(row.fulfillmentMethods)) === 'AUTO_CARD'"
                class="fulfill-tag is-auto"
              >
                纯本地发卡
              </span>
              <span
                v-else-if="resolveFulfillmentKind(resolvePrimaryFulfillment(row.fulfillmentMethods)) === 'MANUAL_TOPUP'"
                class="fulfill-tag is-manual"
              >
                人工代充
              </span>
              <span v-else class="muted-text">未配置</span>
            </template>
          </el-table-column>

          <el-table-column label="库存 / 兜底状态" min-width="255">
            <template #default="{ row }">
              <span v-if="isArchivedSpec(row)" class="muted-text">已归档停售</span>
              <template
                v-else-if="
                  resolveFulfillmentKind(resolvePrimaryFulfillment(row.fulfillmentMethods)) === 'AUTO_CARD' &&
                  isHybridBinding(resolvePrimaryFulfillment(row.fulfillmentMethods))
                "
              >
                <div class="stock-row">
                  <span class="status-dot is-ok" />
                  <span class="mono-text">
                    本地 {{ voucherPoolBySpecId.get(row.id)?.availableCount ?? row.localAvailableVoucherCount ?? 0 }} 张
                  </span>
                  <span class="hybrid-fallback-tag">+ 上游兜底</span>
                  <span
                    v-if="resolvePrimaryFulfillment(row.fulfillmentMethods)?.maxCostPrice"
                    class="backorder-tag mono-text"
                  >
                    限价 {{ formatAmount(resolvePrimaryFulfillment(row.fulfillmentMethods)?.maxCostPrice) }}
                  </span>
                  <button
                    type="button"
                    class="inline-link"
                    @click="navigateTo('/vouchers', { query: { specId: row.id } })"
                  >
                    导卡密
                  </button>
                </div>
              </template>
              <template
                v-else-if="resolveFulfillmentKind(resolvePrimaryFulfillment(row.fulfillmentMethods)) === 'AUTO_CARD'"
              >
                <div class="stock-row">
                  <span
                    class="status-dot"
                    :class="
                      (voucherPoolBySpecId.get(row.id)?.availableCount ?? 0) > 0
                        ? voucherPoolBySpecId.get(row.id)?.lowStock
                          ? 'is-warn'
                          : 'is-ok'
                        : resolvePrimaryFulfillment(row.fulfillmentMethods)?.allowBackorder
                          ? 'is-warn'
                          : 'is-danger'
                    "
                  />
                  <span class="mono-text">
                    本地 {{ voucherPoolBySpecId.get(row.id)?.availableCount ?? 0 }} 张
                  </span>
                  <span
                    v-if="resolvePrimaryFulfillment(row.fulfillmentMethods)?.allowBackorder"
                    class="backorder-tag"
                  >
                    0库存可订
                  </span>
                  <button
                    type="button"
                    class="inline-link"
                    @click="navigateTo('/vouchers', { query: { specId: row.id } })"
                  >
                    导卡密
                  </button>
                </div>
              </template>
              <template
                v-else-if="resolveFulfillmentKind(resolvePrimaryFulfillment(row.fulfillmentMethods)) === 'MANUAL_TOPUP'"
              >
                <div class="stock-row">
                  <span class="status-dot is-ok" />
                  <span class="muted-text" style="color: var(--admin-text-secondary)">
                    <template v-if="resolvePrimaryFulfillment(row.fulfillmentMethods)?.dailyLimit">
                      日限 {{ resolvePrimaryFulfillment(row.fulfillmentMethods)?.dailyLimit }} 单
                    </template>
                    <template v-else-if="resolvePrimaryFulfillment(row.fulfillmentMethods)?.totalLimit">
                      总限 {{ resolvePrimaryFulfillment(row.fulfillmentMethods)?.totalLimit }} 单
                    </template>
                    <template v-else>人工接单（不限额）</template>
                  </span>
                </div>
              </template>
              <span v-else class="muted-text">-</span>
            </template>
          </el-table-column>

          <el-table-column label="最终售价" width="120">
            <template #default="{ row }">
              <strong class="price-text mono-text">{{ formatAmount(row.price) }}</strong>
            </template>
          </el-table-column>

          <el-table-column label="上下架" width="110">
            <template #default="{ row }">
              <el-tag
                v-if="isArchivedSpec(row)"
                :type="getSpecStatusMeta('ARCHIVED').type"
                size="small"
                effect="plain"
              >
                {{ getSpecStatusMeta('ARCHIVED').label }}
              </el-tag>
              <el-switch
                v-else
                :model-value="row.status === 'PUBLISHED' || row.status === 'ON_SALE'"
                :loading="togglingSpecId === row.id"
                :disabled="deletingSpecId === row.id"
                @change="(val: string | number | boolean) => handleTogglePublish(row, Boolean(val))"
              />
            </template>
          </el-table-column>

          <el-table-column label="操作" width="140" fixed="right">
            <template #default="{ row }">
              <span v-if="isArchivedSpec(row)" class="muted-text">已归档</span>
              <div v-else class="row-actions">
                <el-button
                  size="small"
                  text
                  type="primary"
                  :disabled="deletingSpecId === row.id"
                  @click="openEditSpec(row)"
                >
                  编辑
                </el-button>
                <el-button
                  size="small"
                  text
                  type="danger"
                  :loading="deletingSpecId === row.id"
                  @click="handleDeleteSpec(row)"
                >
                  删除
                </el-button>
              </div>
            </template>
          </el-table-column>

          <template #empty>
            <el-empty description="暂无商品，点击右上角「新建商品」开始上架" :image-size="64" />
          </template>
        </el-table>
      </el-card>
    </template>

    <!-- Tab 2: 商品分类 -->
    <template v-else>
      <el-card shadow="never" class="section-card">
        <template #header>
          <div class="card-toolbar">
            <div>
              <span class="card-title">商品分类</span>
              <span class="muted-text" style="margin-left: 10px">
                分类直挂商品，无需额外配置商品品牌
              </span>
            </div>
          </div>
        </template>

        <el-table v-loading="loading" :data="categories" style="width: 100%">
          <el-table-column prop="name" label="分类名称" min-width="180">
            <template #default="{ row }">
              <strong style="color: var(--admin-text-primary)">{{ row.name }}</strong>
            </template>
          </el-table-column>
          <el-table-column prop="sortOrder" label="排序值" width="100" />
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="row.status === 'OFFLINE' ? 'info' : 'success'" size="small">
                {{ row.status === 'OFFLINE' ? '已停用' : '启用中' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="175">
            <template #default="{ row }">
              <span class="muted-text mono-text">{{ formatShanghaiTime(row.createdAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <el-button size="small" text type="primary" @click="openEditCategory(row)">
                编辑
              </el-button>
              <el-button
                size="small"
                text
                type="danger"
                :loading="deletingCategoryId === row.id"
                @click="handleDeleteCategory(row)"
              >
                删除
              </el-button>
            </template>
          </el-table-column>
          <template #empty>
            <el-empty description="暂无商品分类，请先新建分类（如 ChatGPT、Gemini）" :image-size="64" />
          </template>
        </el-table>
      </el-card>
    </template>

    <!-- 新建 / 编辑商品抽屉（三选一分段式） -->
    <el-drawer
      v-model="specDrawerVisible"
      size="620px"
      destroy-on-close
      class="spec-drawer"
    >
      <template #header>
        <div style="display: flex; align-items: center; justify-content: space-between; width: 100%; padding-right: 12px">
          <div>
            <div class="drawer-heading">
              {{ editingSpecId ? `编辑商品 · ${specForm.name || ''}` : '新建商品' }}
            </div>
            <div class="drawer-sub">
              分类直挂 · 自动发卡（可选上游自动兜底）/ 人工代充二选一
            </div>
          </div>
          <span v-if="specForm.price > 0" class="section-pill mono-text">
            店铺售价 {{ formatAmount(specForm.price) }}
          </span>
        </div>
      </template>

      <div v-loading="specDrawerLoading" class="drawer-form-body">
        <!-- 1. 基础信息 -->
        <div class="form-section">
          <div class="section-head">
            <span class="section-title">1. 基础信息</span>
            <span class="section-pill">单一最终售价 · 所见即所得</span>
          </div>

          <el-form label-position="top">
            <div class="grid-2">
              <el-form-item label="所属分类" required>
                <el-select v-model="specForm.categoryId" placeholder="选择分类" style="width: 100%">
                  <el-option
                    v-for="cat in categories"
                    :key="cat.id"
                    :label="cat.name || cat.id || ''"
                    :value="cat.id || ''"
                  />
                </el-select>
              </el-form-item>

              <el-form-item label="最终售价 (CNY)" required>
                <el-input-number
                  v-model="specForm.price"
                  :min="0.01"
                  :max="99999"
                  :precision="2"
                  :step="1"
                  controls-position="right"
                  style="width: 100%"
                />
              </el-form-item>
            </div>

            <el-form-item label="商品名称" required>
              <el-input
                v-model="specForm.name"
                placeholder="如：ChatGPT Plus 月卡（自助兑换码）"
                maxlength="120"
              />
            </el-form-item>

            <div class="grid-2">
              <el-form-item label="商品简介（选填）">
                <el-input
                  v-model="specForm.description"
                  placeholder="一句话卖点，展示在商品卡片下方"
                  maxlength="200"
                />
              </el-form-item>

              <el-form-item label="前台排序（越小越靠前）">
                <el-input-number
                  v-model="specForm.sortOrder"
                  :min="0"
                  :max="9999"
                  controls-position="right"
                  style="width: 100%"
                />
              </el-form-item>
            </div>
          </el-form>

          <!-- 进阶配置折叠区 -->
          <el-collapse v-model="advancedPanels" class="advanced-collapse">
            <el-collapse-item name="advanced">
              <template #title>
                <span class="advanced-title">进阶配置（成本价、购前必读、外部兑换指引、演示视频）</span>
              </template>
              <el-form label-position="top" size="small">
                <div class="grid-2">
                  <el-form-item label="参考成本价（仅后台可见）">
                    <el-input-number
                      v-model="specForm.costPrice"
                      :min="0"
                      :max="99999"
                      :precision="2"
                      controls-position="right"
                      style="width: 100%"
                    />
                  </el-form-item>
                  <el-form-item label="上游商品编码（仅后台可见）">
                    <el-input v-model="specForm.upstreamCode" placeholder="如：GPT-PLUS-30D" />
                  </el-form-item>
                </div>

                <el-form-item label="购前必读说明">
                  <el-input
                    v-model="specForm.mustRead"
                    type="textarea"
                    :rows="2"
                    placeholder="填写售后规则或注意事项"
                  />
                </el-form-item>

                <el-form-item>
                  <el-checkbox v-model="specForm.mustReadAck">
                    下单前强制要求买家勾选「已阅读并同意购买须知」
                  </el-checkbox>
                </el-form-item>

                <div class="grid-2">
                  <el-form-item label="外部兑换页链接">
                    <el-input v-model="specForm.redeemUrl" placeholder="https://..." />
                  </el-form-item>
                  <el-form-item label="兑换按钮文案">
                    <el-input v-model="specForm.redeemBtnText" placeholder="如：前往兑换" />
                  </el-form-item>
                </div>

                <el-form-item label="交付后图文兑换指引">
                  <el-input
                    v-model="specForm.redeemGuide"
                    type="textarea"
                    :rows="2"
                    placeholder="付款拿到卡密后展示给买家的使用步骤"
                  />
                </el-form-item>

                <el-form-item label="演示视频链接（选填）">
                  <el-input v-model="specForm.demoVideoUrl" placeholder="https://..." />
                </el-form-item>
              </el-form>
            </el-collapse-item>
          </el-collapse>
        </div>

        <!-- 2. 发货方式二选一（方案 A · 极简开关型） -->
        <div class="form-section">
          <div class="section-head">
            <span class="section-title">2. 发货方式（二选一）</span>
            <span class="muted-text">
              {{
                specForm.fulfillmentType === 'AUTO_CARD' && specForm.upstreamFallbackEnabled
                  ? '已启用混合兜底：本地优先 → 空池切上游'
                  : '选择自动发卡后，可按需开启上游兜底'
              }}
            </span>
          </div>

          <div class="fulfill-radio-grid" role="radiogroup" aria-label="发货方式二选一">
            <button
              type="button"
              class="fulfill-choice-card"
              :class="{ 'is-selected': specForm.fulfillmentType === 'AUTO_CARD' }"
              @click="specForm.fulfillmentType = 'AUTO_CARD'"
            >
              <div class="choice-head">
                <span class="choice-icon">⚡</span>
                <span class="choice-title">自动发卡</span>
                <span class="choice-radio" />
              </div>
              <div class="choice-desc">优先消费本地卡密池，可选绑定上游自动兜底</div>
            </button>
            <button
              type="button"
              class="fulfill-choice-card"
              :class="{ 'is-selected': specForm.fulfillmentType === 'MANUAL_TOPUP' }"
              @click="specForm.fulfillmentType = 'MANUAL_TOPUP'"
            >
              <div class="choice-head">
                <span class="choice-icon">👤</span>
                <span class="choice-title">人工代充</span>
                <span class="choice-radio" />
              </div>
              <div class="choice-desc">买家提交账号资料，店主人工接单上号充值</div>
            </button>
          </div>

          <!-- 自动发卡配置区（纯本地 / 混合自动发卡开关展开） -->
          <div v-if="specForm.fulfillmentType === 'AUTO_CARD'" class="fulfill-detail-panel">
            <!-- 本地卡密池余量条 -->
            <div class="pool-strip">
              <div class="pool-strip-left">
                <span
                  class="status-dot"
                  :class="editingLocalVoucherCount > 0 ? 'is-ok' : 'is-warn'"
                />
                <span>
                  本地卡密池余量：
                  <strong class="mono-text" style="color: var(--admin-text-primary)">
                    {{ editingLocalVoucherCount }} 张可用
                  </strong>
                  <span class="muted-text">
                    （{{
                      specForm.upstreamFallbackEnabled
                        ? '优先消化回收/囤货卡'
                        : 'FIFO 先进先出'
                    }}）
                  </span>
                </span>
              </div>
              <button
                v-if="editingSpecId"
                type="button"
                class="inline-link"
                @click="
                  specDrawerVisible = false;
                  navigateTo('/vouchers', { query: { specId: editingSpecId || undefined } });
                "
              >
                {{ specForm.upstreamFallbackEnabled ? '查看本地池 →' : '前往导入卡密 →' }}
              </button>
            </div>

            <!-- 独立开关卡片：开启上游自动兜底（混合自动发卡） -->
            <div
              class="hybrid-switch-card"
              :class="{ 'is-hybrid-on': specForm.upstreamFallbackEnabled }"
            >
              <div class="backorder-switch-head">
                <div class="hybrid-switch-title-wrap">
                  <span class="backorder-switch-title">开启上游自动兜底（混合自动发卡）</span>
                  <span
                    class="mode-chip"
                    :class="specForm.upstreamFallbackEnabled ? 'is-hybrid' : 'is-local'"
                  >
                    {{ specForm.upstreamFallbackEnabled ? '已开启 · 混合模式' : '未开启 · 纯本地' }}
                  </span>
                </div>
                <el-switch
                  :model-value="specForm.upstreamFallbackEnabled"
                  @change="handleUpstreamFallbackToggle"
                />
              </div>

              <div v-if="!specForm.upstreamFallbackEnabled" class="backorder-switch-hint">
                开启后将升级为混合模式：优先消化本地池卡密（发前自动复检防废卡），本地售罄时自动向绑定上游拉取新卡，无需手动切渠道。
              </div>

              <div v-else class="upstream-expand-box">
                <div class="hybrid-flow-note">
                  <span>✓</span>
                  <span>
                    <strong>发卡顺序：</strong>优先取本地池（发前自动复检防废卡，坏卡自动作废换下张）→
                    本地池空自动切上游拉新卡。
                  </span>
                </div>

                <el-form label-position="top">
                  <div class="upstream-select-grid">
                    <el-form-item label="上游渠道" required>
                      <el-select
                        v-model="specForm.upstreamChannelId"
                        placeholder="选择上游渠道"
                        style="width: 100%"
                        @change="handleUpstreamChannelChange"
                      >
                        <el-option
                          v-for="ch in upstreamChannels"
                          :key="ch.id"
                          :label="`${ch.name || ch.id || ''}${ch.active ? '' : '（已停用）'}`"
                          :value="ch.id || ''"
                        />
                      </el-select>
                    </el-form-item>

                    <el-form-item label="绑定上游商品 SKU" required>
                      <el-select
                        v-model="specForm.upstreamSkuId"
                        v-loading="upstreamSkusLoading"
                        filterable
                        placeholder="选择已同步 SKU"
                        style="width: 100%"
                        @change="handleUpstreamSkuChange"
                      >
                        <el-option
                          v-for="sku in upstreamSkus"
                          :key="sku.upstreamSkuId"
                          :label="`${sku.productName || ''}${sku.skuName ? ' · ' + sku.skuName : ''} · ${formatAmount(sku.upstreamPrice, sku.currency)}`"
                          :value="sku.upstreamSkuId || ''"
                          :disabled="sku.available === false"
                        />
                      </el-select>
                    </el-form-item>
                  </div>

                  <!-- 实时毛利与防涨价保底三栏卡 -->
                  <div class="margin-box">
                    <div>
                      <div class="margin-k">上游实时进货价</div>
                      <div class="margin-v mono-text">
                        {{
                          upstreamCurrentPriceNum !== null
                            ? formatAmount(upstreamCurrentPriceNum)
                            : '--'
                        }}
                      </div>
                    </div>
                    <div>
                      <div class="margin-k">预估单笔毛利</div>
                      <div
                        class="margin-v mono-text"
                        :class="
                          estimatedGrossProfit === null
                            ? ''
                            : estimatedGrossProfit >= 0
                              ? 'is-ok'
                              : 'is-danger'
                        "
                      >
                        <template v-if="estimatedGrossProfit !== null">
                          {{ estimatedGrossProfit >= 0 ? '+' : '' }}{{ formatAmount(estimatedGrossProfit) }}
                          <span v-if="estimatedGrossMarginPct !== null" style="font-size: 11px">
                            ({{ estimatedGrossMarginPct }}%)
                          </span>
                        </template>
                        <template v-else>--</template>
                      </div>
                    </div>
                    <div>
                      <div class="margin-k">防涨价保底毛利</div>
                      <div
                        class="margin-v mono-text"
                        :class="
                          minGuaranteedProfit === null
                            ? ''
                            : minGuaranteedProfit >= 0
                              ? 'is-accent'
                              : 'is-danger'
                        "
                      >
                        <template v-if="minGuaranteedProfit !== null">
                          ≥ {{ formatAmount(minGuaranteedProfit) }}
                        </template>
                        <template v-else>未设熔断</template>
                      </div>
                    </div>
                  </div>

                  <el-form-item style="margin-top: 12px; margin-bottom: 8px">
                    <template #label>
                      <div style="display: flex; justify-content: space-between; width: 100%">
                        <span>最高允许进货价（防涨价拦截线）</span>
                        <span style="color: #b45309; font-size: 11.5px">超价自动拦截进待办</span>
                      </div>
                    </template>
                    <el-input-number
                      v-model="specForm.maxCostPrice"
                      :min="0.01"
                      :max="99999"
                      :precision="2"
                      :step="1"
                      placeholder="留空不限制，建议设为售价以下"
                      controls-position="right"
                      style="width: 100%"
                    />
                    <div class="muted-text" style="margin-top: 4px">
                      拉卡前若上游实时进货价高于此红线，系统自动拦截不扣款并邮件告警店主。
                    </div>
                  </el-form-item>
                </el-form>

                <div class="auto-pool-tip">
                  <template v-if="selectedUpstreamChannel">
                    当前渠道核销模式：
                    <strong>
                      {{
                        selectedUpstreamChannel.redeemMode === 'IN_SITE_PROXY'
                          ? '站内直充代理（零跳转 /redeem，本地回收卡与上游新卡统一生效）'
                          : `外部白标页（${selectedUpstreamChannel.externalRedeemUrl || '未配置网址'}）`
                      }}
                    </strong>
                  </template>
                  <template v-else>
                    尚未配置上游渠道？可先前往
                    <button
                      type="button"
                      class="inline-link"
                      @click="
                        specDrawerVisible = false;
                        navigateTo('/settings/upstream');
                      "
                    >
                      上游渠道看板 →
                    </button>
                  </template>
                </div>
              </div>
            </div>

            <!-- 0 库存接单开关（纯本地可切换；开启混合兜底时自动关闭并置灰锁定） -->
            <div
              class="backorder-switch-box"
              :class="{ 'is-locked': specForm.upstreamFallbackEnabled }"
            >
              <div class="backorder-switch-head">
                <span class="backorder-switch-title">
                  {{
                    specForm.upstreamFallbackEnabled
                      ? '允许 0 库存接单 · 已自动关闭（混合模式由上游实时兜底，无需欠单）'
                      : '允许 0 库存接单（先下单后补货）'
                  }}
                </span>
                <el-switch
                  v-model="specForm.allowBackorder"
                  :disabled="specForm.upstreamFallbackEnabled"
                />
              </div>
              <div v-if="!specForm.upstreamFallbackEnabled" class="backorder-switch-hint">
                开启后本地卡密池归零仍允许下单支付，订单落入待办中心，导入卡密可自动按付款顺序 FIFO 补发或手动重试。
              </div>
            </div>

            <el-form label-position="top" style="margin-top: 2px">
              <el-form-item label="前台交付说明（选填）" style="margin-bottom: 8px">
                <el-input
                  v-model="specForm.autoDescription"
                  placeholder="如：付款后秒发卡密与兑换指引，同步发送至收货邮箱"
                />
              </el-form-item>
            </el-form>

            <div v-if="!specForm.upstreamFallbackEnabled" class="auto-pool-tip">
              当前模式：<strong>纯本地自动发卡</strong>。系统将自动为该商品维护 1:1 专属卡密池，不触发任何上游 API 扣款。
            </div>
          </div>

          <!-- 人工代充配置区 -->
          <div v-else class="fulfill-detail-panel">
            <el-form label-position="top">
              <div class="grid-2">
                <el-form-item label="每日接单额度（留空不限）">
                  <el-input-number
                    v-model="specForm.manualDailyLimit"
                    :min="1"
                    :max="9999"
                    placeholder="不限"
                    controls-position="right"
                    style="width: 100%"
                  />
                </el-form-item>
                <el-form-item label="总接单额度（留空不限）">
                  <el-input-number
                    v-model="specForm.manualTotalLimit"
                    :min="1"
                    :max="99999"
                    placeholder="不限"
                    controls-position="right"
                    style="width: 100%"
                  />
                </el-form-item>
              </div>

              <el-form-item label="前台代充说明（选填）">
                <el-input
                  v-model="specForm.manualDescription"
                  placeholder="如：付款后 15 分钟内人工上号完成充值"
                />
              </el-form-item>
            </el-form>

            <!-- 可视化买家下单字段编辑器 -->
            <div class="buyer-fields-editor">
              <div class="buyer-fields-header">
                <span class="buyer-fields-title">买家下单需填写字段</span>
                <span class="encrypt-badge">勾选「加密」自动 AES-256 加密</span>
              </div>

              <div class="quick-field-bar">
                <button
                  type="button"
                  class="quick-chip"
                  @click="addQuickBuyerField('email')"
                >
                  + 登录邮箱
                </button>
                <button
                  type="button"
                  class="quick-chip is-secret"
                  @click="addQuickBuyerField('password')"
                >
                  + 账号密码 (加密)
                </button>
                <button
                  type="button"
                  class="quick-chip"
                  @click="addQuickBuyerField('note')"
                >
                  + 备注说明
                </button>
                <button
                  type="button"
                  class="quick-chip"
                  @click="addQuickBuyerField('custom')"
                >
                  + 自定义字段
                </button>
              </div>

              <div v-if="buyerFields.length === 0" class="muted-text" style="padding: 8px 0">
                当前未设置买家字段，可点击上方快捷按钮添加。
              </div>

              <div v-else class="buyer-field-list">
                <div v-for="(field, idx) in buyerFields" :key="idx" class="buyer-field-row">
                  <div class="buyer-field-inputs">
                    <el-input v-model="field.label" size="small" placeholder="字段名称（如 登录邮箱）" />
                    <el-input v-model="field.key" size="small" placeholder="字段键（如 account_email）" />
                  </div>
                  <div class="buyer-field-options">
                    <el-input
                      v-model="field.placeholder"
                      size="small"
                      placeholder="输入框提示语（选填）"
                      style="flex: 1"
                    />
                    <el-checkbox v-model="field.required" size="small">必填</el-checkbox>
                    <el-checkbox v-model="field.secret" size="small">加密</el-checkbox>
                    <el-button size="small" text type="danger" @click="removeBuyerField(idx)">
                      删除
                    </el-button>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- 3. 支付方式 -->
        <div class="form-section">
          <div class="section-head">
            <span class="section-title">3. 支付方式</span>
            <span class="muted-text">新建默认勾选所有已启用通道</span>
          </div>
          <el-checkbox-group v-model="specForm.paymentMethodIds" class="payment-check-group">
            <el-checkbox
              v-for="pm in paymentMethods"
              :key="pm.id"
              :value="pm.id || ''"
            >
              <span>{{ pm.name || pm.providerCode || pm.id }}</span>
              <el-tag
                size="small"
                :type="pm.active ? 'success' : 'info'"
                effect="plain"
                style="margin-left: 6px"
              >
                {{ pm.active ? '已启用' : '未启用' }}
              </el-tag>
            </el-checkbox>
          </el-checkbox-group>
        </div>
      </div>

      <template #footer>
        <div class="drawer-footer-bar">
          <el-button @click="specDrawerVisible = false">取消</el-button>
          <div class="drawer-footer-actions">
            <el-button :loading="specSaving" @click="submitSpec(false)">
              {{ editingSpecId ? '保存修改' : '存为草稿' }}
            </el-button>
            <el-button type="primary" :loading="specSaving" @click="submitSpec(true)">
              保存并立即上架
            </el-button>
          </div>
        </div>
      </template>
    </el-drawer>

    <!-- 新建 / 编辑分类 Dialog -->
    <el-dialog
      v-model="catDialogVisible"
      :title="editingCategoryId ? '编辑商品分类' : '新建商品分类'"
      width="440px"
    >
      <el-form label-position="top">
        <el-form-item label="分类名称" required>
          <el-input v-model="catForm.name" placeholder="如：ChatGPT、Gemini、Claude" maxlength="60" />
        </el-form-item>
        <div class="grid-2">
          <el-form-item label="排序值（越小越靠前）">
            <el-input-number
              v-model="catForm.sortOrder"
              :min="0"
              :max="9999"
              controls-position="right"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="状态">
            <el-radio-group v-model="catForm.status">
              <el-radio value="ACTIVE">启用</el-radio>
              <el-radio value="OFFLINE">停用</el-radio>
            </el-radio-group>
          </el-form-item>
        </div>
        <el-form-item label="图标链接（选填）">
          <el-input v-model="catForm.iconUrl" placeholder="留空则使用默认文字标识" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="catDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="catSaving" @click="submitCategory">保存分类</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.catalog-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.catalog-tabs-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--admin-border);
  flex-wrap: wrap;
}

.tabs-group {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tab-pill {
  height: 36px;
  padding: 0 14px;
  border-radius: 9px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--admin-text-muted);
  font-size: 13.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.tab-pill:hover {
  color: var(--admin-text-primary);
  background: var(--admin-bg-hover);
}

.tab-pill.is-active {
  background: var(--admin-accent-soft);
  color: var(--admin-accent-dark);
  border-color: var(--admin-accent-border);
}

.tab-count {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--admin-bg-hover);
  color: var(--admin-text-muted);
}

.tab-pill.is-active .tab-count {
  background: rgba(198, 125, 36, 0.16);
  color: var(--admin-accent-dark);
}

.tabs-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.cta-dark-btn {
  height: 34px;
  padding: 0 15px;
  border-radius: 9px;
  border: none;
  background: var(--admin-cta-bg);
  color: var(--admin-cta-text);
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  box-shadow: 0 2px 6px rgba(28, 25, 23, 0.16);
  transition: opacity 0.15s ease;
}

.cta-dark-btn:hover {
  opacity: 0.92;
}

.plus-gold {
  color: #f0b854;
  font-weight: 800;
}

.metrics-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.metric-card {
  background: var(--admin-bg-surface);
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  padding: 13px 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  box-shadow: 0 1px 2px rgba(28, 25, 23, 0.03);
}

.metric-label {
  font-size: 12px;
  color: var(--admin-text-muted);
}

.metric-value {
  font-size: 21px;
  font-weight: 700;
  color: var(--admin-text-primary);
  margin-top: 2px;
}

.metric-total {
  font-size: 13px;
  font-weight: 500;
  color: var(--admin-text-muted);
}

.metric-badge {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--admin-accent-dark);
  background: var(--admin-accent-soft);
  padding: 3px 9px;
  border-radius: 999px;
  white-space: nowrap;
}

.metric-link-badge {
  border: 1px solid #bbf7d0;
  background: #ecf8f1;
  color: #157347;
  font-size: 11.5px;
  font-weight: 600;
  padding: 4px 10px;
  border-radius: 999px;
  cursor: pointer;
  white-space: nowrap;
}

.filter-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.category-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.cat-pill {
  height: 30px;
  padding: 0 12px;
  border-radius: 999px;
  border: 1px solid var(--admin-border);
  background: var(--admin-bg-surface);
  color: var(--admin-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.cat-pill:hover {
  border-color: var(--admin-border-strong);
}

.cat-pill.is-active {
  background: var(--admin-text-primary);
  border-color: var(--admin-text-primary);
  color: #fdfbf7;
  font-weight: 600;
}

.filter-controls {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.archived-toggle {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 11px;
  border-radius: 8px;
  border: 1px solid var(--admin-border);
  background: var(--admin-bg-surface);
  color: var(--admin-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  user-select: none;
}

.spec-name-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.spec-name-row {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.spec-name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--admin-text-primary);
}

.row-actions {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

:deep(.el-table__row.is-archived-row) {
  background-color: var(--admin-bg-subtle);
  opacity: 0.72;
}

:deep(.el-table__row.is-archived-row .spec-name) {
  color: var(--admin-text-muted);
}

.spec-sub-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.spec-desc-clip {
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cat-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 5px;
  background: var(--admin-bg-subtle);
  color: var(--admin-text-secondary);
  border: 1px solid var(--admin-border);
}

.fulfill-tag {
  font-size: 11.5px;
  font-weight: 600;
  padding: 3px 9px;
  border-radius: 6px;
  display: inline-block;
  white-space: nowrap;
}

.fulfill-tag.is-auto {
  background: var(--admin-accent-soft);
  color: var(--admin-accent-dark);
  border: 1px solid var(--admin-accent-border);
}

.fulfill-tag.is-upstream {
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

.fulfill-tag.is-manual {
  background: #f4f1ea;
  color: #4a443d;
  border: 1px solid #dfd7c8;
}

.stock-row {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  flex-wrap: wrap;
}

.backorder-tag {
  font-size: 11px;
  font-weight: 600;
  line-height: 1.3;
  padding: 1px 6px;
  border-radius: 5px;
  background: #fef3c7;
  color: #b45309;
  border: 1px solid #fcd34d;
  white-space: nowrap;
}

.hybrid-fallback-tag {
  font-size: 11px;
  font-weight: 700;
  line-height: 1.3;
  padding: 1px 6px;
  border-radius: 5px;
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
  white-space: nowrap;
}

.status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
}

.status-dot.is-ok {
  background: #198754;
}

.status-dot.is-warn {
  background: #d97706;
}

.status-dot.is-danger {
  background: #dc2626;
}

.inline-link {
  border: none;
  background: transparent;
  color: var(--admin-accent-dark);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 0 2px;
}

.inline-link:hover {
  text-decoration: underline;
}

.price-text {
  font-size: 14px;
  color: var(--admin-text-primary);
}

/* 抽屉表单 */
.drawer-heading {
  font-size: 16px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.drawer-sub {
  font-size: 12px;
  color: var(--admin-text-muted);
  margin-top: 2px;
  font-weight: 400;
}

.drawer-form-body {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.form-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.section-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.section-pill {
  font-size: 11px;
  font-weight: 600;
  color: var(--admin-accent-dark);
  background: var(--admin-accent-soft);
  padding: 2px 8px;
  border-radius: 999px;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.advanced-collapse {
  border: 1px solid var(--admin-border);
  border-radius: 10px;
  overflow: hidden;
  background: var(--admin-bg-subtle);
}

.advanced-collapse :deep(.el-collapse-item__header) {
  background: var(--admin-bg-subtle);
  padding: 0 12px;
  height: 38px;
  border-bottom: none;
}

.advanced-collapse :deep(.el-collapse-item__wrap) {
  background: #ffffff;
  border-top: 1px solid var(--admin-border);
}

.advanced-collapse :deep(.el-collapse-item__content) {
  padding: 12px 14px 4px;
}

.advanced-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--admin-text-secondary);
}

/* 分段式 3 选 1 + 毛利测算 + 剩卡防呆 */
.seg-bar {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 4px;
  background: #f2ebe0;
  padding: 4px;
  border-radius: 10px;
}

.seg-item {
  border: none;
  background: transparent;
  text-align: center;
  padding: 9px 6px;
  border-radius: 8px;
  font-size: 12.5px;
  font-weight: 600;
  color: #575049;
  cursor: pointer;
  transition: all 0.15s ease;
}

.seg-item.is-active {
  background: #ffffff;
  color: var(--admin-accent-dark);
  font-weight: 700;
  box-shadow: 0 2px 6px rgba(28, 25, 23, 0.08);
}

.stock-guard-card {
  background: #fffbeb;
  border: 1px solid #fcd34d;
  border-radius: 11px;
  padding: 11px 13px;
  margin-bottom: 14px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
}

.stock-guard-text {
  font-size: 12px;
  color: #92400e;
  line-height: 1.5;
}

.upstream-select-grid {
  display: grid;
  grid-template-columns: 1fr 1.35fr;
  gap: 10px;
}

.margin-box {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  background: linear-gradient(135deg, #fffdf9, #fdf3e3);
  border: 1px solid var(--admin-accent-border);
  border-radius: 12px;
  padding: 12px 14px;
}

.margin-k {
  font-size: 11px;
  color: #78716c;
}

.margin-v {
  font-size: 16px;
  font-weight: 800;
  margin-top: 2px;
  color: var(--admin-text-primary);
}

.margin-v.is-ok {
  color: #15803d;
}

.margin-v.is-accent {
  color: var(--admin-accent);
}

.margin-v.is-danger {
  color: #dc2626;
}

/* 发货方式二选一卡片 */
.fulfill-radio-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.fulfill-choice-card {
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  background: var(--admin-bg-subtle);
  padding: 12px 13px;
  text-align: left;
  cursor: pointer;
  transition: all 0.15s ease;
}

.fulfill-choice-card:hover {
  border-color: var(--admin-border-strong);
}

.fulfill-choice-card.is-selected {
  background: #fffdf9;
  border-color: var(--admin-accent);
  box-shadow: 0 0 0 1px var(--admin-accent), 0 3px 10px rgba(198, 125, 36, 0.1);
}

.choice-head {
  display: flex;
  align-items: center;
  gap: 7px;
}

.choice-icon {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  background: var(--admin-accent-soft);
  color: var(--admin-accent-dark);
  font-size: 13px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.choice-title {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--admin-text-primary);
  flex: 1;
}

.choice-radio {
  width: 16px;
  height: 16px;
  border-radius: 50%;
  border: 2px solid var(--admin-border-strong);
  position: relative;
}

.fulfill-choice-card.is-selected .choice-radio {
  border-color: var(--admin-accent);
}

.fulfill-choice-card.is-selected .choice-radio::after {
  content: '';
  position: absolute;
  inset: 2px;
  border-radius: 50%;
  background: var(--admin-accent);
}

.choice-desc {
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--admin-text-muted);
  line-height: 1.4;
}

.fulfill-detail-panel {
  border: 1px solid var(--admin-border);
  border-radius: 12px;
  padding: 14px;
  background: #fffdf9;
  display: flex;
  flex-direction: column;
  gap: 11px;
}

.pool-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 11px;
  background: var(--admin-bg-subtle);
  border: 1px solid var(--admin-border);
  border-radius: 8px;
  font-size: 12px;
}

.pool-strip-left {
  display: flex;
  align-items: center;
  gap: 7px;
  color: var(--admin-text-secondary);
}

.hybrid-switch-card {
  background: #ffffff;
  border: 1px solid var(--admin-border);
  border-radius: 10px;
  padding: 11px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.hybrid-switch-card.is-hybrid-on {
  border-color: #bbf7d0;
}

.hybrid-switch-title-wrap {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.mode-chip {
  font-size: 11px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: 5px;
  white-space: nowrap;
}

.mode-chip.is-local {
  background: var(--admin-bg-subtle);
  color: var(--admin-text-secondary);
  border: 1px solid var(--admin-border);
}

.mode-chip.is-hybrid {
  background: #ecfdf5;
  color: #15803d;
  border: 1px solid #bbf7d0;
}

.upstream-expand-box {
  padding-top: 10px;
  border-top: 1px dashed var(--admin-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.hybrid-flow-note {
  background: #ecfdf5;
  border: 1px solid #bbf7d0;
  color: #166534;
  border-radius: 8px;
  padding: 8px 10px;
  font-size: 12px;
  line-height: 1.45;
  display: flex;
  align-items: flex-start;
  gap: 6px;
}

.backorder-switch-box.is-locked {
  background: #f8f5f0;
  border-color: #ebe4d8;
}

.backorder-switch-box.is-locked .backorder-switch-title {
  color: #78716c;
  font-weight: 600;
  font-size: 12px;
}

.auto-pool-tip {
  background: var(--admin-accent-soft);
  border: 1px solid var(--admin-accent-border);
  color: var(--admin-accent-dark);
  border-radius: 8px;
  padding: 9px 12px;
  font-size: 12px;
  line-height: 1.45;
}

.backorder-switch-box {
  width: 100%;
  background: #ffffff;
  border: 1px solid var(--admin-border);
  border-radius: 9px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.backorder-switch-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.backorder-switch-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--admin-text-primary);
}

.backorder-switch-hint {
  font-size: 12px;
  color: var(--admin-text-muted);
  line-height: 1.5;
}

.buyer-fields-editor {
  background: var(--admin-bg-subtle);
  border: 1px dashed var(--admin-border-strong);
  border-radius: 10px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.buyer-fields-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.buyer-fields-title {
  font-size: 12px;
  font-weight: 700;
  color: var(--admin-text-primary);
}

.encrypt-badge {
  font-size: 11px;
  font-weight: 600;
  color: var(--admin-accent-dark);
}

.quick-field-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.quick-chip {
  height: 26px;
  padding: 0 9px;
  border-radius: 6px;
  border: 1px solid var(--admin-border);
  background: #ffffff;
  color: var(--admin-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.quick-chip:hover {
  border-color: var(--admin-accent);
  color: var(--admin-accent-dark);
}

.quick-chip.is-secret {
  background: var(--admin-accent-soft);
  border-color: var(--admin-accent-border);
  color: var(--admin-accent-dark);
}

.buyer-field-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.buyer-field-row {
  background: #ffffff;
  border: 1px solid var(--admin-border);
  border-radius: 8px;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.buyer-field-inputs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.buyer-field-options {
  display: flex;
  align-items: center;
  gap: 8px;
}

.payment-check-group {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.drawer-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.drawer-footer-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

@media (max-width: 900px) {
  .metrics-grid {
    grid-template-columns: 1fr;
  }

  .grid-2,
  .fulfill-radio-grid {
    grid-template-columns: 1fr;
  }
}
</style>
