import type { components, operations, paths, webhooks } from './src/schema';

export type { components, operations, paths, webhooks };

export type Schemas = components['schemas'];

// ==================== Public / Storefront ====================
export type SiteConfigVO = Schemas['SiteConfigVO'];
export type SupportContactVO = Schemas['SupportContactVO'];
export type ProductBrandVO = Schemas['ProductBrandVO'];
export type ProductSpecSummaryVO = Schemas['ProductSpecSummaryVO'];
export type CategoryVO = Schemas['CategoryVO'];
export type SpecOptionsVO = Schemas['SpecOptionsVO'];
export type FulfillmentOptionVO = Schemas['FulfillmentOptionVO'];
export type PaymentOptionVO = Schemas['PaymentOptionVO'];
export type RequiredFieldVO = Schemas['RequiredFieldVO'];
export type OrderCreateBody = Schemas['CreateBody'];
export type OrderCreateResponse = Schemas['CreateResponse'];
export type OrderPaymentVO = Schemas['Payment'];
export type OrderDetailVO = Schemas['Detail'];
export type OrderPaymentDetailVO = Schemas['OrderPaymentDetailVO'];
export type LatestProofVO = Schemas['LatestProofVO'];
export type DeliveryGuideVO = Schemas['DeliveryGuideVO'];
export type OrderPaymentStatusVO = Schemas['Status'];
export type OrderRevealVO = Schemas['Reveal'];
export type OrderSummaryVO = Schemas['Summary'];
export type OrderRecoveryBody = Schemas['RecoveryBody'];
export type OrderVerifyBody = Schemas['VerifyBody'];
export type MockCompleteBody = Schemas['MockCompleteBody'];
export type MockCompleteVO = Schemas['MockCompleteVO'];

// ==================== Admin (M2) ====================
export type AdminHealthVO = Schemas['AdminHealthVO'];
export type AdminProfileVO = Schemas['AdminProfileVO'];
export type LoginBody = Schemas['LoginBody'];
export type LoginResponseVO = Schemas['LoginResponseVO'];
export type TotpVerifyBody = Schemas['TotpVerifyBody'];
export type LogoutAllVO = Schemas['LogoutAllVO'];

export type AdminCategoryVO = Schemas['AdminCategoryVO'];
export type CategoryBody = Schemas['CategoryBody'];
export type BrandVO = Schemas['BrandVO'];
export type BrandBody = Schemas['BrandBody'];
export type SpecSummaryVO = Schemas['SpecSummaryVO'];
export type SpecDetailVO = Schemas['SpecDetailVO'];
export type SpecBody = Schemas['SpecBody'];
export type FulfillmentMethodVO = Schemas['FulfillmentMethodVO'];
export type FulfillmentMethodBody = Schemas['FulfillmentMethodBody'];
export type SpecFulfillmentBindingVO = Schemas['SpecFulfillmentBindingVO'];
export type SpecFulfillmentBindItem = Schemas['SpecFulfillmentBindItem'];
export type SpecFulfillmentBindBody = Schemas['SpecFulfillmentBindBody'];
export type SpecPaymentBindBody = Schemas['SpecPaymentBindBody'];

export type VoucherPoolVO = Schemas['VoucherPoolVO'];
export type VoucherPoolBody = Schemas['VoucherPoolBody'];
export type ImportCodesBody = Schemas['ImportCodesBody'];
export type VoucherImportResultVO = Schemas['VoucherImportResultVO'];
export type VoucherCodeItemVO = Schemas['VoucherCodeItemVO'];
export type VoucherRevealVO = Schemas['VoucherRevealVO'];
export type InvalidateCodeBody = Schemas['InvalidateCodeBody'];
export type InventoryLogVO = Schemas['InventoryLogVO'];

