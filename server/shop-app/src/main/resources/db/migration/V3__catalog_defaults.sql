-- NULL markers keep all existing custom brands and methods independent.
ALTER TABLE product_brand
    ADD COLUMN category_default TINYINT NULL,
    ADD UNIQUE KEY uk_category_default (category_id, category_default);

ALTER TABLE fulfillment_method
    ADD COLUMN builtin_code VARCHAR(16) NULL UNIQUE;

ALTER TABLE spec_fulfillment_method
    ADD COLUMN description_override VARCHAR(500) NULL,
    ADD COLUMN fields_override JSON NULL,
    ADD COLUMN daily_limit INT UNSIGNED NULL,
    ADD COLUMN total_limit INT UNSIGNED NULL;

CREATE INDEX idx_order_manual_quota ON shop_order (spec_id, fulfillment_method_id, created_at, order_status);
