package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OutboxTaskMapper extends BaseMapper<OutboxTaskEntity> {

    List<OutboxTaskEntity> selectDueTasksForUpdateSkipLocked(
            @Param("now") Instant now, @Param("limit") int limit);

    OutboxTaskEntity selectTaskByIdForUpdateSkipLocked(
            @Param("id") Long id, @Param("now") Instant now);

    long countBacklog();
}
