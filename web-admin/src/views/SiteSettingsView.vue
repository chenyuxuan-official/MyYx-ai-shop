<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { getSiteConfig, updateSiteConfig } from '../api/admin';
import { getErrorMessage } from '../api/client';

const loading = ref(false);
const saving = ref(false);
const upcomingInput = ref('');

const form = reactive({
  siteName: '',
  announcement: '',
  supportTg: '',
  supportWechat: '',
  supportEmail: '',
  supportHours: '',
  ownerAlertEmail: '',
  upcomingBrands: [] as string[],
});

async function loadConfig(): Promise<void> {
  loading.value = true;
  try {
    const cfg = await getSiteConfig();
    form.siteName = cfg.siteName ?? '';
    form.announcement = cfg.announcement ?? '';
    form.supportTg = cfg.supportContact?.tg ?? '';
    form.supportWechat = cfg.supportContact?.wechat ?? '';
    form.supportEmail = cfg.supportContact?.email ?? '';
    form.supportHours = cfg.supportContact?.hours ?? '';
    form.ownerAlertEmail = cfg.ownerAlertEmail ?? '';
    form.upcomingBrands = [...(cfg.upcomingBrands ?? [])];
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '加载站点配置失败'));
  } finally {
    loading.value = false;
  }
}

function addUpcomingBrand(): void {
  const val = upcomingInput.value.trim();
  if (!val) return;
  if (!form.upcomingBrands.includes(val)) {
    form.upcomingBrands.push(val);
  }
  upcomingInput.value = '';
}

function removeUpcomingBrand(tag: string): void {
  form.upcomingBrands = form.upcomingBrands.filter((item) => item !== tag);
}

async function handleSave(): Promise<void> {
  if (!form.siteName.trim()) {
    ElMessage.warning('站点名称不能为空');
    return;
  }
  saving.value = true;
  try {
    await updateSiteConfig({
      siteName: form.siteName.trim(),
      announcement: form.announcement.trim(),
      supportTg: form.supportTg.trim(),
      supportWechat: form.supportWechat.trim(),
      supportEmail: form.supportEmail.trim(),
      supportHours: form.supportHours.trim(),
      ownerAlertEmail: form.ownerAlertEmail.trim(),
      upcomingBrands: form.upcomingBrands,
    });
    ElMessage.success('站点配置已保存并自动刷新缓存');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存站点配置失败'));
  } finally {
    saving.value = false;
  }
}

onMounted(() => {
  void loadConfig();
});
</script>

<template>
  <div class="page-stack">
    <el-card v-loading="loading" shadow="never" class="section-card" style="max-width: 760px">
      <template #header>
        <div class="card-toolbar">
          <span class="card-title">站点基础信息与客服配置</span>
          <el-button size="small" @click="loadConfig">重新加载</el-button>
        </div>
      </template>

      <el-form label-position="top">
        <el-form-item label="站点名称" required>
          <el-input v-model="form.siteName" placeholder="如：麻油夜宵AI小铺" />
        </el-form-item>

        <el-form-item label="顶部公告栏文案">
          <el-input
            v-model="form.announcement"
            type="textarea"
            :rows="2"
            placeholder="展示在用户端页面顶部的营业公告"
          />
        </el-form-item>

        <div class="two-col">
          <el-form-item label="客服 Telegram">
            <el-input v-model="form.supportTg" placeholder="@username" />
          </el-form-item>
          <el-form-item label="客服微信">
            <el-input v-model="form.supportWechat" placeholder="微信号" />
          </el-form-item>
        </div>

        <div class="two-col">
          <el-form-item label="客服邮箱">
            <el-input v-model="form.supportEmail" placeholder="support@example.com" />
          </el-form-item>
          <el-form-item label="客服在线时间">
            <el-input v-model="form.supportHours" placeholder="如：每日 10:00 - 24:00 (UTC+8)" />
          </el-form-item>
        </div>

        <el-form-item label="店主告警邮箱（ownerAlertEmail · 仅后台内部使用）">
          <el-input
            v-model="form.ownerAlertEmail"
            placeholder="alerts@example.com"
          />
          <div class="muted-text" style="margin-top: 4px">
            用于接收上游低余额预警、拉卡失败或涨价熔断等运维告警邮件，绝不对顾客端公开。
          </div>
        </el-form-item>

        <el-form-item label="即将上线品牌预告（upcomingBrands）">
          <div style="display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px">
            <el-tag
              v-for="brand in form.upcomingBrands"
              :key="brand"
              closable
              @close="removeUpcomingBrand(brand)"
            >
              {{ brand }}
            </el-tag>
          </div>
          <div style="display: flex; gap: 8px; width: 100%">
            <el-input
              v-model="upcomingInput"
              placeholder="输入品牌名，如 Gemini / Claude"
              style="max-width: 280px"
              @keyup.enter="addUpcomingBrand"
            />
            <el-button @click="addUpcomingBrand">添加</el-button>
          </div>
        </el-form-item>

        <el-button type="primary" :loading="saving" @click="handleSave">
          保存站点配置
        </el-button>
      </el-form>
    </el-card>
  </div>
</template>

<style scoped>
.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
</style>
