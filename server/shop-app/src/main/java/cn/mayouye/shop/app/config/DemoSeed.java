package cn.mayouye.shop.app.config;

import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("dev & !prod & !production")
@ConditionalOnProperty(name = {"shop.demo-seed.enabled", "shop.payment.mock-enabled"}, havingValue = "true")
public class DemoSeed implements ApplicationRunner {
    private final JdbcTemplate db;
    private final VoucherInventoryService inventory;
    private final AdminAuthService adminAuthService;
    private final String devAdminUsername;
    private final String devAdminPassword;

    @org.springframework.beans.factory.annotation.Autowired
    public DemoSeed(
            JdbcTemplate db,
            VoucherInventoryService inventory,
            AdminAuthService adminAuthService,
            @Value("${shop.demo-seed.admin-username:admin}") String devAdminUsername,
            @Value("${shop.demo-seed.admin-password:AdminDemo2026!}") String devAdminPassword) {
        this.db = db;
        this.inventory = inventory;
        this.adminAuthService = adminAuthService;
        this.devAdminUsername = devAdminUsername;
        this.devAdminPassword = devAdminPassword;
    }

    public DemoSeed(JdbcTemplate db, VoucherInventoryService inventory) {
        this(db, inventory, null, "admin", "AdminDemo2026!");
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // Serialize startup on the permanent V1 payment row. Never reset or refill an existing demo.
        db.queryForObject("SELECT id FROM payment_method WHERE provider_code='ZPAY' ORDER BY id LIMIT 1 FOR UPDATE",
                Long.class);
        // 仅在 dev 非生产环境下幂等初始化本地体验管理员账号
        if (adminAuthService != null) {
            adminAuthService.createAdminUser(devAdminUsername, devAdminPassword, null);
        }
        if (db.queryForObject("SELECT COUNT(*) FROM product_brand WHERE subtitle='GPT · M1 DEMO'", Integer.class) > 0) {
            // 幂等清理早期演示文案「人工代充演示」并补齐双商品默认发货方式与演示视频链接占位
            db.update("UPDATE fulfillment_method SET name='人工代充', updated_at=NOW(3) WHERE name='人工代充演示' AND type='MANUAL'");
            db.update("""
                    UPDATE product_spec s
                    JOIN product_brand b ON b.id = s.brand_id
                    SET s.demo_video_url = 'https://example.invalid/demo-video', s.updated_at = NOW(3)
                    WHERE b.subtitle = 'GPT · M1 DEMO' AND (s.demo_video_url IS NULL OR s.demo_video_url = '')
                    """);
            db.update("""
                    INSERT INTO spec_fulfillment_method(spec_id, method_id, sort_order)
                    SELECT s.id, m.id, 2
                    FROM product_spec s
                    JOIN product_brand b ON b.id = s.brand_id
                    JOIN fulfillment_method m ON m.type = 'MANUAL' AND m.name = '人工代充' AND m.builtin_code IS NULL
                    WHERE b.subtitle = 'GPT · M1 DEMO'
                      AND NOT EXISTS (
                          SELECT 1 FROM spec_fulfillment_method sf
                          WHERE sf.spec_id = s.id AND sf.method_id = m.id
                      )
                    """);
            return;
        }
        long category = insert("INSERT INTO category(name,created_at,updated_at) VALUES ('GPT 系列',NOW(3),NOW(3))");
        long brand = insert("""
                INSERT INTO product_brand(category_id,name,subtitle,description,is_featured,status,created_at,updated_at)
                VALUES (?,'ChatGPT','GPT · M1 DEMO','仅供本地演示，无真实支付或兑换',1,'ON_SALE',NOW(3),NOW(3))
                """, category);
        long payment = insert("""
                INSERT INTO payment_method(name,channel_type,provider_code,sub_channel,description,config_ciphertext,created_at,updated_at)
                VALUES ('模拟支付宝','AGGREGATE_PAY','MOCK','ALIPAY','站内模拟支付，不扣款','{}',NOW(3),NOW(3))
                """);
        long voucher = method("自动发卡", "VOUCHER");
        long manual = method("人工代充", "MANUAL");
        spec(brand, "Plus", 89, payment, voucher, manual);
        spec(brand, "Pro", 199, payment, voucher, manual);
    }

    private long method(String name, String type) {
        return insert("""
                INSERT INTO fulfillment_method(name,type,required_fields_json,created_at,updated_at)
                VALUES (?,?,'[]',NOW(3),NOW(3))
                """, name, type);
    }

    private void spec(long brand, String tier, int price, long payment, long voucher, Long manual) {
        long spec = insert("""
                INSERT INTO product_spec(brand_id,name,description,intro,price,must_read,must_read_ack,
                    redeem_url,redeem_btn_text,redeem_guide,demo_video_url,status,created_at,updated_at)
                VALUES (?,?,'一个月 · 演示商品','本地模拟体验',?,'仅供演示，请勿填写真实账号或密码',1,
                    'https://example.invalid/redeem','演示兑换页','复制示例卡密。演示链接不可实际兑换。',
                    'https://example.invalid/demo-video',
                    'ON_SALE',NOW(3),NOW(3))
                """, brand, "ChatGPT " + tier + " 月卡", price);
        db.update("INSERT INTO spec_payment_method(spec_id,payment_method_id) VALUES (?,?)", spec, payment);
        db.update("INSERT INTO spec_fulfillment_method(spec_id,method_id,sort_order) VALUES (?,?,1)", spec, voucher);
        if (manual != null) {
            db.update("INSERT INTO spec_fulfillment_method(spec_id,method_id,sort_order) VALUES (?,?,2)", spec, manual);
        }
        long pool = insert("INSERT INTO voucher_pool(spec_id,name,created_at,updated_at) VALUES (?,?,NOW(3),NOW(3))",
                spec, tier + " DEMO");
        for (int i = 0; i < 10; i++) {
            inventory.importVoucherCode(pool, "M1-DEMO", "DEMO-" + tier + "-" + UUID.randomUUID(), null);
        }
    }

    private long insert(String sql, Object... params) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        db.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }
}
