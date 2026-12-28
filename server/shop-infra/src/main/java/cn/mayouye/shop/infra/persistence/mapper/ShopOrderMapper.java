package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ShopOrderMapper extends BaseMapper<ShopOrderEntity> {

    ShopOrderEntity selectByIdForUpdate(@Param("id") Long id);

    ShopOrderEntity selectByOrderNoForUpdate(@Param("orderNo") String orderNo);

    int markVoucherViewedIfNull(@Param("id") Long id, @Param("viewedAt") Instant viewedAt);

    int markDeliveryEmailSent(@Param("id") Long id, @Param("sentAt") Instant sentAt);

    List<ShopOrderEntity> selectRecentByEmail(
            @Param("email") String email,
            @Param("orderNo") String orderNo,
            @Param("limit") int limit);
}
