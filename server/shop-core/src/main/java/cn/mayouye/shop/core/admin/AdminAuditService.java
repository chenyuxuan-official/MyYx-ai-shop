package cn.mayouye.shop.core.admin;

import cn.mayouye.shop.common.PageData;
import cn.mayouye.shop.infra.persistence.entity.AuditLogEntity;
import cn.mayouye.shop.infra.persistence.mapper.AuditLogMapper;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理端操作审计日志服务（所有敏感读取与写操作统一留痕）。
 */
@Service
public class AdminAuditService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public record AuditLogVO(
            String id,
            String adminId,
            String action,
            String targetType,
            String targetId,
            String detailJson,
            String ip,
            String traceId,
            Instant createdAt) {}

    private final AuditLogMapper auditLogMapper;

    public AdminAuditService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            Long adminId,
            String action,
            String targetType,
            String targetId,
            Object detail,
            String ip) {
        AuditLogEntity entity = new AuditLogEntity();
        entity.setAdminId(adminId);
        entity.setAction(action == null ? "" : action);
        entity.setTargetType(targetType == null ? "" : targetType);
        entity.setTargetId(targetId == null ? "" : targetId);
        entity.setDetailJson(serializeDetail(detail));
        entity.setIp(ip == null ? "" : ip);
        entity.setTraceId(TraceIdFilter.currentTraceId());
        entity.setCreatedAt(Instant.now());
        auditLogMapper.insert(entity);
    }

    public PageData<AuditLogVO> list(String action, String targetType, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        LambdaQueryWrapper<AuditLogEntity> countQuery = buildFilter(action, targetType);
        Long total = auditLogMapper.selectCount(countQuery);

        LambdaQueryWrapper<AuditLogEntity> listQuery = buildFilter(action, targetType)
                .orderByDesc(AuditLogEntity::getId)
                .last("LIMIT " + safeSize + " OFFSET " + offset);
        List<AuditLogVO> records = auditLogMapper.selectList(listQuery).stream()
                .map(e -> new AuditLogVO(
                        String.valueOf(e.getId()),
                        e.getAdminId() == null ? null : String.valueOf(e.getAdminId()),
                        e.getAction(),
                        e.getTargetType(),
                        e.getTargetId(),
                        e.getDetailJson(),
                        e.getIp(),
                        e.getTraceId(),
                        e.getCreatedAt()))
                .toList();
        return PageData.of(records, safePage, safeSize, total == null ? 0L : total);
    }

    private LambdaQueryWrapper<AuditLogEntity> buildFilter(String action, String targetType) {
        LambdaQueryWrapper<AuditLogEntity> wrapper = new LambdaQueryWrapper<>();
        if (action != null && !action.isBlank()) {
            wrapper.eq(AuditLogEntity::getAction, action.trim());
        }
        if (targetType != null && !targetType.isBlank()) {
            wrapper.eq(AuditLogEntity::getTargetType, targetType.trim());
        }
        return wrapper;
    }

    private String serializeDetail(Object detail) {
        if (detail == null) {
            return "{}";
        }
        if (detail instanceof String s) {
            String trimmed = s.trim();
            if ((trimmed.startsWith("{") && trimmed.endsWith("}"))
                    || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
                return trimmed;
            }
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(detail);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
