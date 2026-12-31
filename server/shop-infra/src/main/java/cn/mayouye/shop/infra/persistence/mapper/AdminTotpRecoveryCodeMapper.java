package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.AdminTotpRecoveryCodeEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AdminTotpRecoveryCodeMapper extends BaseMapper<AdminTotpRecoveryCodeEntity> {
    @Update("UPDATE admin_totp_recovery_code SET used_at=#{usedAt} WHERE id=#{id} AND admin_id=#{adminId} AND used_at IS NULL")
    int consume(@Param("id") Long id, @Param("adminId") Long adminId, @Param("usedAt") java.time.Instant usedAt);
}
