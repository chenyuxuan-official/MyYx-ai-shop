package cn.mayouye.shop.common;

import java.util.List;

/**
 * 标准分页响应（对齐《API 接口设计稿 v0.3》第 2.2 节）。
 */
public record PageData<T>(
        List<T> records,
        int page,
        int pageSize,
        long total,
        int pages) {

    public static <T> PageData<T> of(List<T> records, int page, int pageSize, long total) {
        int safePageSize = Math.max(pageSize, 1);
        int pages = (int) ((total + safePageSize - 1) / safePageSize);
        return new PageData<>(records, page, safePageSize, total, pages);
    }
}
