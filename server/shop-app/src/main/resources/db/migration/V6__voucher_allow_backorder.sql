ALTER TABLE spec_fulfillment_method
    ADD COLUMN allow_backorder TINYINT NOT NULL DEFAULT 0 AFTER total_limit;

ALTER TABLE shop_order
    ADD KEY idx_order_spec_backorder_fifo (spec_id, payment_status, fulfillment_type, fulfillment_status, paid_at, id);