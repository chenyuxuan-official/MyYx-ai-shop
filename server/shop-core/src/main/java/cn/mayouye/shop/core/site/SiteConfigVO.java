package cn.mayouye.shop.core.site;

import java.util.List;

/**
 * 前台站点配置 VO（严格对齐《API 接口设计稿 v0.3》第 5.1 节 GAP-03）。
 */
public record SiteConfigVO(
        String siteName,
        String announcement,
        SupportContactVO supportContact,
        List<String> upcomingBrands) {

    public record SupportContactVO(
            String tg,
            String wechat,
            String email,
            String hours) {}
}
