<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import BiDashboardEditor from './BiDashboardEditor.vue'
import BiScreenEditor from './BiScreenEditor.vue'
import { biShareApi } from './bi-share-api.js'
import {
  collectDashboardExportSheets,
  collectScreenExportSheets,
  exportElementToPdf,
  exportElementToPng,
} from './bi-export.js'

const props = defineProps({
  token: { type: String, required: true },
})

const loading = ref(true)
const verifying = ref(false)
const exporting = ref(false)
const state = ref('loading') // 'loading' | 'password' | 'ready' | 'expired' | 'error'
const errorMessage = ref('')
const meta = ref(null)
const content = ref(null)
const password = ref('')
const passwordError = ref('')
const accessToken = ref('')

const screenViewer = ref(null)
const dashViewer = ref(null)

const storageKey = computed(() => `bi_share_access_${props.token}`)
const publicDashData = computed(() => {
  if (!content.value?.dashboard) return null
  const dash = content.value.dashboard
  const chartList = content.value.charts?.length ? content.value.charts : (dash.charts || [])
  return { ...dash, charts: chartList }
})

function queryPublicData(body) {
  return biShareApi.queryPublicChartData(props.token, body, accessToken.value)
}

function queryPublicFieldValues(body) {
  return biShareApi.queryPublicFieldValues(props.token, body, accessToken.value)
}

function formatExpiry(iso) {
  if (!iso) return ''
  return String(iso).replace('T', ' ').slice(0, 19) + ' UTC'
}

async function loadContent(tok) {
  loading.value = true
  try {
    const res = await biShareApi.getPublicContent(props.token, tok)
    content.value = res
    state.value = 'ready'
  } catch (err) {
    if (err?.expired) {
      state.value = 'expired'
      errorMessage.value = err.message || '分享链接已过期'
    } else if (err?.status === 401 || err?.requiresPassword) {
      try { sessionStorage.removeItem(storageKey.value) } catch { /* ignore */ }
      accessToken.value = ''
      state.value = 'password'
    } else {
      state.value = 'error'
      errorMessage.value = err?.message || '分享内容加载失败'
    }
  } finally {
    loading.value = false
  }
}

async function initShare() {
  loading.value = true
  errorMessage.value = ''
  try {
    const info = await biShareApi.getPublicMeta(props.token)
    meta.value = info
    if (info.requiresPassword) {
      let cached = ''
      try { cached = sessionStorage.getItem(storageKey.value) || '' } catch { /* ignore */ }
      if (cached) {
        accessToken.value = cached
        await loadContent(cached)
        return
      }
      state.value = 'password'
      loading.value = false
      return
    }
    await loadContent('')
  } catch (err) {
    loading.value = false
    if (err?.expired) {
      state.value = 'expired'
      errorMessage.value = err.message || '分享链接已过期'
    } else {
      state.value = 'error'
      errorMessage.value = err?.message || '分享链接不存在或已关闭'
    }
  }
}

async function submitPassword() {
  if (!password.value.trim()) {
    passwordError.value = '请输入访问密码'
    return
  }
  verifying.value = true
  passwordError.value = ''
  try {
    const res = await biShareApi.verifyPublicShare(props.token, password.value)
    accessToken.value = res.accessToken || ''
    try { sessionStorage.setItem(storageKey.value, accessToken.value) } catch { /* ignore */ }
    password.value = ''
    await loadContent(accessToken.value)
  } catch (err) {
    passwordError.value = err?.message || '访问密码错误'
  } finally {
    verifying.value = false
  }
}

function refreshData() {
  screenViewer.value?.refresh?.()
  dashViewer.value?.refresh?.()
}

function enterFullscreen() {
  if (content.value?.resourceType === 'SCREEN') {
    screenViewer.value?.fullscreen?.()
  } else {
    dashViewer.value?.toggleFullscreen?.()
  }
}

async function handleExport(kind) {
  const isScreen = content.value?.resourceType === 'SCREEN'
  const viewer = isScreen ? screenViewer.value : dashViewer.value
  const el = viewer?.getExportElement?.()
  const snap = viewer?.getExportSnapshot?.()
  const title = content.value?.name || meta.value?.name || 'bi-share'

  exporting.value = true
  try {
    if (kind === 'excel') {
      const sheets = isScreen ? collectScreenExportSheets(snap) : collectDashboardExportSheets(snap)
      if (!sheets.length) {
        ElMessage.warning('当前视图没有可导出的图表数据')
        return
      }
      await biShareApi.downloadExcelExport({
        url: `/api/public/bi/shares/${encodeURIComponent(props.token)}/export/excel`,
        payload: { title, sheets },
        accessToken: accessToken.value,
        filename: title,
      })
      ElMessage.success('已导出 Excel')
      return
    }
    const opts = isScreen && snap?.config
      ? { width: snap.config.width, height: snap.config.height, resetTransform: true }
      : {}
    if (kind === 'png') {
      await exportElementToPng(el, title, opts)
      ElMessage.success('已导出 PNG 图片')
    } else if (kind === 'pdf') {
      await exportElementToPdf(el, title, opts)
      ElMessage.success('已导出 PDF 文档')
    }
  } catch (err) {
    ElMessage.error(err?.message || '导出失败')
  } finally {
    exporting.value = false
  }
}

