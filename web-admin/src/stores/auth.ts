import { reactive } from 'vue';
import type { AdminHealthVO, AdminProfileVO } from '@shop/api-types';
import { getAdminHealth, getAdminMe, getDashboardSummary } from '../api/admin';
import { ApiError } from '../api/client';
import { currentRoute, navigateTo } from '../router';

export interface AuthState {
  bootstrapped: boolean;
  authenticated: boolean;
  totpRequired: boolean;
  admin: AdminProfileVO | null;
  health: AdminHealthVO | null;
  pendingAttentionCount: number;
  topbarLoading: boolean;
}

export const authState = reactive<AuthState>({
  bootstrapped: false,
  authenticated: false,
  totpRequired: false,
  admin: null,
  health: null,
  pendingAttentionCount: 0,
  topbarLoading: false,
});

export async function refreshTopbarStatus(): Promise<void> {
  if (!authState.authenticated) return;
  authState.topbarLoading = true;
  try {
    const [healthRes, summaryRes] = await Promise.allSettled([
      getAdminHealth(),
      getDashboardSummary(),
    ]);
    if (healthRes.status === 'fulfilled') {
      authState.health = healthRes.value;
    }
    if (summaryRes.status === 'fulfilled') {
      authState.pendingAttentionCount = summaryRes.value.pendingAttentionCount ?? 0;
    }
  } finally {
    authState.topbarLoading = false;
  }
}

export async function initAdminSession(): Promise<void> {
  try {
    const profile = await getAdminMe(true);
    authState.admin = profile;
    authState.authenticated = true;
    authState.totpRequired = false;
    if (currentRoute.value.name === 'login') {
      navigateTo('/dashboard', { replace: true });
    }
    void refreshTopbarStatus();
  } catch (err) {
    authState.authenticated = false;
    authState.admin = null;
    if (err instanceof ApiError && err.code === 20002) {
      authState.totpRequired = true;
      navigateTo('/login', { replace: true, query: { step: 'totp' } });
    } else {
      authState.totpRequired = false;
      if (currentRoute.value.name !== 'login') {
        navigateTo('/login', { replace: true });
      }
    }
  } finally {
    authState.bootstrapped = true;
  }
}

export function setAuthenticatedAdmin(profile: AdminProfileVO): void {
  authState.admin = profile;
  authState.authenticated = true;
  authState.totpRequired = false;
  authState.bootstrapped = true;
  void refreshTopbarStatus();
}

export async function refreshAdminProfile(): Promise<AdminProfileVO | null> {
  if (!authState.authenticated) return null;
  try {
    const profile = await getAdminMe(true);
    authState.admin = profile;
    return profile;
  } catch {
    return null;
  }
}

export function markTotpRequired(): void {
  authState.authenticated = false;
  authState.totpRequired = true;
  if (currentRoute.value.name !== 'login') {
    navigateTo('/login', { replace: true, query: { step: 'totp' } });
  }
}

export function clearAdminSession(redirectToLogin = true): void {
  authState.authenticated = false;
  authState.totpRequired = false;
  authState.admin = null;
  authState.health = null;
  authState.pendingAttentionCount = 0;
  if (redirectToLogin && currentRoute.value.name !== 'login') {
    navigateTo('/login', { replace: true });
  }
}
