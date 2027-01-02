package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface VoucherCodeMapper extends BaseMapper<VoucherCodeEntity> {

    VoucherCodeEntity selectNextAvailableForUpdateSkipLocked(@Param("poolId") Long poolId);

    VoucherCodeEntity selectNextAvailableLeaseForUpdateSkipLocked(@Param("poolId") Long poolId);

    int reserve(@Param("id") Long id, @Param("orderId") Long orderId, @Param("until") Instant until);

    int releaseReservation(@Param("id") Long id, @Param("orderId") Long orderId);

    int invalidateReserved(@Param("id") Long id, @Param("orderId") Long orderId, @Param("invalidatedAt") Instant invalidatedAt);

    int markDelivered(
            @Param("id") Long id,
            @Param("orderId") Long orderId,
            @Param("deliveredAt") Instant deliveredAt);

    long countAvailableByPoolId(@Param("poolId") Long poolId);
}