onMounted(initShare)
</script>

<template>
  <main class="public-share-shell" v-loading="loading && state === 'loading'">
    <div v-if="state === 'password'" class="gate-screen">
      <form class="gate-card" @submit.prevent="submitPassword">
        <div class="gate-badge">{{ meta?.resourceType === 'SCREEN' ? '数据大屏分享' : '仪表板分享' }}</div>
        <h2>{{ meta?.name || '受保护的分享视图' }}</h2>
        <p class="gate-desc">此分享链接已启用密码保护，请输入访问密码后查看。</p>
        <el-input v-model="password" type="password" show-password placeholder="请输入访问密码" maxlength="64" autofocus />
        <el-alert v-if="passwordError" :title="passwordError" type="error" :closable="false" />
        <el-button type="primary" native-type="submit" :loading="verifying" style="width: 100%">验证并查看</el-button>
      </form>
    </div>

    <div v-else-if="state === 'expired' || state === 'error'" class="gate-screen">
      <div class="gate-card center">
        <el-empty :description="errorMessage || '分享链接不可用'" />
      </div>
    </div>

    <div v-else-if="state === 'ready' && content" class="share-ready">
      <header class="share-bar">
        <div class="share-title-group">
          <span class="share-kind">{{ content.resourceType === 'SCREEN' ? '数据大屏' : '仪表板' }}</span>
          <strong class="share-title">{{ content.name }}</strong>
          <span v-if="meta?.expiresAt" class="share-exp">有效期至 {{ formatExpiry(meta.expiresAt) }}</span>
        </div>
        <div class="share-actions">
          <el-button size="small" @click="refreshData">刷新</el-button>
          <el-dropdown trigger="click" :disabled="exporting" @command="handleExport">
            <el-button size="small" :loading="exporting">导出</el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="png">导出 PNG</el-dropdown-item>
                <el-dropdown-item command="pdf">导出 PDF</el-dropdown-item>
                <el-dropdown-item command="excel">导出 Excel</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button size="small" type="primary" @click="enterFullscreen">全屏查看</el-button>
        </div>
      </header>

      <div class="share-stage">
        <BiScreenEditor v-if="content.resourceType === 'SCREEN' && content.screen"
          ref="screenViewer"
          mode="view"
          :hide-toolbar="true"
          :public-screen="content.screen"
          :query-data="queryPublicData"
          :query-field-values="queryPublicFieldValues" />
        <BiDashboardEditor v-else-if="content.resourceType === 'DASHBOARD' && publicDashData"
          ref="dashViewer"
          mode="view"
          :hide-toolbar="true"
          :public-dashboard="publicDashData"
          :query-data="queryPublicData"
          :query-field-values="queryPublicFieldValues" />
      </div>
    </div>
  </main>
</template>

<style scoped>
.public-share-shell {
  width: 100vw;
  height: 100vh;
  height: 100dvh;
  display: flex;
  flex-direction: column;
  background: #0f172a;
  overflow: hidden;
}
.gate-screen {
  flex: 1;
  display: grid;
  place-items: center;
  padding: 20px;
  background: linear-gradient(135deg, #f1f5f9 0%, #e2e8f0 100%);
}
.gate-card {
  width: min(400px, 100%);
  background: #fff;
  border-radius: 12px;
  padding: 28px 24px;
  box-shadow: 0 18px 40px rgba(15, 23, 42, .12);
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.gate-card.center { align-items: center; }
.gate-card h2 { margin: 0; font-size: 18px; color: #1e293b; }
.gate-badge {
  align-self: flex-start;
  padding: 2px 10px;
  border-radius: 99px;
  font-size: 12px;
  font-weight: 600;
  color: #2563eb;
  background: #eff6ff;
}
.gate-desc { margin: 0; font-size: 13px; color: #64748b; line-height: 1.5; }
.share-ready { flex: 1; min-height: 0; display: flex; flex-direction: column; background: #fff; }
.share-bar {
  height: 48px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 16px;
  background: #fff;
  border-bottom: 1px solid #e2e8f0;
}
.share-title-group { display: flex; align-items: center; gap: 10px; min-width: 0; }
.share-kind {
  padding: 2px 8px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 600;
  background: #eff6ff;
  color: #2563eb;
  flex: none;
}
.share-title { font-size: 15px; color: #1e293b; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.share-exp { font-size: 12px; color: #64748b; white-space: nowrap; }
.share-actions { display: flex; align-items: center; gap: 8px; flex: none; }
.share-stage { flex: 1; min-height: 0; overflow: hidden; }
</style>
