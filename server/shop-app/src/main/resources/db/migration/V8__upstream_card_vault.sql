ALTER TABLE upstream_fulfillment_record
 ADD COLUMN upstream_redeem_stage VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN' AFTER failure_message,
 ADD COLUMN upstream_redeem_email VARCHAR(128) NOT NULL DEFAULT '' AFTER upstream_redeem_stage,
 ADD COLUMN upstream_redeem_note VARCHAR(255) NOT NULL DEFAULT '' AFTER upstream_redeem_email,
 ADD COLUMN upstream_stage_synced_at DATETIME(3) NULL AFTER upstream_redeem_note,
 ADD COLUMN recycled_voucher_id BIGINT UNSIGNED NULL AFTER upstream_stage_synced_at,
 ADD COLUMN recycled_pool_id BIGINT UNSIGNED NULL AFTER recycled_voucher_id,
 ADD COLUMN recycled_at DATETIME(3) NULL AFTER recycled_pool_id,
 ADD COLUMN recycled_by BIGINT UNSIGNED NULL AFTER recycled_at,
 ADD KEY idx_ufr_recycled_at (recycled_at), ADD KEY idx_ufr_redeem_stage (upstream_redeem_stage);
