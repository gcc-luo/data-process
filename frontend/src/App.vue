<script setup>
import { computed, onBeforeUnmount, onMounted, provide, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import { login, authorizedRequest } from './auth.js'
import AgentCopilotHost from './agent/AgentCopilotHost.vue'
import { onUiAction } from './agent/agent-bridge.js'
import HomeOverview from './HomeOverview.vue'
import DataSources from './DataSources.vue'
import DataDictionary from './DataDictionary.vue'
import DataObjects from './DataObjects.vue'
import DataLineage from './DataLineage.vue'
import MasterData from './MasterData.vue'
import ProcessingTasks from './ProcessingTasks.vue'
import Organization from './Organization.vue'
import Services from './Services.vue'
import BiDatasets from './bi/BiDatasets.vue'
import BiScreens from './bi/BiScreens.vue'
import BiDashboards from './bi/BiDashboards.vue'
import BiPublicShareView from './bi/BiPublicShareView.vue'
import AskDataChat from './askdata/AskDataChat.vue'
import AskDataKnowledge from './askdata/AskDataKnowledge.vue'
import AskDataModels from './askdata/AskDataModels.vue'
import AskDataLogs from './askdata/AskDataLogs.vue'
import { menuIconPath } from './menu-icons.js'
import NavLayoutDropdown from './NavLayoutDropdown.vue'
import MenuSearch from './MenuSearch.vue'

const shareToken = ref(
  typeof window !== 'undefined' ? (new URLSearchParams(window.location.search).get('share') || '').trim() : '',
)

const status = ref('正在检查')
const user = ref(null)
const grantedPermissions = ref([])
const canPermission = permission => {
  const result = grantedPermissions.value.includes(permission)
  console.log('[DEBUG] canPermission:', permission, '=', result, '(total permissions:', grantedPermissions.value.length, ')')
  return result
}
provide('canPermission', canPermission)
const sessionLoading = ref(true)
const username = ref('')
const password = ref('')
const rememberUsername = ref(false)
const captchaRequired = ref(false)
const captchaCode = ref('')
const captchaStamp = ref(0)
const profileDialog = ref(false)
const profileMode = ref('profile')
const forcePassword = ref(false)
const profileInfo = ref({})
const profileForm = ref({ oldPassword: '', newPassword: '', confirm: '' })
const profileMessage = ref('')
const loginError = ref('')
const SESSION_SUPERSEDED_MESSAGE = '账号已在其他设备登录，当前会话已结束，请重新登录'
const loggingIn = ref(false)
async function loadSession() {
  const response = await fetch('/api/session', { credentials: 'same-origin' })
  if (response.ok) {
    const session = await response.json()
    user.value = session.username
    profileInfo.value = session
    grantedPermissions.value = Array.isArray(session.permissions) ? session.permissions : []
    console.log('[DEBUG] Session loaded:', {
      username: session.username,
      permissionsCount: grantedPermissions.value.length,
      hasWorkflowTaskRead: grantedPermissions.value.includes('workflow.task.read')
    })
    forcePassword.value = Boolean(session.mustChangePassword)
    if (forcePassword.value) { profileMode.value = 'password'; profileDialog.value = true }
  } else {
    console.log('[DEBUG] Session load failed, status:', response.status)
    user.value = null
    grantedPermissions.value = []
    if (response.status === 401 && response.headers.get('X-Session-Expired') === 'superseded') loginError.value = SESSION_SUPERSEDED_MESSAGE
  }
  if (response.ok) await loadNavigation()
  else navigation.value = []
}
async function signIn() {
  loggingIn.value = true; loginError.value = ''
  try {
    try {
      if (rememberUsername.value) localStorage.setItem('governance-platform-username', username.value)
      else localStorage.removeItem('governance-platform-username')
    } catch { /* Storage may be unavailable in private browsing. */ }
    await login(username.value, password.value, captchaCode.value); password.value = ''; captchaCode.value = ''; captchaRequired.value = false; await loadSession()
  }
  catch (error) {
    loginError.value = error.message
    if (error.captchaRequired) { captchaRequired.value = true; captchaStamp.value = Date.now() }
  }
  finally { loggingIn.value = false }
}
function showForgotPassword() { void ElMessageBox.alert('请联系平台管理员重置账号密码。', '找回密码', { confirmButtonText: '知道了' }) }
async function openProfile(mode = 'profile') {
  profileMode.value = forcePassword.value ? 'password' : mode
  profileMessage.value = ''
  profileForm.value = { oldPassword: '', newPassword: '', confirm: '' }
  try {
    const response = await fetch('/api/session', { credentials: 'same-origin' })
    if (response.ok) {
      const session = await response.json()
      profileInfo.value = session
    }
  } catch { /* Keep the cached identity when the session cannot be refreshed. */ }
  profileDialog.value = true
}
function fmtTime(value) { return value ? String(value).replace('T', ' ').slice(0, 19) : '—' }
function fmtEpoch(value) {
  if (!value) return '—'
  const d = new Date(value)
  const pad = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}
function onAccountCommand(command) { void openProfile(command === 'password' ? 'password' : 'profile') }
async function submitProfile() {
  profileMessage.value = ''
  if (profileForm.value.newPassword !== profileForm.value.confirm) { profileMessage.value = '两次输入的新密码不一致'; return }
  try {
    const response = await authorizedRequest('/api/session/password', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ oldPassword: profileForm.value.oldPassword, newPassword: profileForm.value.newPassword }) })
    if (!response.ok) {
      const payload = await response.json().catch(() => null)
      throw new Error(payload?.error || '修改密码失败')
    }
    forcePassword.value = false
    profileDialog.value = false
    profileForm.value = { oldPassword: '', newPassword: '', confirm: '' }
    void ElMessageBox.alert('密码已修改，其他设备的登录会话已失效。', '修改成功', { confirmButtonText: '知道了' })
  } catch (error) { profileMessage.value = error.message }
}
async function signOut() {
  if (!(await canLeave())) return
  try { const response = await authorizedRequest('/api/logout', { method: 'POST' }); if (!response.ok && response.status !== 401) throw new Error(); user.value = null; grantedPermissions.value = []; navigation.value = []; section.value = '' }
  catch { loginError.value = '退出失败，请检查服务连接' }
}

const section = ref('')
const mobileNavigationOpen = ref(false)
const NAV_LAYOUT_STORAGE_KEY = 'governance-platform-nav-layout'
const navLayout = ref('sidebar')
function setNavLayout(mode) {
  const next = mode === 'mix' ? 'mix' : 'sidebar'
  navLayout.value = next
  try { localStorage.setItem(NAV_LAYOUT_STORAGE_KEY, next) } catch { /* Storage may be unavailable in private browsing. */ }
}
const navigation = ref([])
const menu = computed(() => {
  const build = parentId => navigation.value.filter(item => item.parentId === parentId).map(item => {
    const children = build(item.id)
    const normalized = { ...item, label: item.name, icon: menuIconPath(item.icon) }
    if (children.length) normalized.children = children
    return normalized
  })
  return build(null)
})
const groupPages = ref({})
const expandedGroups = ref({})
const pageKey = component => { const value = String(component || ''); const index = value.indexOf('/'); return index >= 0 ? value.slice(index + 1) : value }
const sectionItem = computed(() => menu.value.find(item => item.component === section.value))
const sectionLabel = computed(() => sectionItem.value?.label ?? '工作空间')
const sectionChildren = computed(() => sectionItem.value?.children || [])
const activeChildLabel = computed(() => sectionChildren.value.find(child => pageKey(child.component) === groupPages.value[section.value])?.label ?? '')
const pendingMenus = new Set(['overview', 'operations'])
function onSearchSelect(target) {
  if (target) void navigateToTarget(target)
}
async function loadNavigation() {
  try {
    const response = await fetch('/api/navigation', { credentials: 'same-origin' })
    if (!response.ok) { navigation.value = []; section.value = ''; return }
    const rows = await response.json()
    if (!Array.isArray(rows)) return
    navigation.value = rows
    if (!rows.some(item => item.component === section.value)) {
      const first = rows.find(item => item.parentId == null)
      section.value = first ? first.component : ''
    }
    for (const parent of rows.filter(item => item.parentId == null)) {
      const children = rows.filter(item => item.parentId === parent.id)
      if (children.length && !children.some(child => pageKey(child.component) === groupPages.value[parent.component])) groupPages.value[parent.component] = pageKey(children[0].component)
    }
  } catch { navigation.value = []; section.value = '' }
}
const processingTasks = ref(null)
const biScreens = ref(null)
const agentCopilot = ref(null)
const agentMode = ref('closed')
const canUseAgent = computed(() => Boolean(user.value && grantedPermissions.value.includes('agent.copilot.use')))
function onAgentModeChange(nextMode) {
  agentMode.value = nextMode || 'closed'
}
watch(canUseAgent, allowed => {
  if (!allowed) agentMode.value = 'closed'
})

