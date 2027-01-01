import type {
  AdminCategoryVO,
  AdminHealthVO,
  AdminOrderDetailVO,
  AdminProfileVO,
  AdminRefundVO,
  AdminSiteConfigVO,
  BrandBody,
  BrandVO,
  CancelOrderBody,
  CardStatusSyncRequest,
  CategoryBody,
  CategoryDeleteResultVO,
  CompleteManualBody,
  ConfirmPaymentBody,
  ConfirmPaymentResultVO,
  ConfirmRefundBody,
  CreateRefundBody,
  DashboardSummaryVO,
  ExportRequest,
  FailManualBody,
  FulfillmentMethodBody,
  FulfillmentMethodVO,
  GatewayConfigBody,
  ImportCodesBody,
  InvalidateCodeBody,
  LoginBody,
  LoginResponseVO,
  LogoutAllVO,
  ManualQrConfigBody,
  ManualRescueCodeBody,
  ManualSecretRevealVO,
  ManualWorkOrderVO,
  PageDataAdminOrderSummaryVO,
  PageDataAdminPaymentRecordVO,
  PageDataAdminRefundVO,
  PageDataAuditLogVO,
  PageDataInventoryLogVO,
  PageDataManualWorkOrderVO,
  PageDataOutboxTaskVO,
  PageDataVoucherCodeItemVO,
  PaymentMethodAdminVO,
  PaymentMethodUpdateBody,
  PaymentSyncResultVO,
  ReasonBody,
  RecycleRequest,
  ResendEmailVO,
  SpecBody,
  SpecDeleteResultVO,
  SpecDetailVO,
  SpecFulfillmentBindBody,
  SpecPaymentBindBody,
  SpecSummaryVO,
  TodoCenterVO,
  TotpCodeBody,
  TotpDisableBody,
  TotpEnableResult,
  TotpResetBody,
  TotpSetup,
  TotpSetupBody,
  TotpStatus,
  TotpVerifyBody,
  UpdateSiteConfigBody,
  UploadedFileVO,
  UpstreamCardRecycleResultVO,
  UpstreamCardRevealVO,
  UpstreamCardSyncStatusResultVO,
  UpstreamCardVaultPageVO,
  UpstreamChannelBody,
  UpstreamChannelDashboardVO,
  UpstreamChannelVO,
  UpstreamPingResultVO,
  UpstreamRetryResultVO,
  UpstreamSkuVO,
  UpstreamSyncResultVO,
  VoucherImportResultVO,
  VoucherPoolBody,
  VoucherPoolVO,
  VoucherRevealVO,
} from '@shop/api-types';
import { ApiError, apiRequest } from './client';

// ==================== Auth ====================
export function loginAdmin(body: LoginBody): Promise<LoginResponseVO> {
  return apiRequest<LoginResponseVO>('/api/admin/auth/login', {
    method: 'POST',
    body,
    skipAuthRedirect: true,
  });
}

export function verifyAdminTotp(body: TotpVerifyBody): Promise<AdminProfileVO> {
  return apiRequest<AdminProfileVO>('/api/admin/auth/totp/verify', {
    method: 'POST',
    body,
    skipAuthRedirect: true,
  });
}

export function getAdminTotpStatus(): Promise<TotpStatus> {
  return apiRequest<TotpStatus>('/api/admin/auth/totp/status');
}

export function setupAdminTotp(body: TotpSetupBody): Promise<TotpSetup> {
  return apiRequest<TotpSetup>('/api/admin/auth/totp/setup', {
    method: 'POST',
    body,
  });
}

export function resetAdminTotp(body: TotpResetBody): Promise<TotpSetup> {
  return apiRequest<TotpSetup>('/api/admin/auth/totp/reset', {
    method: 'POST',
    body,
  });
}

export function enableAdminTotp(body: TotpCodeBody): Promise<TotpEnableResult> {
  return apiRequest<TotpEnableResult>('/api/admin/auth/totp/enable', {
    method: 'POST',
    body,
  });
}

export function disableAdminTotp(body: TotpDisableBody): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>('/api/admin/auth/totp/disable', {
    method: 'POST',
    body,
  });
}

export function resetAdminRecoveryCodes(body: TotpResetBody): Promise<string[]> {
  return apiRequest<string[]>('/api/admin/auth/totp/recovery-codes/reset', {
    method: 'POST',
    body,
  });
}

