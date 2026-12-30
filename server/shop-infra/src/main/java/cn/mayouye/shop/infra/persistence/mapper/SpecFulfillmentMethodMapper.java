package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SpecFulfillmentMethodMapper extends BaseMapper<SpecFulfillmentMethodEntity> {
    @Select("""
            SELECT LEAST(
                COALESCE(#{total}, 2147483647) - COUNT(*),
                COALESCE(#{daily}, 2147483647) - COUNT(CASE WHEN created_at >=
                    DATE(UTC_TIMESTAMP() + INTERVAL 8 HOUR) - INTERVAL 8 HOUR THEN 1 END))
            FROM shop_order
            WHERE spec_id = #{spec} AND fulfillment_method_id = #{method} AND order_status <> 'CANCELLED'
            """)
    long quotaRemaining(@Param("spec") Long spec, @Param("method") Long method,
                        @Param("daily") Integer daily, @Param("total") Integer total);

    // Existing LIMITED stock remains a separate cap. New limits count uncancelled orders, including pending payment.
    default Integer remaining(SpecFulfillmentMethodEntity binding) {
        if ("PAUSED".equals(binding.getManualStockMode())) return 0;
        Integer remaining = "LIMITED".equals(binding.getManualStockMode()) ? binding.getManualStockQty() : null;
        if (binding.getDailyLimit() == null && binding.getTotalLimit() == null) return remaining;
        long quota = quotaRemaining(binding.getSpecId(), binding.getMethodId(),
                binding.getDailyLimit(), binding.getTotalLimit());
        return (int) Math.max(0, remaining == null ? quota : Math.min(quota, remaining));
    }
}