export type AdminOrderSummaryVO = Schemas['AdminOrderSummaryVO'];
export type TodoCenterVO = Schemas['TodoCenterVO'];
export type AdminOrderDetailVO = Schemas['AdminOrderDetailVO'];
export type OrderPaymentItemVO = Schemas['OrderPaymentItemVO'];
export type OrderProofItemVO = Schemas['OrderProofItemVO'];
export type OrderNotificationItemVO = Schemas['OrderNotificationItemVO'];
export type OrderStatusLogItemVO = Schemas['OrderStatusLogItemVO'];
export type OrderRefundItemVO = Schemas['OrderRefundItemVO'];
export type ConfirmPaymentBody = Schemas['ConfirmPaymentBody'];
export type ConfirmPaymentResultVO = Schemas['ConfirmPaymentResultVO'];
export type ReasonBody = Schemas['ReasonBody'];
export type CancelOrderBody = Schemas['CancelOrderBody'];
export type ResendEmailVO = Schemas['ResendEmailVO'];

export type ManualWorkOrderVO = Schemas['ManualWorkOrderVO'];
export type ManualSecretRevealVO = Schemas['ManualSecretRevealVO'];
export type CompleteManualBody = Schemas['CompleteManualBody'];
export type FailManualBody = Schemas['FailManualBody'];

export type PaymentMethodAdminVO = Schemas['PaymentMethodAdminVO'];
export type PaymentMethodUpdateBody = Schemas['PaymentMethodUpdateBody'];
export type GatewayConfigBody = Schemas['GatewayConfigBody'];
export type ManualQrConfigBody = Schemas['ManualQrConfigBody'];
export type AdminPaymentRecordVO = Schemas['AdminPaymentRecordVO'];
export type CallbackLogItemVO = Schemas['CallbackLogItemVO'];
export type PaymentSyncResultVO = Schemas['PaymentSyncResultVO'];
export type AdminRefundVO = Schemas['AdminRefundVO'];
export type CreateRefundBody = Schemas['CreateRefundBody'];
export type ConfirmRefundBody = Schemas['ConfirmRefundBody'];
export type UploadedFileVO = Schemas['UploadedFileVO'];
export type UpdateSiteConfigBody = Schemas['UpdateSiteConfigBody'];
export type DashboardSummaryVO = Schemas['DashboardSummaryVO'];
export type DailyTrendVO = Schemas['DailyTrendVO'];
export type FulfillmentBreakdownVO = Schemas['FulfillmentBreakdownVO'];
export type SpecStockLevelVO = Schemas['SpecStockLevelVO'];
export type AuditLogVO = Schemas['AuditLogVO'];
export type OutboxTaskVO = Schemas['OutboxTaskVO'];

export type PageDataAdminOrderSummaryVO = Schemas['PageDataAdminOrderSummaryVO'];
export type PageDataAdminPaymentRecordVO = Schemas['PageDataAdminPaymentRecordVO'];
export type PageDataAdminRefundVO = Schemas['PageDataAdminRefundVO'];
export type PageDataAuditLogVO = Schemas['PageDataAuditLogVO'];
export type PageDataInventoryLogVO = Schemas['PageDataInventoryLogVO'];
export type PageDataManualWorkOrderVO = Schemas['PageDataManualWorkOrderVO'];
export type PageDataOutboxTaskVO = Schemas['PageDataOutboxTaskVO'];
export type PageDataVoucherCodeItemVO = Schemas['PageDataVoucherCodeItemVO'];

// ==================== Envelopes ====================
export type ApiResultVoid = Schemas['ApiResultVoid'];
export type ApiResultSiteConfigVO = Schemas['ApiResultSiteConfigVO'];
export type ApiResultProductBrandVO = Schemas['ApiResultProductBrandVO'];
export type ApiResultListProductBrandVO = Schemas['ApiResultListProductBrandVO'];
export type ApiResultListCategoryVO = Schemas['ApiResultListCategoryVO'];
export type ApiResultSpecOptionsVO = Schemas['ApiResultSpecOptionsVO'];
export type ApiResultAdminHealthVO = Schemas['ApiResultAdminHealthVO'];
export type ApiResultOrderCreateResponse = Schemas['ApiResultCreateResponse'];
export type ApiResultOrderDetailVO = Schemas['ApiResultDetail'];
export type ApiResultOrderPaymentStatusVO = Schemas['ApiResultStatus'];
export type ApiResultOrderRevealVO = Schemas['ApiResultReveal'];
export type ApiResultOrderSummaryList = Schemas['ApiResultListSummary'];
export type ApiResultMockCompleteVO = Schemas['ApiResultMockCompleteVO'];

