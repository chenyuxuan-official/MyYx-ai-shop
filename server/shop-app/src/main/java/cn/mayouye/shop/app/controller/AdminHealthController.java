package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Admin Health", description = "管理端运行健康检查")
@RestController
@RequestMapping("/api/admin")
public class AdminHealthController {

    private final JdbcTemplate jdbcTemplate;
    private final RedisGuardService redisGuardService;
    private final OutboxTaskMapper outboxTaskMapper;
    private final String mailProvider;

    @org.springframework.beans.factory.annotation.Autowired
    public AdminHealthController(
            JdbcTemplate jdbcTemplate,
            RedisGuardService redisGuardService,
            OutboxTaskMapper outboxTaskMapper,
            @Value("${shop.mail.provider:mock}") String mailProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisGuardService = redisGuardService;
        this.outboxTaskMapper = outboxTaskMapper;
        this.mailProvider = mailProvider;
    }

    public record AdminHealthVO(
            String status,
            String database,
            String redis,
            String mail,
            int outboxBacklog) {}

    @Operation(summary = "管理端健康检查")
    @GetMapping("/health")
    public ApiResult<AdminHealthVO> health() {
        String dbStatus;
        int backlog = 0;
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            dbStatus = "UP";
            backlog = (int) outboxTaskMapper.countBacklog();
        } catch (Exception ex) {
            dbStatus = "DOWN";
        }
        String redisStatus = redisGuardService.pingRedis() ? "UP" : "DEGRADED";
        String overall = "UP".equals(dbStatus) ? "UP" : "DOWN";
        return ApiResult.ok(
                new AdminHealthVO(overall, dbStatus, redisStatus,
                        "resend".equalsIgnoreCase(mailProvider) ? "RESEND" : "MOCK_LOG", backlog),
                TraceIdFilter.currentTraceId());
    }
}