export function getAdminMe(skipAuthRedirect = false): Promise<AdminProfileVO> {
  return apiRequest<AdminProfileVO>('/api/admin/auth/me', {
    skipAuthRedirect,
  });
}

export function logoutAdmin(): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>('/api/admin/auth/logout', {
    method: 'POST',
    skipAuthRedirect: true,
  });
}

export function logoutAllAdmin(): Promise<LogoutAllVO> {
  return apiRequest<LogoutAllVO>('/api/admin/auth/logout-all', {
    method: 'POST',
    skipAuthRedirect: true,
  });
}

// ==================== Dashboard & Health ====================
export function getDashboardSummary(): Promise<DashboardSummaryVO> {
  return apiRequest<DashboardSummaryVO>('/api/admin/dashboard/summary');
}

export function getAdminHealth(): Promise<AdminHealthVO> {
  return apiRequest<AdminHealthVO>('/api/admin/health');
}

export function getOrderTodos(query?: {
  attentionReason?: string;
  page?: number;
  pageSize?: number;
}): Promise<TodoCenterVO> {
  return apiRequest<TodoCenterVO>('/api/admin/orders/todos', { query });
}

// ==================== Orders ====================
export function listOrders(query?: {
  orderNo?: string;
  email?: string;
  orderStatus?: string;
  paymentStatus?: string;
  fulfillmentStatus?: string;
  fulfillmentType?: string;
  needsAttention?: boolean;
  attentionReason?: string;
  from?: string;
  to?: string;
  page?: number;
  pageSize?: number;
}): Promise<PageDataAdminOrderSummaryVO> {
  return apiRequest<PageDataAdminOrderSummaryVO>('/api/admin/orders', { query });
}

export function getOrderDetail(orderNo: string): Promise<AdminOrderDetailVO> {
  return apiRequest<AdminOrderDetailVO>(`/api/admin/orders/${encodeURIComponent(orderNo)}`);
}

export function retryUpstreamOrder(orderNo: string): Promise<UpstreamRetryResultVO> {
  return apiRequest<UpstreamRetryResultVO>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/upstream-retry`,
    { method: 'POST' },
  );
}

export function manualRescueOrderCode(
  orderNo: string,
  body: ManualRescueCodeBody,
): Promise<AdminOrderDetailVO> {
  return apiRequest<AdminOrderDetailVO>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/manual-rescue-code`,
    { method: 'POST', body },
  );
}

export function confirmOrderPayment(
  orderNo: string,
  body: ConfirmPaymentBody,
  idempotencyKey: string,
): Promise<ConfirmPaymentResultVO> {
  return apiRequest<ConfirmPaymentResultVO>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/confirm-payment`,
    {
      method: 'POST',
      body,
      headers: { 'Idempotency-Key': idempotencyKey },
    },
  );
}

export function rejectOrderProof(orderNo: string, body: ReasonBody): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/reject-proof`,
    {
      method: 'POST',
      body,
    },
  );
}

export function resendOrderEmail(orderNo: string): Promise<ResendEmailVO> {
  return apiRequest<ResendEmailVO>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/resend-email`,
    {
      method: 'POST',
    },
  );
}

export function retryOrderFulfillment(orderNo: string): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/retry-fulfillment`,
    {
      method: 'POST',
    },
  );
}

