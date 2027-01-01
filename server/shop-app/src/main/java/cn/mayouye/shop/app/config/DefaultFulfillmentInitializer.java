package cn.mayouye.shop.app.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Ensures the built-in fulfillment choices exist on every startup. */
@Component
public class DefaultFulfillmentInitializer implements ApplicationRunner {
    private final JdbcTemplate db;

    public DefaultFulfillmentInitializer(JdbcTemplate db) { this.db = db; }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // Keep the order/payment type vocabulary unchanged. The unique code serializes concurrent starts.
        db.update("""
                INSERT INTO fulfillment_method
                    (builtin_code, name, type, required_fields_json, sort_order, created_at, updated_at)
                VALUES ('AUTO_CARD','自动发卡','VOUCHER','[]',10,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),
                       ('UPSTREAM_API','上游自动发卡','UPSTREAM_API','[]',15,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),
                       ('MANUAL_TOPUP','人工代充','MANUAL','[]',20,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE id=id
                """);
    }
}
