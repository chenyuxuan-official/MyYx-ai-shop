import type { components, operations, paths, webhooks } from './src/schema';

export type { components, operations, paths, webhooks };

export type Schemas = components['schemas'];
export type SiteConfigVO = Schemas['SiteConfigVO'];
export type SupportContactVO = Schemas['SupportContactVO'];
export type ProductBrandVO = Schemas['ProductBrandVO'];
export type ProductSpecSummaryVO = Schemas['ProductSpecSummaryVO'];
export type CategoryVO = Schemas['CategoryVO'];
export type AdminHealthVO = Schemas['AdminHealthVO'];
export type ApiResultSiteConfigVO = Schemas['ApiResultSiteConfigVO'];
export type ApiResultListProductBrandVO = Schemas['ApiResultListProductBrandVO'];
export type ApiResultListCategoryVO = Schemas['ApiResultListCategoryVO'];
export type ApiResultAdminHealthVO = Schemas['ApiResultAdminHealthVO'];
