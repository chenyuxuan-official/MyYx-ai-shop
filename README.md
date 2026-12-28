# 麻油夜宵AI小铺（mayou-ai-shop）

模块化单体架构的 AI 数字化商品自助发卡与人工代充商城（Java 21 + MySQL 8 + Redis + React + Vue 3）。

## 目录结构

- `server/`：Java 21 / Spring Boot 3 / Maven 5 模块后端
  - `shop-common`：统一响应结构、错误码、Jackson 契约配置
  - `shop-infra`：AES-256-GCM 加密、HMAC 盲索引、TraceId 过滤器
  - `shop-payment-gateway`：第三方聚合支付渠道适配器与 Mock 网关
  - `shop-core`：核心交易、目录、站点配置与支付回调领域服务
  - `shop-app`：Spring Boot 启动入口、REST 控制器、Flyway 迁移与 OpenAPI 导出
- `packages/api-types/`：由后端 OpenAPI 规范自动生成的 TypeScript 契约类型
- `web-store/`：用户端（React + TypeScript + Vite）
- `web-admin/`：管理后台（Vue 3 + TypeScript + Vite）
- `scripts/`：本地全量构建验证、Git 钩子安装与推送前隐私/密钥机械扫描脚本
- `.githooks/`：受控 `pre-commit` / `pre-push` 防泄密钩子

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
3. 执行后端测试、OpenAPI 同步、前端构建与防泄密检查：
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-all.ps1
   ```

## 安全与推送前审计

本仓默认启用 `.githooks/pre-commit` 与 `.githooks/pre-push` 机械拦截（阻断个人邮箱、密钥、本机绝对路径与敏感文件）。推送前可手动运行全历史审计：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/check-public-push.ps1 -Target AllHistory -StrictPublic -Audit
```
