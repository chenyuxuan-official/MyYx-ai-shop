package cn.mayouye.shop.app.config;

import cn.mayouye.shop.paymentgateway.ZPayConfig;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AppConfig {

    @Bean
    public OpenAPI shopOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("麻油夜宵AI小铺 API")
                        .version("0.3.0")
                        .description("对齐架构基线 v1.1 / 数据库设计稿 v0.3 / API 接口设计稿 v0.3"));
    }

    @Bean
    public ZPayConfig zPayConfig(ZPayProperties props) {
        return new ZPayConfig(
                props.gatewayBaseUrl(),
                props.pid(),
                props.key(),
                props.cid(),
                props.checkoutMode(),
                props.originalRefundEnabled());
    }

    @ConfigurationProperties(prefix = "shop.payment.zpay")
    public record ZPayProperties(
            String gatewayBaseUrl,
            String pid,
            String key,
            String cid,
            String checkoutMode,
            boolean originalRefundEnabled) {}
}
