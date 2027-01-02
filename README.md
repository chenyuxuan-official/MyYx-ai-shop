# 麻油夜宵AI小铺（mayou-ai-shop）

模块化单体架构的 AI 数字化商品自助发卡与人工代充商城（Java 21 LTS + Spring Boot 3 + MySQL 8 + Redis 7 + React + Vue 3）。

## 核心能力

- **交易与站内收银台**：游客极速下单（邮箱 6 位 OTP 验证码 + `HttpOnly` 订单凭证 Cookie + 跨设备邮箱找回）、ZPay 聚合支付（`MAPI` 站内离线支付宝/微信二维码收银台 + 异步回调主路径 + 5s 冷却主动查单兜底 + 人工静态收款码备用开关）与 Resend 自动交付邮件。
- **混合自动发卡与人工代充**：商品支持「自动发卡 / 人工代充」二选一；自动发卡支持纯本地卡密池（含允许 0 库存接单 + 补货 FIFO 自动/手动补发）与绑定通用 Dujiao-Next 协议上游的**混合自动发卡**（本地卡密池优先 + 60s 租约软锁 + 事务外 `card_status` 发前防废卡复检 + 坏卡自动作废跳过 + 空池无缝回退上游实时拉卡与最高进货价熔断）。
- **站内直充 `/redeem` 与 V8 出卡台账**：支持买家站内 3 步验卡直充代理（`sessionJson` 仅内存瞬时转发，零落库零日志），管理端内置上游出卡台账（核销状态同步、按需审计显密、实检幂等回收至本地池与防公式注入 CSV 导出）。
- **安全与告警护栏**：AES-256-GCM 密文与 HMAC-SHA256 盲索引、管理员 `admin_session` Cookie + TOTP 2FA 及恢复码、上游低余额/涨价熔断/坏卡拦截告警、ZPay 手续费余额不足与通道连续拒单店主异步告警邮件。

## 目录结构

- `server/`：Java 21 / Spring Boot 3 / Maven 5 模块后端
  - `shop-common`：统一响应结构、错误码、Jackson 契约配置（`BIGINT` 序列化为 `string`、UTC ISO-8601）
  - `shop-infra`：AES-256-GCM 加密、HMAC 盲索引、Redis 原子限流、可靠 Outbox 调度器、通用 Dujiao-Next 协议客户端、Resend 发信与 TraceId 过滤器
  - `shop-payment-gateway`：聚合支付渠道适配器（ZPay / Mock）与异常分类脱敏
  - `shop-core`：商品目录、库存、订单、支付确认、混合/上游履约、站内直充代理、管理端与站点配置领域服务
  - `shop-app`：REST 控制器、生产安全启动守卫、Flyway 迁移（`V1`~`V9`）、真库并发集成测试与 OpenAPI 自动导出
- `packages/api-types/`：由后端 `openapi.json` 自动生成的 TypeScript 契约类型（零手写 DTO）
- `web-store/`：顾客端（React + TypeScript + Vite，深夜食堂暖金主题）
- `web-admin/`：管理后台（Vue 3 + Element Plus + TypeScript + Vite，暖金奶油浅色台）
- `deploy/prod/`：轻量 Docker Compose 生产编排（MySQL / Redis / Backend / Nginx，支持与宿主机共存部署）、`env.prod.example` 与运维 Runbook
- `scripts/` 与 `.githooks/`：全量构建校验与公开仓防泄密机械钩子

## 环境要求

- **JDK**：Java 21 LTS（可通过环境变量 `JAVA_HOME` 或 `SHOP_JDK21_HOME` 指定）
- **Node.js**：Node 22 LTS + `pnpm` 10
- **数据库与缓存**：MySQL 8 + Redis 7（本地运行配置见 `.env.example`）

## 快速开始

1. 复制环境变量模板并在本机填写（严禁将真实 `.env` 或密钥提交至 Git）：
   ```powershell
   Copy-Item .env.example .env
   ```
2. 启用仓库级防泄密 Git 钩子并校验 GitHub noreply 提交身份：
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/install-git-hooks.ps1
   ```
3. 执行后端真库测试、OpenAPI 同步、双前端构建与防泄密检查：
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-all.ps1
   ```

## 安全与推送前审计

本仓默认启用 `.githooks/pre-commit` 与 `.githooks/pre-push` 机械拦截（阻断个人邮箱、密钥、真实上游域名、本机绝对路径与敏感文件）。推送前可手动运行全历史审计：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/check-public-push.ps1 -Target AllHistory -StrictPublic -Audit
```
