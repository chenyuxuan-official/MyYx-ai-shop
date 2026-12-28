package cn.mayouye.shop.core.catalog;

public record CategoryVO(
        String id,
        String name,
        String iconUrl,
        int sortOrder,
        String status) {}