export function cancelOrder(orderNo: string, body: CancelOrderBody): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/cancel`,
    {
      method: 'POST',
      body,
    },
  );
}

export function createOrderRefund(
  orderNo: string,
  body: CreateRefundBody,
  idempotencyKey: string,
): Promise<AdminRefundVO> {
  return apiRequest<AdminRefundVO>(
    `/api/admin/orders/${encodeURIComponent(orderNo)}/refund`,
    {
      method: 'POST',
      body,
      headers: { 'Idempotency-Key': idempotencyKey },
    },
  );
}

// ==================== Manual Work Orders ====================
export function listManualWorkOrders(query?: {
  status?: string;
  page?: number;
  pageSize?: number;
}): Promise<PageDataManualWorkOrderVO> {
  return apiRequest<PageDataManualWorkOrderVO>('/api/admin/manual-work-orders', { query });
}

export function getManualWorkOrder(id: string): Promise<ManualWorkOrderVO> {
  return apiRequest<ManualWorkOrderVO>(`/api/admin/manual-work-orders/${encodeURIComponent(id)}`);
}

export function revealManualSecret(id: string): Promise<ManualSecretRevealVO> {
  return apiRequest<ManualSecretRevealVO>(
    `/api/admin/manual-work-orders/${encodeURIComponent(id)}/reveal-secret`,
    { method: 'POST' },
  );
}

export function startManualWorkOrder(id: string): Promise<ManualWorkOrderVO> {
  return apiRequest<ManualWorkOrderVO>(
    `/api/admin/manual-work-orders/${encodeURIComponent(id)}/start`,
    { method: 'POST' },
  );
}

export function completeManualWorkOrder(
  id: string,
  body: CompleteManualBody,
): Promise<ManualWorkOrderVO> {
  return apiRequest<ManualWorkOrderVO>(
    `/api/admin/manual-work-orders/${encodeURIComponent(id)}/complete`,
    { method: 'POST', body },
  );
}

export function failManualWorkOrder(id: string, body: FailManualBody): Promise<ManualWorkOrderVO> {
  return apiRequest<ManualWorkOrderVO>(
    `/api/admin/manual-work-orders/${encodeURIComponent(id)}/fail`,
    { method: 'POST', body },
  );
}

export function wipeManualSecret(id: string): Promise<ManualWorkOrderVO> {
  return apiRequest<ManualWorkOrderVO>(
    `/api/admin/manual-work-orders/${encodeURIComponent(id)}/wipe-secret`,
    { method: 'POST' },
  );
}

// ==================== Vouchers ====================
export function listVoucherPools(includeArchived?: boolean): Promise<VoucherPoolVO[]> {
  return apiRequest<VoucherPoolVO[]>('/api/admin/voucher-pools', {
    query: { includeArchived },
  });
}

export function createVoucherPool(body: VoucherPoolBody): Promise<VoucherPoolVO> {
  return apiRequest<VoucherPoolVO>('/api/admin/voucher-pools', {
    method: 'POST',
    body,
  });
}

export function updateVoucherPool(id: string, body: VoucherPoolBody): Promise<VoucherPoolVO> {
  return apiRequest<VoucherPoolVO>(`/api/admin/voucher-pools/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body,
  });
}

export function importVoucherCodes(
  poolId: string,
  body: ImportCodesBody,
): Promise<VoucherImportResultVO> {
  return apiRequest<VoucherImportResultVO>(
    `/api/admin/voucher-pools/${encodeURIComponent(poolId)}/codes/import`,
    { method: 'POST', body },
  );
}

export function listVoucherCodes(
  poolId: string,
  query?: { status?: string; page?: number; pageSize?: number },
): Promise<PageDataVoucherCodeItemVO> {
  return apiRequest<PageDataVoucherCodeItemVO>(
    `/api/admin/voucher-pools/${encodeURIComponent(poolId)}/codes`,
    { query },
  );
}

export function revealVoucherCode(codeId: string): Promise<VoucherRevealVO> {
  return apiRequest<VoucherRevealVO>(
    `/api/admin/voucher-codes/${encodeURIComponent(codeId)}/reveal`,
    { method: 'POST' },
  );
}

export function invalidateVoucherCode(
  codeId: string,
  body: InvalidateCodeBody,
): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>(
    `/api/admin/voucher-codes/${encodeURIComponent(codeId)}/invalidate`,
    { method: 'POST', body },
  );
}

export function listInventoryLogs(query?: {
  poolId?: string;
  page?: number;
  pageSize?: number;
}): Promise<PageDataInventoryLogVO> {
  return apiRequest<PageDataInventoryLogVO>('/api/admin/inventory/logs', { query });
}

// ==================== Catalog ====================
export function listCategories(): Promise<AdminCategoryVO[]> {
  return apiRequest<AdminCategoryVO[]>('/api/admin/categories');
}

export function createCategory(body: CategoryBody): Promise<AdminCategoryVO> {
  return apiRequest<AdminCategoryVO>('/api/admin/categories', { method: 'POST', body });
}

