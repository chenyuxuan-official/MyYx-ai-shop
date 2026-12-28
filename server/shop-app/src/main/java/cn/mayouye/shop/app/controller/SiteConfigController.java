package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.core.site.SiteConfigService;
import cn.mayouye.shop.core.site.SiteConfigVO;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Shop Site Config", description = "顾客端站点轻量配置（GAP-03）")
@RestController
@RequestMapping("/api/shop")
public class SiteConfigController {

    private final SiteConfigService siteConfigService;

    public SiteConfigController(SiteConfigService siteConfigService) {
        this.siteConfigService = siteConfigService;
    }

    @Operation(summary = "获取站点公开配置")
    @GetMapping("/site-config")
    public ApiResult<SiteConfigVO> getSiteConfig() {
        return ApiResult.ok(siteConfigService.getPublicSiteConfig(), TraceIdFilter.currentTraceId());
    }
}
