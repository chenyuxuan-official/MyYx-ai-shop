package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OutboxTaskMapper extends BaseMapper<OutboxTaskEntity> {

    int markExpiredExhaustedTasksDead(@Param("now") Instant now);

    int markExpiredExhaustedTaskDeadById(@Param("id") Long id, @Param("now") Instant now);

    List<OutboxTaskEntity> selectDueTasksForUpdateSkipLocked(
            @Param("now") Instant now, @Param("limit") int limit);

    OutboxTaskEntity selectTaskByIdForUpdateSkipLocked(
            @Param("id") Long id, @Param("now") Instant now);

    int completeWithLease(
            @Param("id") Long id,
            @Param("lockedBy") String lockedBy,
            @Param("now") Instant now);

    int failWithLease(
            @Param("id") Long id,
            @Param("lockedBy") String lockedBy,
            @Param("newStatus") String newStatus,
            @Param("nextRetryAt") Instant nextRetryAt,
            @Param("lastError") String lastError,
            @Param("now") Instant now);

    int countActiveLease(
            @Param("id") Long id,
            @Param("lockedBy") String lockedBy,
            @Param("now") Instant now);

    long countBacklog();
}