export function updateCategory(id: string, body: CategoryBody): Promise<AdminCategoryVO> {
  return apiRequest<AdminCategoryVO>(`/api/admin/categories/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body,
  });
}

export function deleteCategory(id: string): Promise<CategoryDeleteResultVO> {
  return apiRequest<CategoryDeleteResultVO>(`/api/admin/categories/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  });
}

export function listBrands(categoryId?: string): Promise<BrandVO[]> {
  return apiRequest<BrandVO[]>('/api/admin/brands', { query: { categoryId } });
}

export function createBrand(body: BrandBody): Promise<BrandVO> {
  return apiRequest<BrandVO>('/api/admin/brands', { method: 'POST', body });
}

export function updateBrand(id: string, body: BrandBody): Promise<BrandVO> {
  return apiRequest<BrandVO>(`/api/admin/brands/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body,
  });
}

export function deleteBrand(id: string): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>(`/api/admin/brands/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  });
}

export function listSpecs(
  brandId?: string,
  includeArchived?: boolean,
): Promise<SpecSummaryVO[]> {
  return apiRequest<SpecSummaryVO[]>('/api/admin/specs', {
    query: { brandId, includeArchived },
  });
}

export function deleteSpec(id: string): Promise<SpecDeleteResultVO> {
  return apiRequest<SpecDeleteResultVO>(`/api/admin/specs/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  });
}

export function getSpecDetail(id: string): Promise<SpecDetailVO> {
  return apiRequest<SpecDetailVO>(`/api/admin/specs/${encodeURIComponent(id)}`);
}

export function createSpec(body: SpecBody): Promise<SpecDetailVO> {
  return apiRequest<SpecDetailVO>('/api/admin/specs', { method: 'POST', body });
}

export function updateSpec(id: string, body: SpecBody): Promise<SpecDetailVO> {
  return apiRequest<SpecDetailVO>(`/api/admin/specs/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body,
  });
}

export function publishSpec(id: string): Promise<SpecDetailVO> {
  return apiRequest<SpecDetailVO>(`/api/admin/specs/${encodeURIComponent(id)}/publish`, {
    method: 'POST',
  });
}

export function offlineSpec(id: string): Promise<SpecDetailVO> {
  return apiRequest<SpecDetailVO>(`/api/admin/specs/${encodeURIComponent(id)}/offline`, {
    method: 'POST',
  });
}

export function bindSpecFulfillmentMethods(
  id: string,
  body: SpecFulfillmentBindBody,
): Promise<SpecDetailVO> {
  return apiRequest<SpecDetailVO>(
    `/api/admin/specs/${encodeURIComponent(id)}/fulfillment-methods`,
    { method: 'PUT', body },
  );
}

export function bindSpecPaymentMethods(
  id: string,
  body: SpecPaymentBindBody,
): Promise<SpecDetailVO> {
  return apiRequest<SpecDetailVO>(
    `/api/admin/specs/${encodeURIComponent(id)}/payment-methods`,
    { method: 'PUT', body },
  );
}

// ==================== Fulfillment Methods ====================
export function listFulfillmentMethods(): Promise<FulfillmentMethodVO[]> {
  return apiRequest<FulfillmentMethodVO[]>('/api/admin/fulfillment-methods');
}

export function createFulfillmentMethod(body: FulfillmentMethodBody): Promise<FulfillmentMethodVO> {
  return apiRequest<FulfillmentMethodVO>('/api/admin/fulfillment-methods', {
    method: 'POST',
    body,
  });
}

export function updateFulfillmentMethod(
  id: string,
  body: FulfillmentMethodBody,
): Promise<FulfillmentMethodVO> {
  return apiRequest<FulfillmentMethodVO>(`/api/admin/fulfillment-methods/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body,
  });
}

// ==================== Payments & Refunds ====================
export function listPaymentMethods(): Promise<PaymentMethodAdminVO[]> {
  return apiRequest<PaymentMethodAdminVO[]>('/api/admin/payment-methods');
}

export function updatePaymentMethod(
  id: string,
  body: PaymentMethodUpdateBody,
): Promise<PaymentMethodAdminVO> {
  return apiRequest<PaymentMethodAdminVO>(`/api/admin/payment-methods/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body,
  });
}