const AGENT_NAV_MAP = {
  home: { section: 'home' },
  dictionary: { section: 'assets', child: 'dictionary' },
  datasources: { section: 'assets', child: 'sources' },
  'data-sources': { section: 'assets', child: 'sources' },
  sources: { section: 'assets', child: 'sources' },
  drivers: { section: 'assets', child: 'drivers' },
  objects: { section: 'assets', child: 'objects' },
  'data-objects': { section: 'assets', child: 'objects' },
  'master-data': { section: 'assets', child: 'master-data' },
  lineage: { section: 'assets', child: 'lineage' },
  'data-lineage': { section: 'assets', child: 'lineage' },
  'bi-screens': { section: 'bi', child: 'screens' },
  'bi-screen': { section: 'bi', child: 'screens' },
  screens: { section: 'bi', child: 'screens' },
  'bi-dashboards': { section: 'bi', child: 'dashboards' },
  'bi-dashboard': { section: 'bi', child: 'dashboards' },
  dashboards: { section: 'bi', child: 'dashboards' },
  'bi-datasets': { section: 'bi', child: 'datasets' },
  'bi-dataset': { section: 'bi', child: 'datasets' },
  datasets: { section: 'bi', child: 'datasets' },
  processing: { section: 'processing', child: 'tasks' },
  tasks: { section: 'processing', child: 'tasks' },
  'processing-tasks': { section: 'processing', child: 'tasks' },
  services: { section: 'services', child: 'manage' },
  'service-manage': { section: 'services', child: 'manage' },
  'service-spaces': { section: 'services', child: 'spaces' },
  departments: { section: 'system', child: 'departments' },
  users: { section: 'system', child: 'users' },
  roles: { section: 'system', child: 'roles' },
  menus: { section: 'system', child: 'menus' },
  permissions: { section: 'system', child: 'permissions' },
  audit: { section: 'system', child: 'audit' },
  askdata: { section: 'askdata', child: 'chat' },
  'askdata-chat': { section: 'askdata', child: 'chat' },
  'askdata-knowledge': { section: 'askdata', child: 'knowledge' },
  'askdata-models': { section: 'askdata', child: 'models' },
  'askdata-logs': { section: 'askdata', child: 'logs' },
}

function resolveAgentNavigateTarget(action) {
  if (!action || typeof action !== 'object') return null
  if (action.section) return { section: action.section, child: action.child }
  const rawKey = String(action.target || action.page || '').trim()
  if (!rawKey) return null
  if (AGENT_NAV_MAP[rawKey]) return AGENT_NAV_MAP[rawKey]
  const slashIndex = rawKey.indexOf('/')
  if (slashIndex > 0) {
    return { section: rawKey.slice(0, slashIndex), child: rawKey.slice(slashIndex + 1) }
  }
  return { section: rawKey }
}

const offAgentUiAction = onUiAction(action => {
  if (action?.type !== 'navigate') return
  const target = resolveAgentNavigateTarget(action)
  if (target) void navigateToTarget(target)
})
onBeforeUnmount(() => {
  offAgentUiAction()
})
async function canLeave() {
  if (biScreens.value && !(await biScreens.value.confirmLeave())) return false
  const dirtyProcessing = section.value === 'processing' && processingTasks.value?.hasUnsaved?.()
  if (!dirtyProcessing) return true
  try { await ElMessageBox.confirm('当前编排尚未保存，离开后修改将丢失。', '确认离开', { confirmButtonText: '离开', cancelButtonText: '继续编辑', type: 'warning' }); return true } catch { return false }
}
async function navigate(item) {
  if (item.children) {
    if (section.value !== item.component) {
      if (!(await canLeave())) return
      section.value = item.component
      if (!groupPages.value[item.component]) groupPages.value[item.component] = pageKey(item.children[0]?.component)
      expandedGroups.value[item.component] = true
    } else if (navLayout.value !== 'mix') {
      expandedGroups.value[item.component] = !expandedGroups.value[item.component]
    }
    return
  }
  const target = typeof item === 'string' ? item : item.component
  if (target !== section.value && await canLeave()) { section.value = target; expandedGroups.value = {}; mobileNavigationOpen.value = false }
  else if (target === section.value) mobileNavigationOpen.value = false
}
async function navigateChild(parent, child) {
  const targetPage = pageKey(child.component)
  if ((section.value !== parent.component || groupPages.value[parent.component] !== targetPage)
      && !(await canLeave())) return
  section.value = parent.component
  groupPages.value[parent.component] = targetPage
  expandedGroups.value[parent.component] = true
  mobileNavigationOpen.value = false
}
async function navigateToTarget(payload) {
  const targetSection = payload?.section
  const targetChild = payload?.child
  if (!targetSection) return
  const targetMenu = menu.value.find(item => item.component === targetSection)
  if (!targetMenu) return
  if (targetMenu.children && targetChild) {
    const childItem = targetMenu.children.find(ch => pageKey(ch.component) === targetChild)
    if (childItem) {
      await navigateChild(targetMenu, childItem)
      return
    }
  }
  await navigate(targetMenu)
}
onMounted(async () => {
  if (shareToken.value) {
    sessionLoading.value = false
    return
  }
  window.addEventListener('governance:session-expired', event => { user.value = null; grantedPermissions.value = []; navigation.value = []; section.value = ''; loginError.value = event?.detail?.reason === 'superseded' ? SESSION_SUPERSEDED_MESSAGE : '登录已失效，请重新登录' })
  try { const remembered = localStorage.getItem('governance-platform-username'); if (remembered) { username.value = remembered; rememberUsername.value = true } } catch { /* Storage may be unavailable in private browsing. */ }
  try { const savedLayout = localStorage.getItem(NAV_LAYOUT_STORAGE_KEY); if (savedLayout === 'sidebar' || savedLayout === 'mix') navLayout.value = savedLayout } catch { /* Storage may be unavailable in private browsing. */ }
  try { await loadSession() } catch { user.value = null } finally { sessionLoading.value = false }
  try { const response = await fetch('/api/health'); if (!response.ok || (await response.json()).status !== 'UP') throw new Error(); status.value = '服务正常' }
  catch { status.value = '服务未连接' }
})
</script>

