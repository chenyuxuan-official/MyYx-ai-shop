package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.PaymentRecordEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface PaymentRecordMapper extends BaseMapper<PaymentRecordEntity> {

    PaymentRecordEntity selectByPaymentNoForUpdate(@Param("paymentNo") String paymentNo);

    long countPaidByOrderId(@Param("orderId") Long orderId);
}
