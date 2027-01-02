ALTER TABLE voucher_code
    ADD COLUMN reserved_order_id BIGINT UNSIGNED NULL AFTER order_id,
    ADD COLUMN reserved_until DATETIME(3) NULL AFTER reserved_order_id,
    ADD KEY idx_voucher_code_pool_status_reserved (pool_id, status, reserved_until, id),
    ADD CONSTRAINT fk_voucher_code_reserved_order FOREIGN KEY (reserved_order_id) REFERENCES shop_order(id);

INSERT INTO spec_fulfillment_method (spec_id, method_id, price_delta_override, manual_stock_mode, manual_stock_qty,
    is_active, sort_order, description_override, fields_override, daily_limit, total_limit, allow_backorder,
    upstream_channel_id, upstream_sku_id, upstream_product_id, max_cost_price)
SELECT old.spec_id, auto.id, old.price_delta_override, old.manual_stock_mode, old.manual_stock_qty, 1, old.sort_order,
    old.description_override, old.fields_override, old.daily_limit, old.total_limit, 0,
    old.upstream_channel_id, old.upstream_sku_id, old.upstream_product_id, old.max_cost_price
FROM spec_fulfillment_method old
JOIN fulfillment_method upstream ON upstream.id = old.method_id AND upstream.type = 'UPSTREAM_API'
JOIN fulfillment_method auto ON auto.builtin_code = 'AUTO_CARD' AND auto.type = 'VOUCHER'
LEFT JOIN spec_fulfillment_method existing ON existing.spec_id = old.spec_id AND existing.method_id = auto.id
WHERE old.is_active = 1 AND existing.spec_id IS NULL;

UPDATE spec_fulfillment_method hybrid
JOIN fulfillment_method auto ON auto.id = hybrid.method_id AND auto.builtin_code = 'AUTO_CARD'
JOIN spec_fulfillment_method old ON old.spec_id = hybrid.spec_id
JOIN fulfillment_method upstream ON upstream.id = old.method_id AND upstream.type = 'UPSTREAM_API'
SET hybrid.price_delta_override = old.price_delta_override, hybrid.description_override = old.description_override,
    hybrid.fields_override = old.fields_override, hybrid.daily_limit = old.daily_limit, hybrid.total_limit = old.total_limit,
    hybrid.allow_backorder = 0, hybrid.upstream_channel_id = old.upstream_channel_id,
    hybrid.upstream_sku_id = old.upstream_sku_id, hybrid.upstream_product_id = old.upstream_product_id,
    hybrid.max_cost_price = old.max_cost_price, hybrid.is_active = 1
WHERE old.is_active = 1;

UPDATE spec_fulfillment_method old
JOIN fulfillment_method upstream ON upstream.id = old.method_id AND upstream.type = 'UPSTREAM_API'
SET old.is_active = 0 WHERE old.is_active = 1;

INSERT INTO voucher_pool (spec_id, name, low_stock_threshold, status, created_at, updated_at)
SELECT DISTINCT sfm.spec_id, CONCAT(ps.name, ' 卡密池'), 5, 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)
FROM spec_fulfillment_method sfm
JOIN fulfillment_method fm ON fm.id = sfm.method_id AND fm.builtin_code = 'AUTO_CARD'
JOIN product_spec ps ON ps.id = sfm.spec_id
LEFT JOIN voucher_pool vp ON vp.spec_id = sfm.spec_id
WHERE sfm.is_active = 1 AND vp.id IS NULL;
