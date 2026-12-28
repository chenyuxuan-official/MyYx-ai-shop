-- ============================================================================
-- 麻油夜宵AI小铺｜V1 初始化 Schema（严格对齐《首版数据库设计稿 v0.3》）
-- MySQL 8.0+ / InnoDB / utf8mb4_0900_ai_ci / UTC DATETIME(3) / DECIMAL(12,2)
-- ============================================================================

CREATE TABLE category (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    name        VARCHAR(64)     NOT NULL,
    icon_url    VARCHAR(512)    NOT NULL DEFAULT '',
    sort_order  INT             NOT NULL DEFAULT 0,
    status      VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE',
    created_at  DATETIME(3)     NOT NULL,
    updated_at  DATETIME(3)     NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE product_brand (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    category_id BIGINT UNSIGNED NOT NULL,
    name        VARCHAR(128)    NOT NULL,
    subtitle    VARCHAR(255)    NOT NULL DEFAULT '',
    description TEXT            NOT NULL,
    logo_url    VARCHAR(512)    NOT NULL DEFAULT '',
    cover_url   VARCHAR(512)    NOT NULL DEFAULT '',
    is_featured TINYINT         NOT NULL DEFAULT 0,
    sort_order  INT             NOT NULL DEFAULT 0,
    status      VARCHAR(16)     NOT NULL DEFAULT 'DRAFT',
    created_at  DATETIME(3)     NOT NULL,
    updated_at  DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_product_brand_cat_status_sort (category_id, status, sort_order),
    CONSTRAINT fk_product_brand_category FOREIGN KEY (category_id) REFERENCES category (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE product_spec (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    brand_id        BIGINT UNSIGNED NOT NULL,
    name            VARCHAR(128)    NOT NULL,
    description     TEXT            NOT NULL,
    intro           TEXT            NOT NULL,
    price           DECIMAL(12, 2)  NOT NULL,
    cost_price      DECIMAL(12, 2)  NOT NULL DEFAULT 0.00,
    upstream_code   VARCHAR(128)    NOT NULL DEFAULT '',
    must_read       TEXT            NOT NULL,
    must_read_ack   TINYINT         NOT NULL DEFAULT 0,
    redeem_url      VARCHAR(512)    NOT NULL DEFAULT '',
    redeem_btn_text VARCHAR(64)     NOT NULL DEFAULT '',
    redeem_guide    TEXT            NOT NULL,
    status          VARCHAR(16)     NOT NULL DEFAULT 'DRAFT',
    sort_order      INT             NOT NULL DEFAULT 0,
    created_at      DATETIME(3)     NOT NULL,
    updated_at      DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_product_spec_brand_status_sort (brand_id, status, sort_order),
    CONSTRAINT fk_product_spec_brand FOREIGN KEY (brand_id) REFERENCES product_brand (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE fulfillment_method (
    id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    name                 VARCHAR(64)     NOT NULL,
    type                 VARCHAR(16)     NOT NULL,
    description          VARCHAR(500)    NOT NULL DEFAULT '',
    price_delta          DECIMAL(12, 2)  NOT NULL DEFAULT 0.00,
    required_fields_json JSON            NOT NULL,
    is_active            TINYINT         NOT NULL DEFAULT 1,
    sort_order           INT             NOT NULL DEFAULT 0,
    created_at           DATETIME(3)     NOT NULL,
    updated_at           DATETIME(3)     NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE spec_fulfillment_method (
    spec_id              BIGINT UNSIGNED NOT NULL,
    method_id            BIGINT UNSIGNED NOT NULL,
    price_delta_override DECIMAL(12, 2)  NULL,
    manual_stock_mode    VARCHAR(16)     NOT NULL DEFAULT 'UNLIMITED',
    manual_stock_qty     INT             NOT NULL DEFAULT 0,
    is_active            TINYINT         NOT NULL DEFAULT 1,
    sort_order           INT             NOT NULL DEFAULT 0,
    PRIMARY KEY (spec_id, method_id),
    CONSTRAINT fk_sfm_spec FOREIGN KEY (spec_id) REFERENCES product_spec (id),
    CONSTRAINT fk_sfm_method FOREIGN KEY (method_id) REFERENCES fulfillment_method (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE payment_method (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    name              VARCHAR(64)     NOT NULL,
    channel_type      VARCHAR(32)     NOT NULL,
    provider_code     VARCHAR(32)     NOT NULL DEFAULT '',
    sub_channel       VARCHAR(32)     NOT NULL DEFAULT '',
    description       VARCHAR(500)    NOT NULL DEFAULT '',
    config_ciphertext TEXT            NOT NULL,
    key_version       TINYINT         NOT NULL DEFAULT 1,
    is_active         TINYINT         NOT NULL DEFAULT 1,
    sort_order        INT             NOT NULL DEFAULT 0,
    created_at        DATETIME(3)     NOT NULL,
    updated_at        DATETIME(3)     NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE spec_payment_method (
    spec_id           BIGINT UNSIGNED NOT NULL,
    payment_method_id BIGINT UNSIGNED NOT NULL,
    is_active         TINYINT         NOT NULL DEFAULT 1,
    sort_order        INT             NOT NULL DEFAULT 0,
    PRIMARY KEY (spec_id, payment_method_id),
    CONSTRAINT fk_spm_spec FOREIGN KEY (spec_id) REFERENCES product_spec (id),
    CONSTRAINT fk_spm_payment_method FOREIGN KEY (payment_method_id) REFERENCES payment_method (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE voucher_pool (
    id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    spec_id             BIGINT UNSIGNED NOT NULL,
    name                VARCHAR(128)    NOT NULL,
    low_stock_threshold INT             NOT NULL DEFAULT 5,
    status              VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE',
    created_at          DATETIME(3)     NOT NULL,
    updated_at          DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_voucher_pool_spec (spec_id),
    CONSTRAINT fk_voucher_pool_spec FOREIGN KEY (spec_id) REFERENCES product_spec (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE shop_order (
    id                        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_no                  VARCHAR(32)     NOT NULL,
    idempotency_key           VARCHAR(128)    NULL,
    user_id                   BIGINT UNSIGNED NULL,
    email                     VARCHAR(320)    NOT NULL,
    client_ip                 VARCHAR(64)     NOT NULL DEFAULT '',
    spec_id                   BIGINT UNSIGNED NOT NULL,
    fulfillment_method_id     BIGINT UNSIGNED NOT NULL,
    fulfillment_type          VARCHAR(16)     NOT NULL,
    payment_method_id         BIGINT UNSIGNED NOT NULL,
    product_name_snapshot     VARCHAR(128)    NOT NULL,
    spec_name_snapshot        VARCHAR(128)    NOT NULL,
    fulfillment_name_snapshot VARCHAR(64)     NOT NULL,
    redeem_url_snapshot       VARCHAR(512)    NOT NULL DEFAULT '',
    redeem_btn_text_snapshot  VARCHAR(64)     NOT NULL DEFAULT '',
    redeem_guide_snapshot     TEXT            NOT NULL,
    unit_price                DECIMAL(12, 2)  NOT NULL,
    quantity                  INT             NOT NULL DEFAULT 1,
    total_amount              DECIMAL(12, 2)  NOT NULL,
    currency                  CHAR(3)         NOT NULL DEFAULT 'CNY',
    order_status              VARCHAR(24)     NOT NULL,
    payment_status            VARCHAR(24)     NOT NULL,
    fulfillment_status        VARCHAR(24)     NOT NULL,
    needs_attention           TINYINT         NOT NULL DEFAULT 0,
    attention_reason          VARCHAR(64)     NULL,
    proof_submitted_at        DATETIME(3)     NULL,
    voucher_viewed_at         DATETIME(3)     NULL,
    delivery_email_sent_at    DATETIME(3)     NULL,
    paid_at                   DATETIME(3)     NULL,
    completed_at              DATETIME(3)     NULL,
    expired_at                DATETIME(3)     NOT NULL,
    created_at                DATETIME(3)     NOT NULL,
    updated_at                DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_shop_order_no (order_no),
    UNIQUE KEY uk_shop_order_idempotency (idempotency_key),
    KEY idx_shop_order_user_created (user_id, created_at DESC),
    KEY idx_shop_order_email_created (email, created_at DESC),
    KEY idx_shop_order_status_expired (order_status, expired_at),
    KEY idx_shop_order_attention_created (needs_attention, created_at DESC),
    KEY idx_shop_order_ip_status (client_ip, order_status),
    CONSTRAINT chk_shop_order_quantity_one CHECK (quantity = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE voucher_code (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    pool_id          BIGINT UNSIGNED NOT NULL,
    batch_no         VARCHAR(64)     NOT NULL,
    code_ciphertext  VARBINARY(2048) NOT NULL,
    key_version      TINYINT         NOT NULL DEFAULT 1,
    code_hash        CHAR(64)        NOT NULL,
    active_code_hash CHAR(64)        GENERATED ALWAYS AS (
        CASE WHEN status IN ('AVAILABLE', 'DELIVERED') THEN code_hash ELSE NULL END
    ) STORED,
    status           VARCHAR(16)     NOT NULL DEFAULT 'AVAILABLE',
    order_id         BIGINT UNSIGNED NULL,
    delivered_at     DATETIME(3)     NULL,
    invalidated_at   DATETIME(3)     NULL,
    created_at       DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_voucher_code_active_hash (active_code_hash),
    KEY idx_voucher_code_pool_status_id (pool_id, status, id),
    KEY idx_voucher_code_order (order_id),
    CONSTRAINT fk_voucher_code_pool FOREIGN KEY (pool_id) REFERENCES voucher_pool (id),
    CONSTRAINT fk_voucher_code_order FOREIGN KEY (order_id) REFERENCES shop_order (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE inventory_log (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    pool_id         BIGINT UNSIGNED NOT NULL,
    voucher_code_id BIGINT UNSIGNED NULL,
    action          VARCHAR(32)     NOT NULL,
    order_id        BIGINT UNSIGNED NULL,
    batch_no        VARCHAR(64)     NOT NULL DEFAULT '',
    operator_id     BIGINT UNSIGNED NULL,
    reason          VARCHAR(255)    NOT NULL DEFAULT '',
    created_at      DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_inventory_log_pool_created (pool_id, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE payment_record (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_id          BIGINT UNSIGNED NOT NULL,
    payment_no        VARCHAR(64)     NOT NULL,
    payment_method_id BIGINT UNSIGNED NOT NULL,
    channel_type      VARCHAR(32)     NOT NULL,
    provider_code     VARCHAR(32)     NOT NULL DEFAULT '',
    channel_trade_no  VARCHAR(128)    NULL,
    amount            DECIMAL(12, 2)  NOT NULL,
    paid_amount       DECIMAL(12, 2)  NULL,
    currency          CHAR(3)         NOT NULL DEFAULT 'CNY',
    status            VARCHAR(24)     NOT NULL,
    pay_url           VARCHAR(1024)   NOT NULL DEFAULT '',
    confirmed_by      BIGINT UNSIGNED NULL,
    paid_at           DATETIME(3)     NULL,
    expired_at        DATETIME(3)     NOT NULL,
    created_at        DATETIME(3)     NOT NULL,
    updated_at        DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_payment_no (payment_no),
    UNIQUE KEY uk_payment_channel_trade (channel_type, channel_trade_no),
    KEY idx_payment_order_status (order_id, status),
    CONSTRAINT fk_payment_record_order FOREIGN KEY (order_id) REFERENCES shop_order (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE payment_proof (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_id          BIGINT UNSIGNED NOT NULL,
    payment_record_id BIGINT UNSIGNED NOT NULL,
    payer_trade_no    VARCHAR(128)    NOT NULL DEFAULT '',
    paid_time_claimed DATETIME(3)     NULL,
    proof_file_key    VARCHAR(128)    NOT NULL DEFAULT '',
    remark            VARCHAR(255)    NOT NULL DEFAULT '',
    review_status     VARCHAR(16)     NOT NULL DEFAULT 'PENDING',
    reviewed_by       BIGINT UNSIGNED NULL,
    reviewed_at       DATETIME(3)     NULL,
    reject_reason     VARCHAR(255)    NOT NULL DEFAULT '',
    created_at        DATETIME(3)     NOT NULL,
    updated_at        DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_payment_proof_order_created (order_id, created_at DESC),
    CONSTRAINT fk_payment_proof_order FOREIGN KEY (order_id) REFERENCES shop_order (id),
    CONSTRAINT fk_payment_proof_record FOREIGN KEY (payment_record_id) REFERENCES payment_record (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE payment_callback_log (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    channel_type     VARCHAR(32)     NOT NULL,
    provider_code    VARCHAR(32)     NOT NULL DEFAULT '',
    payment_no       VARCHAR(64)     NOT NULL DEFAULT '',
    channel_trade_no VARCHAR(128)    NULL,
    callback_amount  DECIMAL(12, 2)  NULL,
    signature_valid  TINYINT         NOT NULL DEFAULT 0,
    amount_valid     TINYINT         NOT NULL DEFAULT 0,
    process_result   VARCHAR(32)     NOT NULL,
    failure_reason   VARCHAR(255)    NOT NULL DEFAULT '',
    payload_redacted TEXT            NOT NULL,
    trace_id         VARCHAR(64)     NOT NULL DEFAULT '',
    received_at      DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_callback_log_payment_no (payment_no),
    KEY idx_callback_log_received (received_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE manual_work_order (
    id                       BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_id                 BIGINT UNSIGNED NOT NULL,
    public_fields_json       JSON            NOT NULL,
    secret_fields_ciphertext TEXT            NULL,
    secret_key_version       TINYINT         NOT NULL DEFAULT 1,
    secret_wiped_at          DATETIME(3)     NULL,
    status                   VARCHAR(24)     NOT NULL DEFAULT 'PENDING',
    assigned_admin_id        BIGINT UNSIGNED NULL,
    result_message           TEXT            NOT NULL,
    failure_reason           TEXT            NOT NULL,
    internal_note            TEXT            NOT NULL,
    started_at               DATETIME(3)     NULL,
    completed_at             DATETIME(3)     NULL,
    created_at               DATETIME(3)     NOT NULL,
    updated_at               DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_manual_work_order_order (order_id),
    KEY idx_manual_work_order_status_created (status, created_at ASC),
    CONSTRAINT fk_manual_work_order_order FOREIGN KEY (order_id) REFERENCES shop_order (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE refund_record (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    refund_no         VARCHAR(64)     NOT NULL,
    idempotency_key   VARCHAR(128)    NOT NULL,
    order_id          BIGINT UNSIGNED NOT NULL,
    payment_record_id BIGINT UNSIGNED NOT NULL,
    refund_mode       VARCHAR(24)     NOT NULL,
    channel_refund_no VARCHAR(128)    NULL,
    amount            DECIMAL(12, 2)  NOT NULL,
    currency          CHAR(3)         NOT NULL DEFAULT 'CNY',
    status            VARCHAR(24)     NOT NULL,
    reason            VARCHAR(255)    NOT NULL,
    requested_by      BIGINT UNSIGNED NOT NULL,
    confirmed_by      BIGINT UNSIGNED NULL,
    confirmed_at      DATETIME(3)     NULL,
    succeeded_at      DATETIME(3)     NULL,
    failure_reason    VARCHAR(255)    NOT NULL DEFAULT '',
    created_at        DATETIME(3)     NOT NULL,
    updated_at        DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_refund_no (refund_no),
    UNIQUE KEY uk_refund_idempotency (idempotency_key),
    KEY idx_refund_order (order_id),
    CONSTRAINT fk_refund_record_order FOREIGN KEY (order_id) REFERENCES shop_order (id),
    CONSTRAINT fk_refund_record_payment FOREIGN KEY (payment_record_id) REFERENCES payment_record (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE order_status_log (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_id                BIGINT UNSIGNED NOT NULL,
    from_order_status       VARCHAR(24)     NULL,
    to_order_status         VARCHAR(24)     NOT NULL,
    from_payment_status     VARCHAR(24)     NULL,
    to_payment_status       VARCHAR(24)     NOT NULL,
    from_fulfillment_status VARCHAR(24)     NULL,
    to_fulfillment_status   VARCHAR(24)     NOT NULL,
    source                  VARCHAR(24)     NOT NULL,
    operator_id             BIGINT UNSIGNED NULL,
    reason                  VARCHAR(255)    NOT NULL DEFAULT '',
    trace_id                VARCHAR(64)     NOT NULL DEFAULT '',
    created_at              DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_order_status_log_order_created (order_id, created_at ASC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE outbox_task (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    idempotency_key VARCHAR(128)    NOT NULL,
    task_type       VARCHAR(32)     NOT NULL,
    business_id     VARCHAR(64)     NOT NULL,
    payload_json    JSON            NOT NULL,
    status          VARCHAR(16)     NOT NULL DEFAULT 'PENDING',
    attempts        INT             NOT NULL DEFAULT 0,
    max_attempts    INT             NOT NULL DEFAULT 5,
    next_retry_at   DATETIME(3)     NOT NULL,
    locked_by       VARCHAR(64)     NULL,
    locked_until    DATETIME(3)     NULL,
    last_error      VARCHAR(512)    NOT NULL DEFAULT '',
    created_at      DATETIME(3)     NOT NULL,
    updated_at      DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_outbox_idempotency (idempotency_key),
    KEY idx_outbox_status_next_retry (status, next_retry_at),
    KEY idx_outbox_status_locked_until (status, locked_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE notification_record (
    id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_id            BIGINT UNSIGNED NOT NULL,
    channel             VARCHAR(24)     NOT NULL,
    recipient           VARCHAR(320)    NOT NULL,
    template_code       VARCHAR(64)     NOT NULL,
    status              VARCHAR(16)     NOT NULL DEFAULT 'PENDING',
    attempts            INT             NOT NULL DEFAULT 0,
    provider_message_id VARCHAR(128)    NOT NULL DEFAULT '',
    last_error          VARCHAR(512)    NOT NULL DEFAULT '',
    sent_at             DATETIME(3)     NULL,
    created_at          DATETIME(3)     NOT NULL,
    updated_at          DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_notification_order_template (order_id, template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE file_asset (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    file_key         VARCHAR(128)    NOT NULL,
    biz_type         VARCHAR(32)     NOT NULL,
    visibility       VARCHAR(16)     NOT NULL,
    storage_provider VARCHAR(32)     NOT NULL DEFAULT 'LOCAL',
    storage_path     VARCHAR(512)    NOT NULL,
    content_type     VARCHAR(128)    NOT NULL,
    size_bytes       BIGINT UNSIGNED NOT NULL,
    sha256           CHAR(64)        NOT NULL,
    uploader_type    VARCHAR(16)     NOT NULL,
    order_id         BIGINT UNSIGNED NULL,
    created_at       DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_file_asset_key (file_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE site_setting (
    setting_key   VARCHAR(64)     NOT NULL,
    setting_value TEXT            NOT NULL,
    updated_by    BIGINT UNSIGNED NULL,
    updated_at    DATETIME(3)     NOT NULL,
    PRIMARY KEY (setting_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE admin_user (
    id                     BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    username               VARCHAR(64)     NOT NULL,
    password_hash          VARCHAR(255)    NOT NULL,
    totp_secret_ciphertext TEXT            NULL,
    totp_key_version       TINYINT         NOT NULL DEFAULT 1,
    totp_enabled           TINYINT         NOT NULL DEFAULT 0,
    status                 VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE',
    last_login_at          DATETIME(3)     NULL,
    created_at             DATETIME(3)     NOT NULL,
    updated_at             DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_admin_user_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE admin_session (
    id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    session_token_hash CHAR(64)        NOT NULL,
    admin_id           BIGINT UNSIGNED NOT NULL,
    totp_verified      TINYINT         NOT NULL DEFAULT 0,
    ip                 VARCHAR(64)     NOT NULL DEFAULT '',
    user_agent_summary VARCHAR(255)    NOT NULL DEFAULT '',
    expires_at         DATETIME(3)     NOT NULL,
    revoked_at         DATETIME(3)     NULL,
    created_at         DATETIME(3)     NOT NULL,
    last_seen_at       DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_admin_session_token_hash (session_token_hash),
    KEY idx_admin_session_admin_active (admin_id, revoked_at, expires_at),
    CONSTRAINT fk_admin_session_admin FOREIGN KEY (admin_id) REFERENCES admin_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE audit_log (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    admin_id    BIGINT UNSIGNED NULL,
    action      VARCHAR(64)     NOT NULL,
    target_type VARCHAR(64)     NOT NULL,
    target_id   VARCHAR(64)     NOT NULL DEFAULT '',
    detail_json JSON            NOT NULL,
    ip          VARCHAR(64)     NOT NULL DEFAULT '',
    trace_id    VARCHAR(64)     NOT NULL DEFAULT '',
    created_at  DATETIME(3)     NOT NULL,
    PRIMARY KEY (id),
    KEY idx_audit_log_created (created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ============================================================================
-- 初始种子数据（遵循 ADR-07 v2：聚合支付宝默认启用，人工收款码默认停用隐藏备用）
-- ============================================================================

INSERT INTO payment_method (
    name, channel_type, provider_code, sub_channel, description,
    config_ciphertext, key_version, is_active, sort_order, created_at, updated_at
) VALUES
(
    '支付宝', 'AGGREGATE_PAY', 'ZPAY', 'ALIPAY', '跳转支付宝聚合收银台，支付完成自动返回',
    '{}', 1, 1, 10, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
),
(
    '人工收款码（备用）', 'MANUAL_QR', 'MANUAL_QR', '', '扫码转账后提交付款凭证，店主人工核验放货',
    '{}', 1, 0, 20, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
);

INSERT INTO site_setting (setting_key, setting_value, updated_by, updated_at) VALUES
('site_name', '麻油夜宵AI小铺', NULL, UTC_TIMESTAMP(3)),
('announcement', '深夜自助秒发卡密，支付后自动发送至收货邮箱', NULL, UTC_TIMESTAMP(3)),
('support_tg', '', NULL, UTC_TIMESTAMP(3)),
('support_wechat', '', NULL, UTC_TIMESTAMP(3)),
('support_email', '', NULL, UTC_TIMESTAMP(3)),
('support_hours', '10:00 - 02:00 (UTC+8)', NULL, UTC_TIMESTAMP(3)),
('upcoming_brands_json', '["Gemini","Claude"]', NULL, UTC_TIMESTAMP(3));