export function updateGatewayConfig(
  id: string,
  body: GatewayConfigBody,
): Promise<PaymentMethodAdminVO> {
  return apiRequest<PaymentMethodAdminVO>(
    `/api/admin/payment-methods/${encodeURIComponent(id)}/gateway-config`,
    { method: 'PUT', body },
  );
}

export function updateManualQrConfig(
  id: string,
  body: ManualQrConfigBody,
): Promise<PaymentMethodAdminVO> {
  return apiRequest<PaymentMethodAdminVO>(
    `/api/admin/payment-methods/${encodeURIComponent(id)}/manual-qr-config`,
    { method: 'PUT', body },
  );
}

export function listPaymentRecords(query?: {
  orderNo?: string;
  paymentNo?: string;
  status?: string;
  page?: number;
  pageSize?: number;
}): Promise<PageDataAdminPaymentRecordVO> {
  return apiRequest<PageDataAdminPaymentRecordVO>('/api/admin/payment-records', { query });
}

export function syncPayment(paymentNo: string): Promise<PaymentSyncResultVO> {
  return apiRequest<PaymentSyncResultVO>(
    `/api/admin/payments/${encodeURIComponent(paymentNo)}/sync`,
    { method: 'POST' },
  );
}

export function listRefunds(query?: {
  orderNo?: string;
  status?: string;
  page?: number;
  pageSize?: number;
}): Promise<PageDataAdminRefundVO> {
  return apiRequest<PageDataAdminRefundVO>('/api/admin/refunds', { query });
}

export function confirmRefund(id: string, body?: ConfirmRefundBody): Promise<AdminRefundVO> {
  return apiRequest<AdminRefundVO>(`/api/admin/refunds/${encodeURIComponent(id)}/confirm`, {
    method: 'POST',
    body: body ?? {},
  });
}

// ==================== Files, Site Config & Ops ====================
export function uploadAdminFile(
  file: File,
  bizType = 'MANUAL_QR',
  visibility = 'PUBLIC',
): Promise<UploadedFileVO> {
  const formData = new FormData();
  formData.append('file', file);
  return apiRequest<UploadedFileVO>('/api/admin/files/upload', {
    method: 'POST',
    query: { bizType, visibility },
    body: formData,
  });
}

export function getAdminPrivateFileUrl(fileKey?: string): string {
  if (!fileKey) return '';
  return `/api/admin/files/${encodeURIComponent(fileKey)}`;
}

export function getSiteConfig(): Promise<AdminSiteConfigVO> {
  return apiRequest<AdminSiteConfigVO>('/api/admin/site-config');
}

export function updateSiteConfig(body: UpdateSiteConfigBody): Promise<AdminSiteConfigVO> {
  return apiRequest<AdminSiteConfigVO>('/api/admin/site-config', {
    method: 'PUT',
    body,
  });
}

// ==================== Upstream Channels ====================
export function getUpstreamChannelDashboard(): Promise<UpstreamChannelDashboardVO> {
  return apiRequest<UpstreamChannelDashboardVO>('/api/admin/upstream-channels');
}

export function createUpstreamChannel(body: UpstreamChannelBody): Promise<UpstreamChannelVO> {
  return apiRequest<UpstreamChannelVO>('/api/admin/upstream-channels', {
    method: 'POST',
    body,
  });
}

