#!/usr/bin/env bash
set -Eeuo pipefail
FILE="${1:-.env.prod}"
if [[ -e "$FILE" ]]; then echo "Refusing to overwrite $FILE" >&2; exit 1; fi
umask 077
random_hex() { openssl rand -hex 32; }
random_secret() { openssl rand -hex 32; }
cat > "$FILE" <<EOF
SPRING_PROFILES_ACTIVE=prod
BACKEND_PORT=18080
NGINX_HTTPS_PORT=9444
SHOP_DB_NAME=mayou_shop
SHOP_DB_USERNAME=shop_user
SHOP_DB_PASSWORD=$(random_secret)
MYSQL_ROOT_PASSWORD=$(random_secret)
SHOP_REDIS_PASSWORD=$(random_secret)
APP_CRYPTO_MASTER_KEY=$(random_hex)
APP_CRYPTO_KEY_VERSION=1
APP_HASH_PEPPER=$(random_hex)
APP_ORDER_COOKIE_SECRET=$(random_secret)
SHOP_COOKIE_SECURE=true
SHOP_REDIS_ENABLED=true
SHOP_FLYWAY_ENABLED=true
SHOP_DB_MAX_POOL_SIZE=8
SHOP_DB_MIN_IDLE=1
SHOP_OUTBOX_SCHEDULING_ENABLED=true
SHOP_STORAGE_LOCAL_ROOT=/var/lib/shop/uploads
SHOP_PAYMENT_MOCK_ENABLED=false
SHOP_CALLBACK_BASE_URL=https://shop.example.com
SHOP_ZPAY_GATEWAY_BASE_URL=https://zpayz.cn
SHOP_ZPAY_PID=REPLACE_ME_ZPAY_PID
SHOP_ZPAY_KEY=REPLACE_ME_ZPAY_KEY
SHOP_ZPAY_CID=
SHOP_ZPAY_CHECKOUT_MODE=MAPI
SHOP_ZPAY_ORIGINAL_REFUND_ENABLED=false
SHOP_MAIL_PROVIDER=resend
SHOP_MAIL_RESEND_BASE_URL=https://api.resend.com
RESEND_API_KEY=REPLACE_ME_NEW_PRODUCTION_RESEND_API_KEY
RESEND_FROM_EMAIL=noreply@mail.example.com
SHOP_DEMO_SEED_ENABLED=false
# 首次启动可选引导管理员，成功后立即删除以下两项环境变量
# SHOP_BOOTSTRAP_ADMIN_USERNAME=admin
# SHOP_BOOTSTRAP_ADMIN_PASSWORD=REPLACE_ME_STRONG_PASSWORD
EOF
chmod 600 "$FILE"
echo "Generated $FILE. Fill ZPay credentials and a newly rotated production RESEND_API_KEY before startup."
