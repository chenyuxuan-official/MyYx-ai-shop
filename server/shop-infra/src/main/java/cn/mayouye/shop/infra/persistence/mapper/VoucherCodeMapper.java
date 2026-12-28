package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface VoucherCodeMapper extends BaseMapper<VoucherCodeEntity> {

    VoucherCodeEntity selectNextAvailableForUpdateSkipLocked(@Param("poolId") Long poolId);

    int markDelivered(
            @Param("id") Long id,
            @Param("orderId") Long orderId,
            @Param("deliveredAt") Instant deliveredAt);

    long countAvailableByPoolId(@Param("poolId") Long poolId);
}
