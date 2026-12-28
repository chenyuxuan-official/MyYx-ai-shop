package cn.mayouye.shop.infra.persistence;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/**
 * 持久层统一装配入口（ADR-04：持久层实体、Mapper 与并发 XML 归属 shop-infra）。
 */
@Configuration
@MapperScan("cn.mayouye.shop.infra.persistence.mapper")
public class PersistenceConfig {}