export type ApiResultLoginResponseVO = Schemas['ApiResultLoginResponseVO'];
export type ApiResultAdminProfileVO = Schemas['ApiResultAdminProfileVO'];
export type ApiResultLogoutAllVO = Schemas['ApiResultLogoutAllVO'];
export type ApiResultListAdminCategoryVO = Schemas['ApiResultListAdminCategoryVO'];
export type ApiResultAdminCategoryVO = Schemas['ApiResultAdminCategoryVO'];
export type ApiResultListBrandVO = Schemas['ApiResultListBrandVO'];
export type ApiResultBrandVO = Schemas['ApiResultBrandVO'];
export type ApiResultListSpecSummaryVO = Schemas['ApiResultListSpecSummaryVO'];
export type ApiResultSpecDetailVO = Schemas['ApiResultSpecDetailVO'];
export type ApiResultListFulfillmentMethodVO = Schemas['ApiResultListFulfillmentMethodVO'];
export type ApiResultFulfillmentMethodVO = Schemas['ApiResultFulfillmentMethodVO'];
export type ApiResultListVoucherPoolVO = Schemas['ApiResultListVoucherPoolVO'];
export type ApiResultVoucherPoolVO = Schemas['ApiResultVoucherPoolVO'];
export type ApiResultVoucherImportResultVO = Schemas['ApiResultVoucherImportResultVO'];
export type ApiResultPageDataVoucherCodeItemVO = Schemas['ApiResultPageDataVoucherCodeItemVO'];
export type ApiResultVoucherRevealVO = Schemas['ApiResultVoucherRevealVO'];
export type ApiResultPageDataInventoryLogVO = Schemas['ApiResultPageDataInventoryLogVO'];
export type ApiResultPageDataAdminOrderSummaryVO = Schemas['ApiResultPageDataAdminOrderSummaryVO'];
export type ApiResultTodoCenterVO = Schemas['ApiResultTodoCenterVO'];
export type ApiResultAdminOrderDetailVO = Schemas['ApiResultAdminOrderDetailVO'];
export type ApiResultConfirmPaymentResultVO = Schemas['ApiResultConfirmPaymentResultVO'];
export type ApiResultResendEmailVO = Schemas['ApiResultResendEmailVO'];
export type ApiResultPageDataManualWorkOrderVO = Schemas['ApiResultPageDataManualWorkOrderVO'];
export type ApiResultManualWorkOrderVO = Schemas['ApiResultManualWorkOrderVO'];
export type ApiResultManualSecretRevealVO = Schemas['ApiResultManualSecretRevealVO'];
export type ApiResultListPaymentMethodAdminVO = Schemas['ApiResultListPaymentMethodAdminVO'];
export type ApiResultPaymentMethodAdminVO = Schemas['ApiResultPaymentMethodAdminVO'];
export type ApiResultPageDataAdminPaymentRecordVO = Schemas['ApiResultPageDataAdminPaymentRecordVO'];
export type ApiResultPaymentSyncResultVO = Schemas['ApiResultPaymentSyncResultVO'];
export type ApiResultPageDataAdminRefundVO = Schemas['ApiResultPageDataAdminRefundVO'];
export type ApiResultAdminRefundVO = Schemas['ApiResultAdminRefundVO'];
export type ApiResultUploadedFileVO = Schemas['ApiResultUploadedFileVO'];
export type ApiResultDashboardSummaryVO = Schemas['ApiResultDashboardSummaryVO'];
export type ApiResultPageDataAuditLogVO = Schemas['ApiResultPageDataAuditLogVO'];
export type ApiResultPageDataOutboxTaskVO = Schemas['ApiResultPageDataOutboxTaskVO'];