<template>
  <BiPublicShareView v-if="shareToken" :token="shareToken" />
  <main v-else-if="sessionLoading" class="login-screen login-loading"><div class="login-loading-card">正在检查登录状态…</div></main>
  <main v-else-if="!user" class="login-screen">
    <section class="login-intro" aria-hidden="true">
      <div class="intro-brand">
        <svg class="brand-cube" viewBox="0 0 48 48" aria-hidden="true"><path fill="#55D6F0" d="M24 2 43 13v22L24 46 5 35V13L24 2Z"/><path fill="#1685E7" d="M24 2v22L5 13 24 2Z"/><path fill="#36BFE8" d="M24 24 43 13v22L24 46V24Z"/><path fill="#195CB8" d="M5 13 24 24v22L5 35V13Z"/><path fill="#D8F8FF" d="m24 15 8 4.5v9L24 33l-8-4.5v-9l8-4.5Z"/></svg>
        <span><strong>DataSphere</strong><small>数据治理平台</small></span>
      </div>
      <h1>让数据治理<br>清晰、有序、更智能</h1>
      <p>一站式覆盖多源处理、数据资产、数据服务、智能问数、大屏与 AI 助手。</p>
      <span class="intro-eyebrow">平台核心能力</span>
      <ul class="intro-capabilities">
        <li>
          <span class="capability-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><ellipse cx="12" cy="6" rx="7" ry="2.6"/><path d="M5 6v6c0 1.4 3.1 2.6 7 2.6s7-1.2 7-2.6V6"/><path d="M5 12v6c0 1.4 3.1 2.6 7 2.6s7-1.2 7-2.6v-6"/></svg></span>
          <strong>数据资产</strong>
          <span class="capability-desc">统一编目，来源可查</span>
        </li>
        <li>
          <span class="capability-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M9 3.5v4.5M15 3.5v4.5M7 8h10v3.2a5 5 0 0 1-10 0V8ZM12 16.2v4.3"/></svg></span>
          <strong>数据服务</strong>
          <span class="capability-desc">编排发布，调用可溯</span>
        </li>
        <li>
          <span class="capability-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="5" cy="6" r="1.6"/><circle cx="5" cy="18" r="1.6"/><circle cx="19" cy="12" r="1.6"/><path d="M6.6 6 12 12M6.6 18 12 12M12 12h5.4"/></svg></span>
          <strong>多源处理</strong>
          <span class="capability-desc">多源接入，清洗加工</span>
        </li>
        <li>
          <span class="capability-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 6.5A2.5 2.5 0 0 1 6.5 4h11A2.5 2.5 0 0 1 20 6.5v7a2.5 2.5 0 0 1-2.5 2.5H11l-4.5 3.5V16H6.5A2.5 2.5 0 0 1 4 13.5Z"/><path d="M9.5 8.9a2.1 2.1 0 1 1 3 1.9c-.6.3-.9.8-.9 1.4M11.7 14.2v.1"/></svg></span>
          <strong>智能问数</strong>
          <span class="capability-desc">自然语言，即问即答</span>
        </li>
        <li>
          <span class="capability-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><rect x="3.5" y="4.5" width="17" height="11" rx="1.8"/><path d="M9 19h6M12 15.5V19M7 11.5l2.2-2.2 1.9 1.9 2.9-3 2.5 2.6"/></svg></span>
          <strong>数据大屏</strong>
          <span class="capability-desc">拖拽编排，实时呈现</span>
        </li>
        <li class="is-ai">
          <span class="capability-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3.5l1.7 4.8 4.8 1.7-4.8 1.7L12 16.5l-1.7-4.8L5.5 10l4.8-1.7L12 3.5Z"/><path d="M18.5 15.5l.7 1.8 1.8.7-1.8.7-.7 1.8-.7-1.8-1.8-.7 1.8-.7.7-1.8Z"/></svg></span>
          <strong>AI 助手</strong>
          <span class="capability-desc">对话驱动，自动执行</span>
        </li>
      </ul>
    </section>
    <form class="login-card" @submit.prevent="signIn">
      <div class="card-brand"><svg class="brand-cube" viewBox="0 0 48 48" aria-hidden="true"><path fill="#55D6F0" d="M24 2 43 13v22L24 46 5 35V13L24 2Z"/><path fill="#1685E7" d="M24 2v22L5 13 24 2Z"/><path fill="#36BFE8" d="M24 24 43 13v22L24 46V24Z"/><path fill="#195CB8" d="M5 13 24 24v22L5 35V13Z"/><path fill="#D8F8FF" d="m24 15 8 4.5v9L24 33l-8-4.5v-9l8-4.5Z"/></svg><strong>DataSphere</strong></div>
      <div class="card-head">
        <h2>欢迎回来</h2>
        <p class="card-subtitle">登录 DataSphere 数据治理平台</p>
      </div>
      <label class="login-label" for="login-username">用户名</label>
      <el-input id="login-username" v-model="username" autocomplete="username" placeholder="用户名" aria-label="用户名" required><template #prefix><svg class="field-icon" viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="8" r="4"/><path d="M4 21v-2a8 8 0 0 1 16 0v2"/></svg></template></el-input>
      <label class="login-label" for="login-password">密码</label>
      <el-input id="login-password" v-model="password" type="password" autocomplete="current-password" placeholder="密码" aria-label="密码" required show-password><template #prefix><svg class="field-icon" viewBox="0 0 24 24" aria-hidden="true"><rect x="4" y="10" width="16" height="11" rx="2"/><path d="M8 10V7a4 4 0 0 1 8 0v3M12 14v3"/></svg></template></el-input>
      <div v-if="captchaRequired" class="captcha-row"><el-input v-model="captchaCode" placeholder="验证码" maxlength="4" aria-label="验证码" /><img :src="'/api/captcha?t=' + captchaStamp" alt="验证码" title="点击刷新" @click="captchaStamp = Date.now()" /></div>
      <div class="login-options"><el-checkbox v-model="rememberUsername">记住我</el-checkbox><button type="button" class="forgot-link" @click="showForgotPassword">忘记密码？</button></div>
      <el-alert v-if="loginError" :title="loginError" type="error" :closable="false" />
      <el-button type="primary" native-type="submit" :loading="loggingIn">登录</el-button>
      <div class="login-security"><svg viewBox="0 0 16 16" aria-hidden="true"><path d="M8 1.5 13 3.6v3.8c0 3.1-2.1 5.7-5 7.1-2.9-1.4-5-4-5-7.1V3.6L8 1.5Z"/><path d="m5.7 7.8 1.5 1.5 3.2-3.2"/></svg><span>安全连接 · 访问行为受平台策略保护</span></div>
    </form>
    <span class="login-copyright">© 2026 DataSphere · 数据治理平台</span>
  </main>
  <main v-else class="shell" :class="{ 'is-mix-layout': navLayout === 'mix' }" @keydown.esc.window="mobileNavigationOpen = false">
    <button v-if="mobileNavigationOpen" class="nav-backdrop" type="button" aria-label="关闭导航菜单" @click="mobileNavigationOpen = false"></button>
    <header v-if="navLayout === 'mix'" class="mix-top-bar">
      <div class="mix-top-leading">
        <div class="brand"><svg class="brand-cube" viewBox="0 0 48 48" aria-hidden="true"><path fill="#55D6F0" d="M24 2 43 13v22L24 46 5 35V13L24 2Z"/><path fill="#1685E7" d="M24 2v22L5 13 24 2Z"/><path fill="#36BFE8" d="M24 24 43 13v22L24 46V24Z"/><path fill="#195CB8" d="M5 13 24 24v22L5 35V13Z"/><path fill="#D8F8FF" d="m24 15 8 4.5v9L24 33l-8-4.5v-9l8-4.5Z"/></svg><div><strong>DataSphere</strong><small>DATA OPERATIONS</small></div></div>
        <nav class="mix-top-nav" aria-label="平台一级导航">
          <button v-for="item in menu" :key="item.component" type="button" :class="{ active: section === item.component }" :aria-current="section === item.component ? 'page' : undefined" @click="navigate(item)">
            <svg class="nav-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="item.icon" /></svg><span>{{ item.label }}</span>
            <span v-if="pendingMenus.has(item.component)" class="pending">待接入</span>
          </button>
        </nav>
      </div>
      <div class="header-actions">
        <MenuSearch :menus="menu" compact @select="onSearchSelect" />
        <button
          v-if="canUseAgent"
          type="button"
          class="agent-header-btn"
          :class="{ active: agentMode !== 'closed' }"
          title="AI 助手 · Ctrl+I"
          @click="agentCopilot?.toggle()"
        >
          <span aria-hidden="true">✦</span>
          <span>AI 助手</span>
        </button>
        <span class="status"><i :class="{ offline: status !== '服务正常' }"></i>{{ status }}</span>
        <NavLayoutDropdown :model-value="navLayout" @update:model-value="setNavLayout" />
        <el-dropdown trigger="click" @command="onAccountCommand">
          <button type="button" class="account-chip-button" title="账号菜单"><span class="account-chip"><span class="account-avatar">{{ user?.slice(0, 1)?.toUpperCase() }}</span><span>{{ user }}</span><svg class="account-caret" viewBox="0 0 20 20" aria-hidden="true"><path d="m5 7.5 5 5 5-5"/></svg></span></button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="profile">个人中心</el-dropdown-item>
              <el-dropdown-item command="password">修改密码</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <button class="logout-button" type="button" @click="signOut"><svg viewBox="0 0 20 20" aria-hidden="true"><path d="M8 4H4.8A1.8 1.8 0 0 0 3 5.8v8.4A1.8 1.8 0 0 0 4.8 16H8m3-9 4 3-4 3m4-3H7" /></svg><span>退出</span></button>
      </div>
    </header>
    <div class="shell-body">
      <aside class="sidebar" :class="{ 'mobile-open': mobileNavigationOpen, 'mix-mobile-drawer': navLayout === 'mix' }">
        <div class="brand"><svg class="brand-cube" viewBox="0 0 48 48" aria-hidden="true"><path fill="#55D6F0" d="M24 2 43 13v22L24 46 5 35V13L24 2Z"/><path fill="#1685E7" d="M24 2v22L5 13 24 2Z"/><path fill="#36BFE8" d="M24 24 43 13v22L24 46V24Z"/><path fill="#195CB8" d="M5 13 24 24v22L5 35V13Z"/><path fill="#D8F8FF" d="m24 15 8 4.5v9L24 33l-8-4.5v-9l8-4.5Z"/></svg><div><strong>DataSphere</strong><small>DATA OPERATIONS</small></div></div>
        <nav class="primary-nav" aria-label="平台导航">
          <div v-for="item in menu" :key="item.component" class="nav-group">
            <button type="button" :class="{ active: !item.children && section === item.component, 'group-active': !!item.children && section === item.component, 'has-children': !!item.children, expanded: !!item.children && expandedGroups[item.component] }" :aria-current="section === item.component && !item.children ? 'page' : undefined" :aria-expanded="item.children ? !!expandedGroups[item.component] : undefined" @click="navigate(item)">
              <span class="nav-leading"><svg class="nav-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="item.icon" /></svg><span>{{ item.label }}</span></span>
              <span v-if="pendingMenus.has(item.component)" class="pending">待接入</span>
              <svg v-else-if="item.children" class="nav-chevron" viewBox="0 0 20 20" aria-hidden="true"><path d="m5 7.5 5 5 5-5" /></svg>
            </button>
            <div v-if="item.children && expandedGroups[item.component]" class="submenu" :aria-label="`${item.label}子菜单`">
              <button v-for="child in item.children" :key="child.component" type="button" :class="{ active: section === item.component && groupPages[item.component] === pageKey(child.component) }" :aria-current="section === item.component && groupPages[item.component] === pageKey(child.component) ? 'page' : undefined" @click.stop="navigateChild(item, child)">
                <svg class="nav-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="child.icon" /></svg><span>{{ child.label }}</span>
              </button>
            </div>
          </div>
        </nav>
      </aside>
      <aside v-if="navLayout === 'mix' && sectionChildren.length > 0" class="mix-secondary-sidebar" :aria-label="`${sectionLabel}子菜单`">
        <div class="mix-secondary-header"><span>{{ sectionLabel }}</span><small>{{ sectionChildren.length }} 项</small></div>
        <nav class="mix-secondary-nav">
          <button v-for="child in sectionChildren" :key="child.component" type="button" :class="{ active: groupPages[section] === pageKey(child.component) }" :aria-current="groupPages[section] === pageKey(child.component) ? 'page' : undefined" @click="navigateChild(sectionItem, child)">
            <svg class="nav-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="child.icon" /></svg><span>{{ child.label }}</span>
          </button>
        </nav>
      </aside>
      <section class="workspace" :class="{ 'agent-split-open': canUseAgent && agentMode === 'split' }">
        <header class="workspace-header">
          <div class="header-leading">
            <button class="mobile-nav-trigger" type="button" aria-label="打开导航菜单" :aria-expanded="mobileNavigationOpen" @click="mobileNavigationOpen = !mobileNavigationOpen"><svg viewBox="0 0 20 20" aria-hidden="true"><path d="M3 5h14M3 10h14M3 15h14" /></svg></button>
            <div class="breadcrumbs"><span>工作空间</span><span class="slash">/</span><strong>{{ sectionLabel }}</strong><template v-if="sectionChildren.length"><span class="slash">/</span><strong>{{ activeChildLabel }}</strong></template></div>
          </div>
          <div class="header-actions">
            <MenuSearch :menus="menu" @select="onSearchSelect" />
            <button
              v-if="canUseAgent"
              type="button"
              class="agent-header-btn"
              :class="{ active: agentMode !== 'closed' }"
              title="AI 助手 · Ctrl+I"
              @click="agentCopilot?.toggle()"
            >
              <span aria-hidden="true">✦</span>
              <span>AI 助手</span>
            </button>
            <span class="status"><i :class="{ offline: status !== '服务正常' }"></i>{{ status }}</span>
            <NavLayoutDropdown :model-value="navLayout" @update:model-value="setNavLayout" />
            <el-dropdown trigger="click" @command="onAccountCommand">
              <button type="button" class="account-chip-button" title="账号菜单"><span class="account-chip"><span class="account-avatar">{{ user?.slice(0, 1)?.toUpperCase() }}</span><span>{{ user }}</span><svg class="account-caret" viewBox="0 0 20 20" aria-hidden="true"><path d="m5 7.5 5 5 5-5"/></svg></span></button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="profile">个人中心</el-dropdown-item>
                  <el-dropdown-item command="password">修改密码</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
            <button class="logout-button" type="button" @click="signOut"><svg viewBox="0 0 20 20" aria-hidden="true"><path d="M8 4H4.8A1.8 1.8 0 0 0 3 5.8v8.4A1.8 1.8 0 0 0 4.8 16H8m3-9 4 3-4 3m4-3H7" /></svg><span>退出</span></button>
          </div>
        </header>
        <div v-if="navLayout === 'mix'" class="mix-sub-header">
          <div class="breadcrumbs"><span>工作空间</span><span class="slash">/</span><strong>{{ sectionLabel }}</strong><template v-if="sectionChildren.length"><span class="slash">/</span><strong>{{ activeChildLabel }}</strong></template></div>
        </div>
        <div v-if="section === 'home'" class="content"><HomeOverview @navigate="navigateToTarget" /></div>
        <div v-else-if="section === 'assets'" class="content"><DataDictionary v-if="groupPages.assets === 'dictionary'" /><DataObjects v-else-if="groupPages.assets === 'objects'" /><DataLineage v-else-if="groupPages.assets === 'lineage'" /><MasterData v-else-if="groupPages.assets === 'master-data'" /><DataSources v-else :view="groupPages.assets || 'sources'" /></div>
        <div v-else-if="section === 'processing'" class="content"><ProcessingTasks ref="processingTasks" :view="groupPages.processing || 'tasks'" /></div>
        <div v-else-if="section === 'system'" class="content"><Organization :view="groupPages.system || 'departments'" @navigation-updated="loadSession" /></div>
        <div v-else-if="section === 'services'" class="content"><Services :view="groupPages.services || 'manage'" /></div>
        <div v-else-if="section === 'bi'" class="content"><BiDatasets v-if="groupPages.bi === 'datasets'" /><BiScreens ref="biScreens" v-else-if="groupPages.bi === 'screens'" /><BiDashboards v-else /></div>
        <div v-else-if="section === 'askdata'" class="content"><AskDataKnowledge v-if="groupPages.askdata === 'knowledge'" /><AskDataModels v-else-if="groupPages.askdata === 'models'" /><AskDataLogs v-else-if="groupPages.askdata === 'logs'" /><AskDataChat v-else /></div>
        <div v-else class="content"><div class="unavailable"><h2>{{ section ? '功能尚未接入' : '当前账号没有可访问的模块' }}</h2><p>{{ section ? '该模块仍在开发。' : '请联系平台管理员为你的角色分配相应的模块操作权限。' }}</p></div></div>
      </section>
    </div>
    <el-dialog v-model="profileDialog" :title="forcePassword ? '修改初始密码' : (profileMode === 'password' ? '修改密码' : '个人中心')" width="min(620px, 95vw)" :show-close="!forcePassword" :close-on-click-modal="!forcePassword" :close-on-press-escape="!forcePassword">
      <el-alert v-if="forcePassword" title="首次登录或密码被管理员重置后，需修改密码才能继续使用平台。" type="warning" :closable="false" show-icon style="margin-bottom:14px" />
      <el-alert v-if="profileMessage" :title="profileMessage" type="error" :closable="false" show-icon style="margin-bottom:14px" />
      <el-descriptions v-if="profileMode === 'profile' && !forcePassword" :column="2" border>
        <el-descriptions-item label="账号">{{ profileInfo.username }}</el-descriptions-item>
        <el-descriptions-item label="姓名">{{ profileInfo.nickname }}</el-descriptions-item>
        <el-descriptions-item label="所属部门">{{ profileInfo.department || '—' }}</el-descriptions-item>
        <el-descriptions-item label="角色">{{ (profileInfo.roles || []).join('、') || '—' }}</el-descriptions-item>
        <el-descriptions-item label="邮箱">{{ profileInfo.email || '—' }}</el-descriptions-item>
        <el-descriptions-item label="手机">{{ profileInfo.phone || '—' }}</el-descriptions-item>
        <el-descriptions-item label="注册时间">{{ fmtTime(profileInfo.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="上次登录">{{ fmtTime(profileInfo.prevLoginAt) }}</el-descriptions-item>
        <el-descriptions-item label="本次登录">{{ fmtEpoch(profileInfo.loginAt) }}</el-descriptions-item>
        <el-descriptions-item label="登录 IP">{{ profileInfo.loginIp || '—' }}</el-descriptions-item>
        <el-descriptions-item label="终端" :span="2">{{ profileInfo.userAgent || '—' }}</el-descriptions-item>
      </el-descriptions>
      <el-form v-else label-position="top" @submit.prevent="submitProfile">
        <el-form-item label="原密码" required><el-input v-model="profileForm.oldPassword" type="password" show-password autocomplete="current-password" /></el-form-item>
        <el-form-item label="新密码" required><el-input v-model="profileForm.newPassword" type="password" show-password autocomplete="new-password" placeholder="至少8位，含大小写/数字/特殊字符中三类" /></el-form-item>
        <el-form-item label="确认新密码" required><el-input v-model="profileForm.confirm" type="password" show-password autocomplete="new-password" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button v-if="!forcePassword" @click="profileDialog = false">关闭</el-button>
        <el-button v-if="profileMode === 'profile' && !forcePassword" type="primary" @click="profileMode = 'password'">修改密码</el-button>
        <el-button v-else type="primary" @click="submitProfile">保存</el-button>
      </template>
    </el-dialog>
    <AgentCopilotHost v-if="canUseAgent" ref="agentCopilot" @mode-change="onAgentModeChange" />
  </main>
</template>
<style>
/* 表格行操作按钮：删除（danger）红色，其余统一主题蓝；收紧间距与内边距 */
.el-table .cell .el-button.is-text:not(.el-button--danger):not(.is-disabled),.el-table .cell .el-button.is-link:not(.el-button--danger):not(.is-disabled){color:var(--el-color-primary)}
.el-table .cell .el-button.is-text:not(.el-button--danger):not(.is-disabled):hover,.el-table .cell .el-button.is-link:not(.el-button--danger):not(.is-disabled):hover{color:var(--el-color-primary-light-3)}
/* ---------- 登录页：治理蓝图 —— 克制网格底纹 + 居中双栏构图 ---------- */
.login-screen{position:relative;isolation:isolate;min-height:100vh;min-height:100svh;display:grid;grid-template-columns:minmax(0,560px) minmax(340px,400px);justify-content:center;align-items:center;gap:clamp(40px,6vw,84px);padding:56px clamp(24px,6vw,72px) 72px;background-color:#F3F6FA;background-image:radial-gradient(58% 68% at 82% 34%,rgba(22,119,255,.11) 0%,rgba(22,119,255,.05) 36%,rgba(22,119,255,0) 72%),radial-gradient(42% 52% at 96% 92%,rgba(88,155,255,.12) 0%,rgba(88,155,255,0) 70%),radial-gradient(46% 56% at 4% 6%,rgba(255,255,255,.95) 0%,rgba(255,255,255,0) 68%),linear-gradient(140deg,#F8FAFD 0%,#F2F6FB 48%,#EAF2FC 100%);background-repeat:no-repeat;color:var(--ui-text-primary)}
.login-intro{max-width:560px;min-width:0}
.intro-brand{display:flex;align-items:center;gap:11px;margin-bottom:30px}
.intro-brand .brand-cube{width:38px;height:38px;flex:0 0 38px}
.intro-brand strong{display:block;font-size:18px;font-weight:700;letter-spacing:-.01em;line-height:1.2;color:var(--ui-text-primary)}
.intro-brand small{display:block;margin-top:2px;color:var(--ui-text-muted);font-size:12px}
.login-intro h1{margin:0 0 16px;font-size:clamp(32px,3.2vw,44px);line-height:1.24;letter-spacing:.01em;font-weight:700;color:#14213A}
.login-intro>p{margin:0 0 26px;max-width:34em;color:var(--ui-text-secondary);font-size:15px;line-height:1.75;text-wrap:balance}
.intro-eyebrow{display:block;margin-bottom:12px;color:var(--ui-text-muted);font-size:12px;font-weight:500;letter-spacing:.08em}
.intro-capabilities{list-style:none;margin:0;padding:0;display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px}
.intro-capabilities li{display:flex;flex-direction:column;align-items:flex-start;gap:3px;min-width:0;padding:13px 13px 12px;border:1px solid #E4EAF2;border-radius:10px;background:rgba(255,255,255,.88);box-shadow:0 1px 2px rgba(16,24,40,.03);transition:border-color .15s ease}
.intro-capabilities li:hover{border-color:#C9D8EC}
.intro-capabilities li.is-ai{border-color:#CFE3FF;background:linear-gradient(180deg,#F5F9FF 0%,#FFFFFF 100%)}
.capability-icon{display:inline-flex;align-items:center;justify-content:center;width:28px;height:28px;margin-bottom:5px;border-radius:7px;background:var(--color-primary-soft);color:var(--color-primary)}
.capability-icon svg{width:16px;height:16px;fill:none;stroke:currentColor;stroke-width:1.6;stroke-linecap:round;stroke-linejoin:round}
.intro-capabilities strong{font-size:13px;font-weight:600;color:var(--ui-text-primary);line-height:1.4}
.capability-desc{font-size:11.5px;color:var(--ui-text-muted);line-height:1.5}
.login-card{position:relative;z-index:1;width:100%;max-width:400px;justify-self:center;padding:34px 32px 26px;display:flex;flex-direction:column;gap:8px;border:1px solid #E3E9F1;border-radius:12px;background:#FFFFFF;box-shadow:0 1px 2px rgba(16,24,40,.04),0 18px 40px -12px rgba(16,24,40,.12)}
.card-brand{display:none;align-items:center;gap:9px;margin-bottom:10px}
.card-brand .brand-cube{width:28px;height:28px;flex:0 0 28px}
.card-brand strong{font-size:16px;font-weight:700;letter-spacing:-.01em;color:var(--ui-text-primary)}
.card-head{margin-bottom:12px}
.login-card h2{margin:0 0 6px;font-size:22px;font-weight:600;line-height:1.3;color:var(--ui-text-primary)}
.card-subtitle{margin:0;color:var(--ui-text-secondary);font-size:13.5px;line-height:1.5}
.login-label{margin-top:6px;font-size:13px;font-weight:500;color:var(--ui-text-body)}
.login-card .el-input{width:100%}
.login-card .el-input__wrapper{min-height:42px;padding:0 13px;border:1px solid #D8DFE9;border-radius:6px;background:#FFFFFF;box-shadow:none;transition:border-color .15s ease,box-shadow .15s ease}
.login-card .el-input__wrapper:hover{border-color:#B8C4D4}
.login-card .el-input__wrapper.is-focus{border-color:var(--color-primary);box-shadow:0 0 0 3px rgba(22,119,255,.12)}
.login-card .el-input__inner{color:var(--ui-text-primary);font-size:14px}
.login-card .el-input__inner::placeholder{color:#98A3B3}
.field-icon{display:block;width:17px;height:17px;fill:none;stroke:#8592A3;stroke-width:1.7;stroke-linecap:round;stroke-linejoin:round}
.login-card .el-input__prefix{margin-right:6px}
.login-options{display:flex;align-items:center;justify-content:space-between;margin:2px 0 8px}
.login-options .el-checkbox__label{color:var(--ui-text-body);font-size:13px}
.login-options .el-checkbox__inner{width:15px;height:15px;border-color:#C5CEDB}
.forgot-link{padding:4px 0;border:0;background:transparent;color:var(--color-primary);font:inherit;font-size:13px;cursor:pointer}
.forgot-link:hover{color:var(--color-primary-hover);text-decoration:underline}
.login-card .el-button--primary{width:100%;height:42px;margin-top:2px;border:0;border-radius:6px;background:var(--color-primary);box-shadow:none;font-size:14px;font-weight:500;letter-spacing:0}
.login-card .el-button--primary:hover{background:var(--color-primary-hover)}
.login-card .el-button--primary:active{background:var(--color-primary-active)}
.login-security{display:flex;align-items:center;justify-content:center;gap:6px;margin-top:12px;padding-top:14px;border-top:1px solid #F0F3F7;color:var(--ui-text-muted);font-size:12px}
.login-security svg{display:block;width:13px;height:13px;flex:0 0 13px;fill:none;stroke:currentColor;stroke-width:1.5;stroke-linecap:round;stroke-linejoin:round}
.login-copyright{position:absolute;left:0;right:0;bottom:20px;text-align:center;color:#8B96A8;font-size:12px}
.login-loading{display:flex;align-items:center;justify-content:center}
.login-loading-card{padding:16px 24px;border:1px solid #E6EBF2;border-radius:8px;background:#FFFFFF;color:var(--ui-text-secondary);font-size:13.5px;box-shadow:0 8px 24px rgba(15,35,70,.06)}
.captcha-row{display:flex;gap:10px;align-items:center}
.captcha-row img{width:104px;height:42px;flex:none;border:1px solid #D9E0EA;border-radius:6px;cursor:pointer;background:#F7F9FC}
.account-chip-button{border:0;background:transparent;padding:0;font:inherit;color:inherit;cursor:pointer}
.account-caret{width:14px;height:14px;fill:none;stroke:currentColor;stroke-width:1.7;stroke-linecap:round;stroke-linejoin:round;opacity:.6}
@media(max-width:960px){.login-screen{grid-template-columns:minmax(0,1fr);padding:36px 24px 60px}.login-intro{display:none}.card-brand{display:flex}.login-card{padding:32px 28px 24px}}
@media(max-width:480px){.login-screen{padding:24px 16px 56px}.login-card{padding:26px 20px 22px}.login-card h2{font-size:20px}.login-card .el-input__wrapper,.login-card .el-button--primary{min-height:42px;height:42px}}
@media(prefers-reduced-motion:reduce){.login-card .el-button--primary,.login-card .el-input__wrapper{transition:none}}
*{box-sizing:border-box}
body{margin:0;background:var(--color-bg-page);color:var(--ui-text-primary);font-family:var(--font-sans);font-size:var(--ui-body-size);line-height:1.5;-webkit-font-smoothing:antialiased}
button{font:inherit}
.shell{min-height:100vh;display:flex;background:var(--color-bg-page)}
.sidebar{width:224px;background:var(--color-surface);color:var(--ui-text-body);padding:0 10px 14px;border-right:1px solid var(--color-sidebar-border);flex-shrink:0;display:flex;flex-direction:column}
.brand{display:flex;gap:10px;align-items:center;padding:0 8px;height:56px;flex:0 0 auto}
.brand .brand-cube{display:block;width:30px;height:30px;flex:0 0 30px}
.brand strong{display:block;color:var(--ui-text-primary);font-size:15px;font-weight:650;line-height:1.2}
.brand small{display:block;color:var(--ui-text-muted);font-size:10px;letter-spacing:.08em;font-weight:500;margin-top:2px}
.primary-nav{display:grid;gap:2px;margin-top:8px}
.primary-nav button{position:relative;width:100%;min-height:40px;border:0;background:transparent;color:var(--ui-text-body);text-align:left;padding:0 12px;border-radius:8px;cursor:pointer;display:flex;align-items:center;justify-content:space-between;transition:background .15s ease,color .15s ease}
.nav-leading{display:flex;align-items:center;gap:10px;min-width:0;font-size:var(--ui-navigation-size);font-weight:500}
.nav-icon{width:17px;height:17px;flex:0 0 17px;fill:none;stroke:currentColor;stroke-width:1.7;stroke-linecap:round;stroke-linejoin:round;opacity:.9}
.primary-nav button:hover{background:#F5F7FA;color:var(--ui-text-primary)}
.primary-nav button:active{background:#EEF2F7}
.primary-nav>.nav-group>button.active,.primary-nav>.nav-group>button.group-active:not(.expanded){background:var(--color-sidebar-active);color:var(--color-primary)}
.primary-nav>.nav-group>button.active::before,.primary-nav>.nav-group>button.group-active:not(.expanded)::before{content:"";position:absolute;left:0;top:50%;width:3px;height:16px;border-radius:0 3px 3px 0;background:var(--color-primary);transform:translateY(-50%)}
.primary-nav>.nav-group>button.active:hover,.primary-nav>.nav-group>button.group-active:not(.expanded):hover{background:var(--color-sidebar-active);color:var(--color-primary)}
.primary-nav>.nav-group>button.active .nav-icon,.primary-nav>.nav-group>button.group-active:not(.expanded) .nav-icon{opacity:1}
.primary-nav>.nav-group>button.group-active.expanded{color:var(--ui-text-primary)}
.primary-nav>.nav-group>button.group-active.expanded .nav-leading{font-weight:600}
.primary-nav>.nav-group>button.group-active.expanded .nav-icon{opacity:1}
.pending{flex:0 0 auto;font-size:11px;line-height:1;padding:3px 6px;border-radius:4px;background:#F2F4F7;color:var(--ui-text-muted);letter-spacing:0}
.workspace{min-width:0;flex:1;background:var(--color-bg-page)}
.workspace>header{min-height:56px;background:var(--color-surface);border-bottom:1px solid var(--color-border);padding:0 20px;display:flex;align-items:center;justify-content:space-between;color:var(--ui-text-secondary);font-size:13px}
.breadcrumbs{display:flex;align-items:center;gap:8px;flex-wrap:nowrap;min-width:0;white-space:nowrap}
.breadcrumbs strong{color:var(--ui-text-primary);font-weight:500;min-width:0;overflow:hidden;text-overflow:ellipsis}
.breadcrumbs>span:first-child{flex:none}
.slash{color:#C0C8D4;flex:none}
.header-actions{display:flex;align-items:center;gap:14px;flex:0 1 auto;flex-wrap:nowrap;white-space:nowrap;min-width:0}
.header-actions>.status,.header-actions>.agent-header-btn,.header-actions>.nav-layout-dropdown{flex:0 0 auto}
@media(max-width:1240px){.header-actions{gap:10px}.header-actions>.status{display:none}}
@media(max-width:1080px){.header-actions>.agent-header-btn span:last-child{display:none}.header-actions>.agent-header-btn{padding:0 8px}}
.status{display:flex;align-items:center;gap:6px;color:var(--ui-text-secondary);font-size:12.5px;flex:none;white-space:nowrap}
.status i{height:6px;width:6px;border-radius:50%;background:var(--color-success)}
.status i.offline{background:var(--color-accent)}
.account-chip{display:flex;align-items:center;gap:8px;padding-left:14px;border-left:1px solid var(--color-border);color:var(--ui-text-primary);font-size:13px;font-weight:500}
.account-avatar{width:26px;height:26px;border-radius:50%;display:grid;place-items:center;background:var(--color-primary-soft);color:var(--color-primary);font-size:12px;font-weight:600}
.logout-button{display:inline-flex;align-items:center;justify-content:center;gap:6px;padding:6px 10px;border:1px solid transparent;border-radius:var(--radius-md);background:transparent;color:var(--ui-text-secondary);font-size:12.5px;font-weight:500;cursor:pointer;transition:background .15s ease,color .15s ease}
.logout-button svg{width:15px;height:15px;fill:none;stroke:currentColor;stroke-width:1.7;stroke-linecap:round;stroke-linejoin:round}
.logout-button:hover{background:#F5F7FA;color:var(--ui-text-primary)}
.logout-button:active{background:#EEF2F7}
.primary-nav button:focus-visible,.submenu button:focus-visible{outline:2px solid var(--color-primary);outline-offset:-2px}
.logout-button:focus-visible{outline:2px solid var(--color-primary);outline-offset:2px}
.content{max-width:1500px;margin:auto;padding:24px 20px;color:var(--ui-text-body)}
.shell .content h1,.shell .content h2,.shell .content h3,.shell .content strong{color:var(--ui-text-primary)}
.page-heading{display:flex;justify-content:space-between;align-items:end;gap:20px;margin-bottom:24px}.kicker{font-size:13px;color:var(--color-primary);margin:0 0 8px}.page-heading h1,.content>h1{font-size:28px;margin:0;font-weight:650}.subheading{margin:9px 0 0;color:var(--ui-text-secondary);font-size:14px}.feedback{margin-top:12px}
.editor{display:grid;grid-template-columns:minmax(0,1fr) 310px;border:1px solid var(--color-border);border-radius:var(--radius-lg);background:var(--color-surface);margin-top:22px;min-height:510px;box-shadow:var(--shadow-card)}
.diagram{background:var(--color-bg-page);min-width:0}
.panel-head{padding:20px 24px;border-bottom:1px solid var(--color-border);display:flex;justify-content:space-between;gap:12px}.panel-head h2{font-size:16px;margin:0}.panel-head p{font-size:12.5px;color:var(--ui-text-secondary);margin:7px 0 0}.count{font-size:12.5px;color:var(--ui-text-secondary)}
.empty{text-align:center;padding:95px 20px;color:var(--ui-text-secondary)}.empty-symbol{margin:0 auto 16px;border:1px dashed var(--color-border-strong);color:var(--color-primary);width:46px;height:46px;display:grid;place-items:center;font-size:24px;border-radius:var(--radius-lg)}.empty h3{color:var(--ui-text-primary);font-size:15px}.empty p,.muted{font-size:13px;color:var(--ui-text-secondary)}
.task-grid{padding:24px;display:grid;grid-template-columns:repeat(auto-fill,minmax(190px,1fr));gap:12px}.task{background:var(--color-surface);border:1px solid var(--color-border);border-radius:var(--radius-md);padding:15px;display:flex;align-items:center;gap:12px;min-width:0}.task-number{background:var(--color-primary-soft);color:var(--color-primary);font-size:12px;font-variant-numeric:tabular-nums;padding:7px;border-radius:var(--radius-sm)}.task div{min-width:0;flex:1}.task strong{font-size:14px;display:block;overflow-wrap:anywhere}.task small{display:block;color:var(--ui-text-muted);margin-top:5px}.remove{border:0;background:none;color:var(--ui-text-muted);cursor:pointer;font-size:20px}.remove:hover{color:var(--color-danger)}
.inspector{border-left:1px solid var(--color-border);min-width:0}.form-section{padding:20px 24px;border-bottom:1px solid var(--color-border)}.form-section h3{margin:0 0 14px;font-size:14px}.form-section h3 span{color:var(--ui-text-muted);font-weight:400}.form-section label{display:block;color:var(--ui-text-secondary);font-size:12.5px;margin:12px 0 6px}.full{width:100%;margin-top:10px}.form-section label+.full{margin-top:0}.edge{display:flex;justify-content:space-between;align-items:center;gap:6px;font-size:13px;overflow-wrap:anywhere}.edge b{color:var(--color-primary)}.unavailable{margin-top:24px;padding:30px;background:var(--color-surface);border:1px solid var(--color-border);border-radius:var(--radius-lg);box-shadow:var(--shadow-card)}.unavailable h2{font-size:16px}.unavailable p{font-size:14px;color:var(--ui-text-secondary);margin-bottom:20px}
@media(max-width:900px){.editor{grid-template-columns:1fr}.inspector{border-left:0;border-top:1px solid var(--color-border)}}
.nav-group{min-width:0}
.nav-chevron{width:15px;height:15px;flex:0 0 15px;fill:none;stroke:currentColor;stroke-width:1.7;stroke-linecap:round;stroke-linejoin:round;opacity:.65;transition:transform .18s ease}
.nav-group>button.expanded .nav-chevron{transform:rotate(180deg)}
.submenu{display:grid;gap:2px;margin:2px 0 6px 16px;padding-left:10px;border-left:1px solid #EDF0F4}
.submenu button{width:100%;min-height:34px;justify-content:flex-start;gap:8px;padding:0 10px;border-radius:6px;color:var(--ui-text-secondary);font-size:var(--ui-navigation-size);font-weight:400}
.submenu button:hover{background:#F5F7FA;color:var(--ui-text-primary)}
.submenu button.active{background:var(--color-sidebar-active);color:var(--color-primary);font-weight:500}
.submenu button .nav-icon{width:16px;height:16px;flex-basis:16px;opacity:.9}
.submenu button.active .nav-icon{opacity:1}
@media(max-width:650px){.shell{display:block}.sidebar{width:auto;min-height:auto;padding:14px 14px 12px;border-right:0;border-bottom:1px solid var(--color-sidebar-border)}.brand{padding:0 4px;height:auto}.pending{display:none}.primary-nav{display:flex;overflow:auto;margin:12px -3px 0;padding:2px 3px 5px;gap:6px}.primary-nav button{min-height:38px;white-space:nowrap;padding:0 11px}.nav-leading{gap:8px;font-size:13px}.nav-icon{width:16px;height:16px;flex-basis:16px}.content{padding:20px 16px}.workspace>header{min-height:54px;padding:10px 16px;gap:12px}.header-actions{gap:9px}.status{font-size:12px}.account-chip{gap:6px;padding-left:10px}.account-avatar{width:24px;height:24px}.logout-button{padding:6px 8px}.breadcrumbs{font-size:12px;gap:6px}.page-heading{align-items:start;flex-direction:column}}
@media(max-width:420px){.workspace>header{align-items:flex-start;flex-direction:column}.header-actions{width:100%;justify-content:flex-end}.breadcrumbs{padding-top:2px}}
.page-actions{display:flex;justify-content:flex-end;align-items:center;margin:0 0 10px}
.shell .content .el-tab-pane,.shell .content section > div:has(> .toolbar + .el-table),.shell .content .list-panel,.shell .content section .pane{min-height:min(620px,calc(100vh - 200px));padding:14px;background:var(--color-surface);border:1px solid var(--color-border);border-radius:var(--radius-lg);box-shadow:var(--shadow-card)}
.shell .content section .toolbar{display:flex;align-items:center;justify-content:flex-start;gap:10px;margin:0 0 10px;padding:0;border:0;border-radius:0;background:transparent;box-shadow:none}
.shell .content section .toolbar.list-query-toolbar{justify-content:space-between;flex-wrap:wrap;gap:12px}
.shell .content section .toolbar.list-query-toolbar .list-query-controls,.shell .content section .toolbar.list-query-toolbar .list-query-actions{display:flex;align-items:center;gap:10px;min-width:0}
.shell .content section .toolbar.list-query-toolbar .list-query-controls{flex:1 1 420px;flex-wrap:nowrap;justify-content:flex-start}
.shell .content section .toolbar.list-query-toolbar .list-query-actions{flex:0 0 auto;margin-left:auto;flex-wrap:nowrap;justify-content:flex-end}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .el-input{flex:1 1 160px;width:auto;min-width:104px;max-width:260px}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .el-select{flex:0 1 150px;min-width:104px}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .el-button{flex:none}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .filter-more-trigger{display:inline-flex;align-items:center;gap:5px;flex:none;padding:0 10px;height:var(--ui-toolbar-height);border:1px solid var(--color-border);border-radius:var(--radius-md);background:var(--color-surface);color:var(--ui-text-body);font-size:var(--ui-common-size);cursor:pointer;white-space:nowrap;transition:border-color .15s ease,color .15s ease}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .filter-more-trigger:hover{border-color:var(--color-primary);color:var(--color-primary)}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .filter-more-trigger.is-active{border-color:var(--color-primary);background:var(--color-primary-soft);color:var(--color-primary)}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .filter-more-trigger svg{width:12px;height:12px;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round;transition:transform .16s ease}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .filter-more-trigger.is-active svg{transform:rotate(180deg)}
.shell .content section .toolbar.list-query-toolbar .list-query-controls .filter-more-trigger[hidden]{display:none}
.shell .content section .toolbar.list-query-toolbar.has-query-divider .list-query-actions{padding-left:12px;border-left:1px solid var(--color-border)}
@media(max-width:760px){.shell .content section .toolbar.list-query-toolbar.has-query-divider .list-query-actions{padding-left:0;border-left:0}}
.shell .content section .toolbar:has(.el-input),.shell .content section .pane > .row{min-height:52px;padding:10px 12px;margin:0 0 10px;border:1px solid var(--color-border);border-radius:var(--radius-md);background:var(--color-surface)}
.shell .content section .toolbar .el-input{width:min(260px,100%)}
.shell .content .el-table{width:100%;--el-table-header-bg-color:var(--color-bg-page);--el-table-row-hover-bg-color:var(--color-primary-soft);--el-table-text-color:var(--ui-text-body);--el-table-header-text-color:var(--ui-text-secondary);border:0;border-radius:0;overflow:visible}
.shell .content .el-table th.el-table__cell{height:42px;color:var(--ui-text-secondary);font-weight:600}
.shell .content .el-table td.el-table__cell{height:42px}
.shell .content .el-table th:not(.is-left):not(.is-right) .cell,.shell .content .el-table td:not(.is-left):not(.is-right) .cell,.el-dialog .el-table th:not(.is-left):not(.is-right) .cell,.el-dialog .el-table td:not(.is-left):not(.is-right) .cell{text-align:center}
.shell .content .el-table th.is-left .cell,.shell .content .el-table td.is-left .cell,.el-dialog .el-table th.is-left .cell,.el-dialog .el-table td.is-left .cell{text-align:left}
.shell .content .el-table th.is-right .cell,.shell .content .el-table td.is-right .cell,.el-dialog .el-table th.is-right .cell,.el-dialog .el-table td.is-right .cell{text-align:right;font-variant-numeric:tabular-nums}
.shell .content .el-pagination,.shell .content section .pagination{display:flex;justify-content:flex-end;align-items:center;margin:14px 0 0;padding:0;border:0;border-radius:0;background:transparent}
.shell .content section .pane{margin:0;padding:14px;background:var(--color-surface);border:1px solid var(--color-border);border-radius:var(--radius-lg);box-shadow:var(--shadow-card)}
.shell .content section .pane > .el-alert{margin:10px 0 14px}
.shell .content section .pane > .row{margin:0 0 10px}
.shell .content .el-tabs__header{margin-bottom:12px}
.shell .content .el-tabs__nav-wrap::after{background-color:var(--color-border)}
@media(max-width:700px){.shell .content section .toolbar{flex-wrap:wrap}.shell .content .el-tab-pane,.shell .content section > div:has(> .toolbar + .el-table),.shell .content .list-panel,.shell .content section .pane{min-height:0;padding:10px}.shell .content .el-pagination,.shell .content section .pagination{justify-content:flex-start;overflow-x:auto}}
@media(max-width:900px){.shell .content section .toolbar.list-query-toolbar .list-query-controls{flex:1 1 320px}.shell .content section .toolbar.list-query-toolbar .list-query-controls .el-input{flex:1 1 130px;min-width:96px}.shell .content section .toolbar.list-query-toolbar .list-query-controls .el-select{flex:0 1 124px;min-width:96px}}
@media(max-width:700px){.shell .content section .toolbar.list-query-toolbar .list-query-controls{flex:1 1 100%}.shell .content section .toolbar.list-query-toolbar .list-query-actions{flex:1 1 100%;margin-left:auto}}
.shell .workspace > .content{width:100%;max-width:none;margin:0;padding:16px}
@media(max-width:650px){.shell .workspace > .content{padding:12px}}
.shell .content .kicker,.shell .content .subheading,.shell .content .toolbar>span,.shell .content .toolbar small,.shell .content .list-caption,.shell .content .status-text,.shell .content .count,.shell .content .muted,.shell .content .empty p{color:var(--ui-text-secondary)}
.shell .content .el-table,.shell .content .el-table .cell,.shell .content .el-table .el-button,.shell .content .toolbar .el-button,.shell .content .toolbar .el-input__inner,.shell .content .toolbar .el-select__wrapper,.shell .content .toolbar .el-select__placeholder,.shell .content .toolbar .el-select__selected-item{font-size:var(--ui-common-size)}
.shell .content .toolbar{--ui-toolbar-height:calc(var(--ui-common-size) + 19px)}
.shell .content .toolbar .el-button{height:var(--ui-toolbar-height);min-height:0;padding:0 calc(var(--ui-common-size) * .9)}
.el-button.refresh-button{width:clamp(32px,1.85vw,38px);height:clamp(32px,1.85vw,38px);min-height:0;padding:0;border-radius:50%;flex:none}
.shell .content .toolbar .el-button.refresh-button{width:var(--ui-toolbar-height);height:var(--ui-toolbar-height);padding:0}
.shell .content .toolbar .el-input{--el-input-height:var(--ui-toolbar-height)}
.shell .content .toolbar .el-select__wrapper{min-height:var(--ui-toolbar-height)}
.shell{height:100vh;height:100dvh;min-height:0;overflow:hidden}
.shell-body{flex:1 1 0;min-width:0;min-height:0;display:flex;overflow:hidden}
.sidebar{height:100%;min-height:0;overflow:hidden}
.shell.is-mix-layout{flex-direction:column}
.shell.is-mix-layout .sidebar.mix-mobile-drawer{display:none}
.shell.is-mix-layout .workspace>header{display:none}
.mix-top-bar{flex:0 0 auto;height:clamp(54px,3.2vw,60px);padding:0 clamp(16px,1.6vw,24px);display:flex;align-items:center;justify-content:space-between;gap:16px;background:var(--color-surface);border-bottom:1px solid var(--color-border);color:var(--ui-text-secondary);position:relative;z-index:20}
.mix-top-leading{display:flex;align-items:center;gap:clamp(16px,1.6vw,28px);min-width:0;flex:1;height:100%}
.mix-top-bar .brand{padding:0;height:100%}
.mix-top-bar .brand .brand-cube{width:30px;height:30px;flex-basis:30px}
.mix-top-bar .brand strong{color:var(--ui-text-primary);font-size:15px}
.mix-top-bar .brand small{color:var(--ui-text-muted);margin-top:1px}
.mix-top-nav{display:flex;align-items:center;gap:2px;min-width:0;height:100%;overflow-x:auto;scrollbar-width:none}
.mix-top-nav::-webkit-scrollbar{display:none}
.mix-top-nav button{position:relative;height:100%;padding:0 12px;border:0;border-radius:0;background:transparent;color:var(--ui-text-body);display:inline-flex;align-items:center;gap:7px;font-size:var(--ui-navigation-size);font-weight:500;white-space:nowrap;cursor:pointer;transition:color .15s ease}
.mix-top-nav button:hover{color:var(--color-primary)}
.mix-top-nav button.active{color:var(--color-primary);font-weight:600}
.mix-top-nav button.active::after{content:"";position:absolute;left:12px;right:12px;bottom:0;height:2px;background:var(--color-primary)}
.mix-top-nav button .nav-icon{width:17px;height:17px;flex-basis:17px;opacity:.9}
.mix-top-nav button:focus-visible{outline:2px solid var(--color-primary);outline-offset:-2px}
.mix-top-bar .header-actions{flex:0 0 auto;gap:12px}
.mix-top-bar .status{color:var(--ui-text-secondary)}
.mix-top-bar .status i,.mix-top-bar .status i.offline{box-shadow:none}
.mix-top-bar .account-chip{border-left-color:var(--color-border);color:var(--ui-text-primary);padding-left:12px}
.mix-top-bar .account-avatar{background:var(--color-primary-soft);color:var(--color-primary)}
.mix-top-bar .logout-button{background:transparent;border-color:transparent;color:var(--ui-text-secondary)}
.mix-top-bar .logout-button:hover{background:#F5F7FA;color:var(--ui-text-primary)}
.mix-top-bar .logout-button:focus-visible{outline-color:var(--color-primary)}
.mix-secondary-sidebar{width:clamp(188px,10vw,216px);flex:0 0 clamp(188px,10vw,216px);height:100%;min-height:0;padding:12px 10px;display:flex;flex-direction:column;background:var(--color-surface);border-right:1px solid var(--color-border);overflow-y:auto;overscroll-behavior:contain;scrollbar-width:thin}
.mix-secondary-header{display:flex;align-items:center;justify-content:space-between;padding:4px 10px 10px;margin-bottom:6px;border-bottom:1px solid #F0F2F5;font-size:12px;font-weight:500;color:var(--ui-text-muted);letter-spacing:0}
.mix-secondary-header small{font-size:11.5px;font-weight:400;color:#98A3B3}
.mix-secondary-nav{display:grid;gap:2px}
.mix-secondary-nav button{position:relative;width:100%;min-height:36px;padding:0 10px;border:0;border-radius:var(--radius-md);background:transparent;color:var(--ui-text-body);display:flex;align-items:center;gap:9px;text-align:left;font-size:var(--ui-navigation-size);font-weight:400;cursor:pointer;transition:background .15s ease,color .15s ease}
.mix-secondary-nav button:hover{background:#F5F7FA;color:var(--ui-text-primary)}
.mix-secondary-nav button.active{background:var(--color-primary-soft);color:var(--color-primary);font-weight:500}
.mix-secondary-nav button.active::before{content:"";position:absolute;left:0;top:50%;width:3px;height:14px;border-radius:0 3px 3px 0;background:var(--color-primary);transform:translateY(-50%)}
.mix-secondary-nav button .nav-icon{width:17px;height:17px;flex-basis:17px;opacity:.9}
.mix-secondary-nav button.active .nav-icon{opacity:1}
.mix-secondary-nav button:focus-visible{outline:2px solid var(--color-primary);outline-offset:-2px}
.mix-sub-header{flex:0 0 auto;padding:10px 16px 0;display:flex;align-items:center;justify-content:space-between}
.brand{flex:0 0 auto}
.primary-nav{flex:1 1 auto;min-height:0;align-content:start;overflow-x:hidden;overflow-y:auto;overscroll-behavior:contain;scrollbar-width:thin;scrollbar-color:rgba(148,163,184,.35) transparent}
.workspace{height:100%;min-height:0;overflow:hidden;display:flex;flex-direction:column}
.workspace>header{flex:0 0 auto;position:relative;z-index:2}
.header-leading{display:flex;align-items:center;gap:12px;min-width:0;flex:1 1 auto}
.mobile-nav-trigger{display:none;align-items:center;justify-content:center;width:36px;height:36px;flex:0 0 36px;border:1px solid var(--color-border);border-radius:var(--radius-md);background:var(--color-surface);color:var(--ui-text-body);cursor:pointer}
.mobile-nav-trigger svg{width:18px;height:18px;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round}
.mobile-nav-trigger:focus-visible{outline:2px solid var(--color-primary);outline-offset:2px}
.shell .workspace>.content{flex:1 1 0;min-width:0;min-height:0;overflow:auto;overscroll-behavior:contain}
@media(max-width:760px){
  .shell{display:flex;flex-direction:column}
  .shell.is-mix-layout .mix-top-bar,.shell.is-mix-layout .mix-secondary-sidebar,.shell.is-mix-layout .mix-sub-header{display:none}
  .shell.is-mix-layout .sidebar.mix-mobile-drawer{display:flex}
  .shell.is-mix-layout .workspace>header{display:flex}
  .nav-layout-dropdown{display:none}
  .sidebar{position:fixed;z-index:51;inset:0 auto 0 0;width:min(280px,84vw);height:100vh;height:100dvh;min-height:0;padding:0 10px 14px;border-right:1px solid var(--color-sidebar-border);border-bottom:0;transform:translateX(-102%);transition:transform .2s ease,box-shadow .2s ease}
  .sidebar.mobile-open{transform:translateX(0);box-shadow:6px 0 24px rgba(15,23,42,.1)}
  .brand{padding:0 8px;height:54px}
  .pending{display:block}
  .primary-nav{display:grid;width:100%;margin:6px 0 8px;padding:0;overflow-x:hidden;overflow-y:auto;gap:2px}
  .primary-nav button{width:100%;min-height:40px;white-space:normal}
  .submenu{display:grid}
  .nav-backdrop{position:fixed;z-index:50;inset:0;border:0;background:rgba(15,23,42,.4);cursor:pointer}
  .workspace{width:100%;height:auto;flex:1 1 0}
  .workspace>header{min-height:54px;padding:10px 16px;gap:12px}
  .header-leading{flex:1 1 auto}
  .mobile-nav-trigger{display:inline-flex}
  .breadcrumbs{min-width:0;flex-wrap:wrap}
  .header-actions{gap:9px}
}
@media(max-width:420px){.workspace>header{align-items:flex-start;flex-direction:column}.header-leading{width:100%;min-width:0}.header-actions{width:100%;justify-content:flex-end;flex:0 0 auto}.breadcrumbs{padding-top:0}}
@media(prefers-reduced-motion:reduce){.sidebar{transition:none}}
.shell .content .el-input__inner,.shell .content .el-select__placeholder,.shell .content .el-select__selected-item,.shell .content .el-button,.shell .content .el-form-item__label,.shell .content .el-pagination,.el-dialog .el-input__inner,.el-dialog .el-textarea__inner,.el-dialog .el-select__placeholder,.el-dialog .el-select__selected-item,.el-dialog .el-button,.el-dialog .el-form-item__label,.el-dialog .el-table,.el-dialog .el-table .cell,.el-dialog .el-pagination,.el-select-dropdown__item{font-size:var(--ui-common-size)}
.el-dialog .el-dialog__title{font-size:16px}
.agent-header-btn{display:inline-flex;align-items:center;gap:5px;height:30px;padding:0 10px;border:1px solid var(--color-border-strong);border-radius:var(--radius-md);background:var(--color-surface);color:var(--ui-text-body);font-size:12.5px;font-weight:500;white-space:nowrap;cursor:pointer;transition:background .15s ease,border-color .15s ease,color .15s ease}
.agent-header-btn:hover{border-color:var(--color-primary);color:var(--color-primary)}
.agent-header-btn.active{background:var(--color-primary-soft);border-color:#B3D6FF;color:var(--color-primary)}
.mix-top-bar .agent-header-btn{background:var(--color-surface);border-color:var(--color-border-strong);color:var(--ui-text-body)}
.mix-top-bar .agent-header-btn:hover{border-color:var(--color-primary);color:var(--color-primary)}
.mix-top-bar .agent-header-btn.active{background:var(--color-primary-soft);border-color:#B3D6FF;color:var(--color-primary)}
.workspace{transition:margin-right .22s cubic-bezier(.22,1,.36,1)}
.workspace.agent-split-open{margin-right:var(--agent-panel-width,390px)}
.shell.is-mix-layout{--agent-top-offset:clamp(54px,3.2vw,60px)}
@media(max-width:760px){.shell.is-mix-layout{--agent-top-offset:0px}}
@media(max-width:1199px){.workspace.agent-split-open{margin-right:0}}
@media(prefers-reduced-motion:reduce){.workspace{transition:none}}
</style>

