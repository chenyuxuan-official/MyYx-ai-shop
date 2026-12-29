package cn.mayouye.shop.core.catalog;

import java.util.List;

public record ProductBrandVO(
        String id,
        String categoryId,
        String name,
        String subtitle,
        String description,
        String logoUrl,
        String coverUrl,
        boolean featured,
        String minPrice,
        String currency,
        List<ProductSpecSummaryVO> specs) {

    public record ProductSpecSummaryVO(
            String id,
            String name,
            String description,
            String intro,
            String price,
            String stockStatus,
            String status,
            String demoVideoUrl,
            List<String> fulfillmentTypes) {}
}
