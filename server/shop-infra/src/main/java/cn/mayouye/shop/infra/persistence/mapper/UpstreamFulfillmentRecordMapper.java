package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UpstreamFulfillmentRecordMapper extends BaseMapper<UpstreamFulfillmentRecordEntity> {

    @Select("SELECT * FROM upstream_fulfillment_record WHERE id = #{id} FOR UPDATE")
    UpstreamFulfillmentRecordEntity selectByIdForUpdate(@Param("id") Long id);
}
