package cn.mayouye.shop.infra.persistence.mapper;

import cn.mayouye.shop.infra.persistence.entity.AdminUserEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AdminUserMapper extends BaseMapper<AdminUserEntity> {
    @Select("SELECT * FROM admin_user WHERE id = #{id} FOR UPDATE")
    AdminUserEntity selectByIdForUpdate(Long id);
}
