<script setup lang="ts">
import { computed, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { logoutAdmin, logoutAllAdmin } from '../api/admin';
import { getErrorMessage } from '../api/client';
import { currentRoute, navigateTo } from '../router';
import { authState, clearAdminSession, refreshTopbarStatus } from '../stores/auth';

const collapsed = ref(false);

interface NavItem {
  path: string;
  label: string;
  shortLabel: string;
  icon:
    | 'dashboard'
    | 'orders'
    | 'catalog'
    | 'vouchers'
    | 'upstream'
    | 'payments'
    | 'site'
    | 'security'
    | 'ops';
  badge?: boolean;
}

const navGroups: Array<{ group: string; items: NavItem[] }> = [
  {
    group: '高频运营',
    items: [
      { path: '/dashboard', label: '运营总览', shortLabel: '总览', icon: 'dashboard', badge: true },
      { path: '/orders', label: '订单管理', shortLabel: '订单', icon: 'orders' },
    ],
  },
  {
    group: '商品管理',
    items: [
      { path: '/catalog', label: '商品与分类', shortLabel: '商品', icon: 'catalog' },
      { path: '/vouchers', label: '卡密管理', shortLabel: '卡密', icon: 'vouchers' },
    ],
  },
  {
    group: '渠道与运维',
    items: [
      { path: '/settings/upstream', label: '上游渠道', shortLabel: '上游', icon: 'upstream' },
      { path: '/settings/payments', label: '支付配置', shortLabel: '支付', icon: 'payments' },
      { path: '/settings/site', label: '站点配置', shortLabel: '站点', icon: 'site' },
      { path: '/settings/security', label: '安全设置', shortLabel: '安全', icon: 'security' },
      { path: '/ops/refunds', label: '退款与运维', shortLabel: '运维', icon: 'ops' },
    ],
  },
];

const currentGroupName = computed(() => {
  const activeKey = currentRoute.value.menuKey;
  for (const group of navGroups) {
    if (group.items.some((item) => item.path === activeKey)) {
      return group.group;
    }
  }
  return '工作台';
});

const healthDotClass = computed(() => {
  const status = authState.health?.status;
  if (status === 'UP' || status === 'OK') return 'is-up';
  if (status === 'DEGRADED') return 'is-degraded';
  if (status === 'DOWN') return 'is-down';
  return 'is-unknown';
});

const healthLabel = computed(() => {
  const status = authState.health?.status;
  if (status === 'UP' || status === 'OK') return '系统正常';
  if (status === 'DEGRADED') return '服务降级';
  if (status === 'DOWN') return '服务异常';
  return '状态未知';
});

function handleMenuSelect(path: string): void {
  navigateTo(path);
}

async function handleLogout(): Promise<void> {
  try {
    await logoutAdmin();
    ElMessage.success('已退出当前设备');
  } catch (err) {
    ElMessage.warning(getErrorMessage(err, '退出登录时出现异常，已清理本地视图'));
  } finally {
    clearAdminSession(true);
  }
}

async function handleLogoutAll(): Promise<void> {
  try {
    await ElMessageBox.confirm(
      '将强制吊销当前管理员在全部设备上的登录会话，包括本设备。确认继续？',
      '强制下线全部设备',
      {
        type: 'warning',
        confirmButtonText: '确认下线全部',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }

  try {
    const res = await logoutAllAdmin();
    ElMessage.success(`已吊销 ${res.revokedSessions ?? 0} 个活跃会话`);
    clearAdminSession(true);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '全部登出失败'));
  }
}
</script>

<template>
  <el-container class="admin-shell">
    <el-aside :width="collapsed ? '68px' : '224px'" class="admin-aside">
      <div class="aside-brand" @click="navigateTo('/dashboard')">
        <span class="brand-mark">宵</span>
        <div v-if="!collapsed" class="brand-text">
          <div class="brand-name">麻油夜宵AI小铺</div>
          <div class="brand-sub">管理后台</div>
        </div>
      </div>

      <nav class="aside-nav">
        <div v-for="group in navGroups" :key="group.group" class="nav-group">
          <div v-if="!collapsed" class="nav-group-title">{{ group.group }}</div>
          <button
            v-for="item in group.items"
            :key="item.path"
            type="button"
            class="nav-item"
            :class="{ 'is-active': currentRoute.menuKey === item.path, 'is-collapsed': collapsed }"
            :title="item.label"
            @click="handleMenuSelect(item.path)"
          >
            <span class="nav-item-left">
              <svg
                v-if="item.icon === 'dashboard'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <rect x="3" y="3" width="7" height="7" rx="1.5" />
                <rect x="14" y="3" width="7" height="7" rx="1.5" />
                <rect x="3" y="14" width="7" height="7" rx="1.5" />
                <rect x="14" y="14" width="7" height="7" rx="1.5" />
              </svg>
              <svg
                v-else-if="item.icon === 'orders'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <path d="M9 5H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2" />
                <rect x="9" y="3" width="6" height="4" rx="1" />
                <path d="M9 12h6M9 16h4" />
              </svg>
              <svg
                v-else-if="item.icon === 'catalog'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <path d="M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z" />
                <polyline points="3.27 6.96 12 12.01 20.73 6.96" />
                <line x1="12" y1="22.08" x2="12" y2="12" />
              </svg>
              <svg
                v-else-if="item.icon === 'vouchers'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <rect x="2" y="5" width="20" height="14" rx="2" />
                <line x1="2" y1="10" x2="22" y2="10" />
                <line x1="6" y1="15" x2="10" y2="15" />
              </svg>
              <svg
                v-else-if="item.icon === 'upstream'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <path d="M12 2L2 7l10 5 10-5-10-5z" />
                <path d="M2 17l10 5 10-5" />
                <path d="M2 12l10 5 10-5" />
              </svg>
              <svg
                v-else-if="item.icon === 'payments'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <path d="M12 2v20M17 5H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6" />
              </svg>
              <svg
                v-else-if="item.icon === 'site'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <circle cx="12" cy="12" r="3" />
                <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.26.6.85 1 1.51 1H21a2 2 0 0 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z" />
              </svg>
              <svg
                v-else-if="item.icon === 'security'"
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <rect x="4" y="11" width="16" height="10" rx="2" />
                <path d="M8 11V7a4 4 0 0 1 8 0v4" />
                <circle cx="12" cy="16" r="1" />
              </svg>
              <svg
                v-else
                class="nav-icon"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
              >
                <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" />
              </svg>
              <span v-if="!collapsed" class="nav-item-label">{{ item.label }}</span>
            </span>
            <span
              v-if="item.badge && authState.pendingAttentionCount > 0"
              class="nav-badge mono-text"
            >
              {{ authState.pendingAttentionCount > 99 ? '99+' : authState.pendingAttentionCount }}
            </span>
          </button>
        </div>
      </nav>

      <div class="aside-footer">
        <button type="button" class="collapse-btn" @click="collapsed = !collapsed">
          {{ collapsed ? '展开' : '收起侧栏' }}
        </button>
      </div>
    </el-aside>

    <el-container class="admin-body">
      <el-header class="admin-topbar">
        <div class="topbar-left">
          <span class="crumb-group">{{ currentGroupName }}</span>
          <span class="crumb-sep">/</span>
          <h1 class="page-heading">{{ currentRoute.title }}</h1>
        </div>

        <div class="topbar-right">
          <button
            type="button"
            class="topbar-pill"
            :class="{ 'has-alert': authState.pendingAttentionCount > 0 }"
            @click="navigateTo('/dashboard')"
          >
            <span
              v-if="authState.pendingAttentionCount > 0"
              class="health-dot is-down"
            />
            <span>待处理异常</span>
            <strong class="pill-count mono-text">{{ authState.pendingAttentionCount }}</strong>
          </button>

          <button
            type="button"
            class="topbar-pill"
            title="点击查看系统健康与运维详情"
            @click="navigateTo('/ops/refunds', { query: { tab: 'health' } })"
          >
            <span class="health-dot" :class="healthDotClass" />
            <span>{{ healthLabel }}</span>
          </button>

          <el-button
            size="small"
            :loading="authState.topbarLoading"
            @click="refreshTopbarStatus"
          >
            刷新
          </el-button>

          <el-dropdown trigger="click">
            <button type="button" class="avatar-pill">
              <span class="avatar-dot">店</span>
              <span>{{ authState.admin?.username ?? '管理员' }} ▾</span>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>
                  账号：{{ authState.admin?.username ?? '-' }}
                </el-dropdown-item>
                <el-dropdown-item divided @click="navigateTo('/settings/security')">
                  安全设置（2FA：{{ authState.admin?.totpEnabled ? '已开启' : '未开启' }}）
                </el-dropdown-item>
                <el-dropdown-item divided @click="handleLogout">
                  退出当前设备
                </el-dropdown-item>
                <el-dropdown-item @click="handleLogoutAll">
                  <span style="color: #dc2626">强制下线全部设备</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <el-main class="admin-content">
        <slot />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.admin-shell {
  min-height: 100vh;
  background: var(--admin-bg-canvas);
}

.admin-aside {
  position: sticky;
  top: 0;
  align-self: flex-start;
  height: 100vh;
  flex-shrink: 0;
  background: var(--admin-bg-aside);
  color: var(--admin-text-primary);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  transition: width 0.2s ease;
  border-right: 1px solid var(--admin-border);
}

.aside-brand {
  height: 60px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 0 16px;
  border-bottom: 1px solid var(--admin-border);
  cursor: pointer;
}

.brand-mark {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: linear-gradient(145deg, #26221e, #141210);
  border: 1px solid rgba(229, 169, 60, 0.35);
  color: #f0b854;
  font-weight: 800;
  font-size: 17px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  box-shadow: 0 2px 6px rgba(28, 25, 23, 0.16);
}

.brand-text {
  min-width: 0;
}

.brand-name {
  font-size: 14px;
  font-weight: 700;
  color: var(--admin-text-primary);
  line-height: 1.2;
  white-space: nowrap;
}

.brand-sub {
  font-size: 11px;
  color: var(--admin-text-muted);
  margin-top: 2px;
}

.aside-nav {
  flex: 1;
  padding: 16px 12px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.nav-group {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.nav-group-title {
  font-size: 11px;
  font-weight: 600;
  color: var(--admin-text-muted);
  padding: 0 10px 6px;
  letter-spacing: 0.04em;
}

.nav-item {
  width: 100%;
  border: none;
  background: transparent;
  color: var(--admin-text-secondary);
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 36px;
  padding: 0 10px;
  border-radius: 9px;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  text-align: left;
  position: relative;
  transition: background 0.15s ease, color 0.15s ease;
}

.nav-item.is-collapsed {
  justify-content: center;
  padding: 0;
}

.nav-item-left {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.nav-icon {
  width: 16px;
  height: 16px;
  color: var(--admin-text-muted);
  flex-shrink: 0;
}

.nav-item:hover {
  background: var(--admin-bg-hover);
  color: var(--admin-text-primary);
}

.nav-item.is-active {
  background: var(--admin-bg-surface);
  color: var(--admin-text-primary);
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(28, 25, 23, 0.07), inset 0 0 0 1px var(--admin-border);
}

.nav-item.is-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--admin-accent);
}

.nav-item.is-active .nav-icon {
  color: var(--admin-accent);
}

.nav-badge {
  min-width: 19px;
  height: 19px;
  padding: 0 6px;
  border-radius: 999px;
  background: #dc2626;
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.aside-footer {
  flex-shrink: 0;
  padding: 12px;
  border-top: 1px solid var(--admin-border);
}

.collapse-btn {
  width: 100%;
  height: 32px;
  border-radius: 8px;
  border: 1px solid var(--admin-border);
  background: var(--admin-bg-surface);
  color: var(--admin-text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease;
}

.collapse-btn:hover {
  background: var(--admin-bg-hover);
  color: var(--admin-text-primary);
}

.admin-body {
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.admin-topbar {
  position: sticky;
  top: 0;
  z-index: 20;
  flex-shrink: 0;
  height: 60px;
  background: rgba(250, 247, 242, 0.94);
  backdrop-filter: blur(8px);
  border-bottom: 1px solid var(--admin-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
  gap: 16px;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.crumb-group {
  font-size: 12px;
  color: var(--admin-text-muted);
  white-space: nowrap;
}

.crumb-sep {
  color: var(--admin-border-strong);
}

.page-heading {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: var(--admin-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.topbar-pill {
  height: 30px;
  border: 1px solid var(--admin-border);
  background: var(--admin-bg-surface);
  color: var(--admin-text-secondary);
  border-radius: 999px;
  padding: 0 11px;
  font-size: 12px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.topbar-pill:hover {
  border-color: var(--admin-border-strong);
  background: var(--admin-bg-subtle);
}

.topbar-pill.has-alert {
  border-color: #fecaca;
  background: #fef2f2;
  color: #b91c1c;
  font-weight: 600;
}

.pill-count {
  font-weight: 700;
}

.health-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
}

.health-dot.is-up {
  background: #198754;
}

.health-dot.is-degraded {
  background: #d97706;
}

.health-dot.is-down {
  background: #dc2626;
}

.health-dot.is-unknown {
  background: #a8a29e;
}

.avatar-pill {
  height: 30px;
  padding: 0 10px 0 6px;
  border-radius: 999px;
  background: var(--admin-bg-surface);
  border: 1px solid var(--admin-border);
  color: var(--admin-text-primary);
  font-size: 12px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  cursor: pointer;
}

.avatar-pill:hover {
  border-color: var(--admin-border-strong);
}

.avatar-dot {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: #1c1917;
  color: #f0b854;
  font-size: 10px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.admin-content {
  padding: 20px 24px 32px;
  min-width: 0;
}

@media (max-width: 900px) {
  .admin-topbar {
    height: auto;
    padding: 10px 16px;
    flex-direction: column;
    align-items: flex-start;
  }

  .admin-content {
    padding: 14px;
  }
}
</style>
