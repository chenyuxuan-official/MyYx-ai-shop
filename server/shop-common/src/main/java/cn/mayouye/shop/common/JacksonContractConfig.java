package cn.mayouye.shop.common;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 全局序列化契约：
 * 1. 所有 Long / BIGINT 统一按 string 序列化，防止前端 JS Number 精度丢失；
 * 2. 时间统一 ISO-8601 UTC 字符串输出，禁止输出数字时间戳。
 */
@Configuration
public class JacksonContractConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer shopJacksonCustomizer() {
        return builder -> builder
                .serializerByType(Long.class, ToStringSerializer.instance)
                .serializerByType(Long.TYPE, ToStringSerializer.instance)
                .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }
}
