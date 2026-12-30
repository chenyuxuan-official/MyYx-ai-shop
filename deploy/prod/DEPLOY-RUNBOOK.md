# M3-B1 生产部署运行手册

本文只描述公开代码仓部署步骤，所有密钥在 VPS 本机维护，不提交仓库。生产目标为 Ubuntu 24.04、2 核 2GB RAM，并要求启用至少 2GB Swap。本站使用 Compose 内 `nginx:1.27-alpine` 容器监听 9444，绝不改动宿主机 443、80、9443、11443 或其他容器服务。

## 1. 主机体检与端口

```bash
sudo bash deploy/prod/scripts/check-host.sh
free -h
swapon --show
```

脚本只读检查内存、Swap、Docker 与端口，并要求 9444 未被占用。9443/11443 即使已有服务也只记录，不修改。若 Swap 小于 2GiB，按主机运维规范补齐后再部署。

## 2. Cloudflare 与证书

在 Cloudflare DNS 创建两个橙云记录，分别指向 VPS 的 A/AAAA 记录。

- `shop.example.com`
- `shop-admin.example.com`

管理端使用与顾客端平级的一级子域名，便于 Cloudflare 免费证书覆盖。SSL/TLS 选择 **Full (strict)**。创建一条 Origin Rule，匹配这两个主机名，将回源端口改写为 **9444**。将 Origin CA 证书和私钥放入 `deploy/prod/ssl/`，并从模板复制配置：

```bash
cp deploy/prod/nginx/mayou-shop.conf.template deploy/prod/nginx/mayou-shop.conf
```

将证书文件放入 `deploy/prod/ssl/` 后，部署前复核 Cloudflare 官方 IPv4/IPv6 网段。发信记录中的 DKIM TXT、SPF CNAME、DMARC TXT 与根域 MX 必须保持灰云 DNS-only，不能代理邮件记录。

## 3. 前端构建与 Nginx 配置

```bash
bash deploy/prod/build-frontends.sh /srv/mayouye-shop/deploy/prod/dist
```

Nginx 容器托管 `web-store` 与 `web-admin` 静态文件，并在容器网络内将 `/api/` 反代到 `backend:8080`。两端分别屏蔽不应公开的管理 API 与回调 API。

## 4. 生产变量与启动

```bash
cd /srv/mayouye-shop
# env.prod.example 仅作变量参考，初始化脚本会生成新的随机密钥
bash deploy/prod/init-secrets.sh deploy/prod/.env.prod
# 手工填写新轮换的生产专用 RESEND_API_KEY、ZPay PID/KEY
# 检查真实 SHOP_CALLBACK_BASE_URL、RESEND_FROM_EMAIL 与域名一致
chmod 600 deploy/prod/.env.prod

ENV_FILE=.env.prod docker compose --env-file deploy/prod/.env.prod -f deploy/prod/docker-compose.prod.yml config
ENV_FILE=.env.prod docker compose --env-file deploy/prod/.env.prod -f deploy/prod/docker-compose.prod.yml up -d --build
ENV_FILE=.env.prod docker compose --env-file deploy/prod/.env.prod -f deploy/prod/docker-compose.prod.yml exec nginx nginx -t
```

后端绑定 `127.0.0.1:18080` 供本机排障，公网入口仅为 Nginx 容器的 9444。MySQL、Redis 仅在 internal 网络，backend 同时接入 internal 与 egress 访问 ZPay/Resend。四容器硬限额合计 928MiB。

## 5. 上线后自检与发版

每次发版显式记录并核对 `IMAGE_TAG`，再执行 Compose 配置检查与启动。不要使用未核验的 floating tag。

```bash
export IMAGE_TAG=<已验收镜像标签>
ENV_FILE=.env.prod docker compose --env-file deploy/prod/.env.prod -f deploy/prod/docker-compose.prod.yml ps
ENV_FILE=.env.prod docker compose --env-file deploy/prod/.env.prod -f deploy/prod/docker-compose.prod.yml logs --tail=100 backend nginx
curl -fsS https://shop.example.com/
curl -fsS https://shop.example.com/api/health
```

核对浏览器端下单、支付回调、发信和上传。Resend 必须使用新轮换的生产 Key。不要把响应中的订单数据、密钥或日志复制到公开仓库。

## 6. 备份与回滚

每天定时执行，建议 root cron 或 systemd timer，备份目录放在 VPS 本地并按需复制到受控私有位置。

```bash
cd /srv/mayouye-shop
BACKUP_ROOT=/var/backups/mayouye-shop RETENTION_DAYS=14 bash deploy/prod/scripts/backup.sh
bash deploy/prod/scripts/rollback.sh <previous-image-tag>
```

回滚脚本先用 `docker image inspect` 确认镜像存在，再启动指定标签。回滚不会触碰宿主机其他端口服务或数据库数据。数据库迁移回退需由 Backend/Tech Lead 单独审批和执行。
