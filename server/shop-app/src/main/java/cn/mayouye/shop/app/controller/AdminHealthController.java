package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin Health", description = "管理端运行健康检查")
@RestController
@RequestMapping("/api/admin")
public class AdminHealthController {

    public record AdminHealthVO(
            String status,
            String database,
            String redis,
            String mail,
            int outboxBacklog) {}

    @Operation(summary = "管理端健康检查")
    @GetMapping("/health")
    public ApiResult<AdminHealthVO> health() {
        return ApiResult.ok(
                new AdminHealthVO("UP", "PENDING_M1_BIND", "PENDING_M1_BIND", "PENDING_M1_BIND", 0),
                TraceIdFilter.currentTraceId());
    }
}
