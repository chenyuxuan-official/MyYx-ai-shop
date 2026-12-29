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
  badge?: boolean;
}

const navGroups: Array<{ group: string; items: NavItem[] }> = [
  {
    group: '高频运营',
    items: [
      { path: '/dashboard', label: '运营总览', shortLabel: '总览', badge: true },
      { path: '/orders', label: '订单管理', shortLabel: '订单' },
      { path: '/vouchers', label: '卡密库存池', shortLabel: '卡密' },
    ],
  },
  {
    group: '商品管理',
    items: [{ path: '/catalog', label: '商品管理', shortLabel: '商品' }],
  },
  {
    group: '渠道与运维',
    items: [
      { path: '/settings/payments', label: '支付配置', shortLabel: '支付' },
      { path: '/settings/site', label: '站点配置', shortLabel: '站点' },
      { path: '/ops/refunds', label: '退款与运维', shortLabel: '运维' },
    ],
  },
];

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
    <el-aside :width="collapsed ? '68px' : '220px'" class="admin-aside">
      <div class="aside-brand" @click="navigateTo('/dashboard')">
        <span class="brand-mark">麻</span>
        <div v-if="!collapsed" class="brand-text">
          <div class="brand-name">麻油夜宵AI小铺</div>
          <div class="brand-sub">Admin Console</div>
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
            :class="{ 'is-active': currentRoute.menuKey === item.path }"
            :title="item.label"
            @click="handleMenuSelect(item.path)"
          >
            <span class="nav-item-label">{{ collapsed ? item.shortLabel : item.label }}</span>
            <span
              v-if="item.badge && authState.pendingAttentionCount > 0"
              class="nav-badge"
            >
              {{ authState.pendingAttentionCount > 99 ? '99+' : authState.pendingAttentionCount }}
            </span>
          </button>
        </div>
      </nav>

      <div class="aside-footer">
        <el-button text size="small" class="collapse-btn" @click="collapsed = !collapsed">
          {{ collapsed ? '展开' : '折叠导航' }}
        </el-button>
      </div>
    </el-aside>

    <el-container class="admin-body">
      <el-header class="admin-topbar">
        <div class="topbar-left">
          <h1 class="page-heading">{{ currentRoute.title }}</h1>
        </div>

        <div class="topbar-right">
          <button
            type="button"
            class="topbar-pill"
            :class="{ 'has-alert': authState.pendingAttentionCount > 0 }"
            @click="navigateTo('/dashboard')"
          >
            <span>待处理异常</span>
            <strong class="pill-count">{{ authState.pendingAttentionCount }}</strong>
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
            <el-button size="small" plain>
              {{ authState.admin?.username ?? '管理员' }} ▾
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>
                  账号：{{ authState.admin?.username ?? '-' }}
                </el-dropdown-item>
                <el-dropdown-item divided @click="handleLogout">
                  退出当前设备
                </el-dropdown-item>
                <el-dropdown-item @click="handleLogoutAll">
                  <span style="color: #d93025">强制下线全部设备</span>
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
  background: #f3f5f8;
}

.admin-aside {
  position: sticky;
  top: 0;
  align-self: flex-start;
  height: 100vh;
  flex-shrink: 0;
  background: #141923;
  color: #e5eaf3;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  transition: width 0.2s ease;
  border-right: 1px solid #1f2735;
}

.aside-brand {
  height: 58px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 16px;
  border-bottom: 1px solid #222b3a;
  cursor: pointer;
}

.brand-mark {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: linear-gradient(135deg, #f59e0b, #d97706);
  color: #141923;
  font-weight: 800;
  font-size: 16px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.brand-name {
  font-size: 14px;
  font-weight: 700;
  color: #f8fafc;
  line-height: 1.2;
}

.brand-sub {
  font-size: 11px;
  color: #94a3b8;
  margin-top: 2px;
}

.aside-nav {
  flex: 1;
  padding: 12px 10px;
  overflow-y: auto;
}

.nav-group {
  margin-bottom: 14px;
}

.nav-group-title {
  font-size: 11px;
  color: #64748b;
  padding: 4px 10px 6px;
  letter-spacing: 0.04em;
}

.nav-item {
  width: 100%;
  border: none;
  background: transparent;
  color: #cbd5e1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 12px;
  border-radius: 8px;
  font-size: 13px;
  cursor: pointer;
  margin-bottom: 4px;
  text-align: left;
  transition: background 0.15s ease, color 0.15s ease;
}

.nav-item:hover {
  background: #1e2636;
  color: #ffffff;
}

.nav-item.is-active {
  background: #2563eb;
  color: #ffffff;
  font-weight: 600;
}

.nav-badge {
  min-width: 20px;
  height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  background: #ef4444;
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.aside-footer {
  flex-shrink: 0;
  padding: 10px;
  border-top: 1px solid #222b3a;
  text-align: center;
}

.collapse-btn {
  color: #94a3b8;
  width: 100%;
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
  height: 58px;
  background: #ffffff;
  border-bottom: 1px solid #e5e7eb;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
  gap: 16px;
}

.page-heading {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: #0f172a;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.topbar-pill {
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  color: #334155;
  border-radius: 999px;
  padding: 5px 12px;
  font-size: 12px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}

.topbar-pill:hover {
  border-color: #cbd5e1;
  background: #f1f5f9;
}

.topbar-pill.has-alert {
  border-color: #fecaca;
  background: #fef2f2;
  color: #b91c1c;
}

.pill-count {
  font-weight: 700;
}

.health-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
}

.health-dot.is-up {
  background: #16a34a;
}

.health-dot.is-degraded {
  background: #f59e0b;
}

.health-dot.is-down {
  background: #dc2626;
}

.health-dot.is-unknown {
  background: #94a3b8;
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