export function updateUpstreamChannel(
  id: string,
  body: UpstreamChannelBody,
): Promise<UpstreamChannelVO> {
  return apiRequest<UpstreamChannelVO>(`/api/admin/upstream-channels/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body,
  });
}

export function deleteUpstreamChannel(id: string): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>(
    `/api/admin/upstream-channels/${encodeURIComponent(id)}`,
    { method: 'DELETE' },
  );
}

export function pingUpstreamChannel(id: string): Promise<UpstreamPingResultVO> {
  return apiRequest<UpstreamPingResultVO>(
    `/api/admin/upstream-channels/${encodeURIComponent(id)}/ping`,
    { method: 'POST' },
  );
}

export function syncUpstreamChannelSkus(id: string): Promise<UpstreamSyncResultVO> {
  return apiRequest<UpstreamSyncResultVO>(
    `/api/admin/upstream-channels/${encodeURIComponent(id)}/sync-skus`,
    { method: 'POST' },
  );
}

export function listUpstreamChannelSkus(
  id: string,
  query?: { keyword?: string; availableOnly?: boolean },
): Promise<UpstreamSkuVO[]> {
  return apiRequest<UpstreamSkuVO[]>(
    `/api/admin/upstream-channels/${encodeURIComponent(id)}/skus`,
    { query },
  );
}

// ==================== Upstream Card Vault ====================
export function listUpstreamCards(params?: {
  channelId?: string;
  deliveryCategory?: string;
  redeemStage?: string;
  recyclableOnly?: boolean;
  keyword?: string;
  from?: string;
  to?: string;
  page?: number;
  pageSize?: number;
}): Promise<UpstreamCardVaultPageVO> {
  return apiRequest<UpstreamCardVaultPageVO>('/api/admin/upstream-cards', {
    query: params,
  });
}

export function revealUpstreamCard(id: string): Promise<UpstreamCardRevealVO> {
  return apiRequest<UpstreamCardRevealVO>(
    `/api/admin/upstream-cards/${encodeURIComponent(id)}/reveal`,
    { method: 'POST' },
  );
}

export function syncUpstreamCardStatus(
  body?: CardStatusSyncRequest,
): Promise<UpstreamCardSyncStatusResultVO> {
  return apiRequest<UpstreamCardSyncStatusResultVO>('/api/admin/upstream-cards/sync-status', {
    method: 'POST',
    body: body ?? {},
  });
}

export function recycleUpstreamCard(
  id: string,
  body: RecycleRequest,
): Promise<UpstreamCardRecycleResultVO> {
  return apiRequest<UpstreamCardRecycleResultVO>(
    `/api/admin/upstream-cards/${encodeURIComponent(id)}/recycle`,
    { method: 'POST', body },
  );
}

export async function exportUpstreamCardsCsv(body: ExportRequest): Promise<string> {
  let response: Response;
  try {
    response = await fetch('/api/admin/upstream-cards/export', {
      method: 'POST',
      credentials: 'include',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/csv, application/json',
      },
      body: JSON.stringify(body),
    });
  } catch {
    throw new ApiError('无法连接到后端服务，请检查网络或服务状态', -1, 0);
  }

  if (!response.ok) {
    let message = `导出失败（HTTP ${response.status}）`;
    let bizCode = response.status;
    let traceId: string | undefined;
    try {
      const errJson = (await response.json()) as {
        code?: number;
        message?: string;
        traceId?: string;
      };
      if (errJson?.message) message = errJson.message;
      if (typeof errJson?.code === 'number') bizCode = errJson.code;
      traceId = errJson?.traceId;
    } catch {
      // keep default HTTP status message
    }
    throw new ApiError(message, bizCode, response.status, traceId);
  }

  const blob = await response.blob();
  const disposition = response.headers.get('Content-Disposition') ?? '';
  let filename = `upstream-cards-${new Date().toISOString().slice(0, 10)}.csv`;
  const utf8Match = disposition.match(/filename\*=UTF-8''([^;]+)/i);
  const plainMatch = disposition.match(/filename="?([^";]+)"?/i);
  if (utf8Match?.[1]) {
    try {
      filename = decodeURIComponent(utf8Match[1]);
    } catch {
      filename = utf8Match[1];
    }
  } else if (plainMatch?.[1]) {
    filename = plainMatch[1];
  }

  const objectUrl = URL.createObjectURL(blob);
  try {
    const link = document.createElement('a');
    link.href = objectUrl;
    link.download = filename;
    link.style.display = 'none';
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
  } finally {
    URL.revokeObjectURL(objectUrl);
  }
  return filename;
}

export function listOutboxTasks(query?: {
  status?: string;
  page?: number;
  pageSize?: number;
}): Promise<PageDataOutboxTaskVO> {
  return apiRequest<PageDataOutboxTaskVO>('/api/admin/outbox-tasks', { query });
}

export function retryOutboxTask(id: string): Promise<Record<string, never>> {
  return apiRequest<Record<string, never>>(
    `/api/admin/outbox-tasks/${encodeURIComponent(id)}/retry`,
    { method: 'POST' },
  );
}

export function listAuditLogs(query?: {
  action?: string;
  targetType?: string;
  page?: number;
  pageSize?: number;
}): Promise<PageDataAuditLogVO> {
  return apiRequest<PageDataAuditLogVO>('/api/admin/audit-logs', { query });
}
