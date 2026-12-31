ALTER TABLE admin_user
    ADD COLUMN totp_bound_at DATETIME(3) NULL,
    ADD COLUMN totp_last_used_step BIGINT NULL;

CREATE TABLE admin_totp_recovery_code (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    admin_id BIGINT UNSIGNED NOT NULL,
    code_hash CHAR(64) NOT NULL,
    used_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_admin_totp_recovery_code (admin_id, code_hash),
    KEY idx_admin_totp_rc_admin_used (admin_id, used_at),
    CONSTRAINT fk_admin_totp_recovery_admin FOREIGN KEY (admin_id) REFERENCES admin_user(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
