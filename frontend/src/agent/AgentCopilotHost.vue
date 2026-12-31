<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  createSession,
  deleteSession,
  listSessions,
  updateSession,
} from './agent-api.js'
import { getPageContext } from './agent-bridge.js'
import AgentSessionSidebar from './AgentSessionSidebar.vue'
import AgentChatPanel from './AgentChatPanel.vue'

const NARROW_BREAKPOINT = 1200
const WIDTH_STORAGE_KEY = 'agent-copilot-width'
const DEFAULT_DRAWER_WIDTH = 420
const DEFAULT_SPLIT_WIDTH = 390
const MIN_PANEL_WIDTH = 360
const MAX_PANEL_WIDTH = 760
const KEY_STEP = 16
const FAB_SIZE = 48
const FAB_MARGIN = 8
const FAB_POSITION_KEY = 'agent-copilot-fab-position'
const FAB_DRAG_THRESHOLD = 5
const DEFAULT_SESSION_TITLE = '新对话'
const AUTO_TITLE_POLL_INTERVAL = 900
const AUTO_TITLE_POLL_MAX = 12

const props = defineProps({
  topOffset: { type: Number, default: 0 },
})

const emit = defineEmits(['mode-change'])

// Preferred mode chosen by user: 'closed' | 'drawer' | 'split'
const mode = ref('closed')
const isNarrow = ref(typeof window !== 'undefined' ? window.innerWidth < NARROW_BREAKPOINT : false)
const sidebarOpen = ref(false)
const allSessions = ref([])
const filteredSessions = ref([])
const sessionsLoading = ref(false)
const sessionKeyword = ref('')
const activeSessionId = ref(null)
let sessionsLoaded = false
let sessionsRequestSeq = 0
let refreshTimer = null
let autoTitleTimer = null
let autoTitleAttempts = 0

const displayedSessions = computed(() =>
  sessionKeyword.value.trim() ? filteredSessions.value : allSessions.value,
)

const effectiveMode = computed(() => {
  if (mode.value === 'closed') return 'closed'
  if (mode.value === 'split' && isNarrow.value) return 'drawer'
  return mode.value
})

const activeSession = computed(() => {
  const id = String(activeSessionId.value)
  return (
    allSessions.value.find(item => String(item.id) === id) ||
    filteredSessions.value.find(item => String(item.id) === id) ||
    null
  )
})

const totalPendingCount = computed(() =>
  allSessions.value.reduce((sum, item) => sum + (Number(item?.pendingCount) || 0), 0),
)

function readStoredWidth() {
  try {
    const raw = Number(window.localStorage.getItem(WIDTH_STORAGE_KEY))
    return Number.isFinite(raw) && raw > 0 ? raw : null
  } catch {
    return null
  }
}

const viewportWidth = ref(typeof window !== 'undefined' ? window.innerWidth : 1440)
// null = 使用当前模式的默认宽度；drawer 与 split 共用用户拖拽后的宽度
const customWidth = ref(typeof window !== 'undefined' ? readStoredWidth() : null)
const dragging = ref(false)

function maxPanelWidth() {
  return Math.max(Math.min(viewportWidth.value * 0.5, MAX_PANEL_WIDTH), MIN_PANEL_WIDTH)
}

function clampWidth(value) {
  const max = Math.min(maxPanelWidth(), viewportWidth.value)
  const min = Math.min(MIN_PANEL_WIDTH, viewportWidth.value)
  return Math.round(Math.min(Math.max(value, min), max))
}

const defaultWidth = computed(() =>
  effectiveMode.value === 'split' ? DEFAULT_SPLIT_WIDTH : DEFAULT_DRAWER_WIDTH,
)

const panelWidth = computed(() => {
  if (customWidth.value === null) return Math.min(defaultWidth.value, viewportWidth.value)
  return clampWidth(customWidth.value)
})

const panelStyle = computed(() => {
  const style = { width: `${panelWidth.value}px` }
  if (props.topOffset > 0) style.top = `${props.topOffset}px`
  return style
})

function persistWidth() {
  try {
    if (customWidth.value === null) window.localStorage.removeItem(WIDTH_STORAGE_KEY)
    else window.localStorage.setItem(WIDTH_STORAGE_KEY, String(customWidth.value))
  } catch {
    // localStorage 不可用时仅本次会话生效
  }
}

function syncWidthVar() {
  if (typeof document === 'undefined') return
  const root = document.documentElement
  if (effectiveMode.value === 'split') root.style.setProperty('--agent-panel-width', `${panelWidth.value}px`)
  else root.style.removeProperty('--agent-panel-width')
}

watch([effectiveMode, panelWidth], syncWidthVar, { immediate: true })

let dragStartX = 0
let dragStartWidth = 0

function onHandlePointerDown(event) {
  if (event.button !== undefined && event.button !== 0) return
  dragging.value = true
  dragStartX = event.clientX
  dragStartWidth = panelWidth.value
  event.currentTarget.setPointerCapture?.(event.pointerId)
  document.body.classList.add('agent-resizing')
  event.preventDefault()
}

function onHandlePointerMove(event) {
  if (!dragging.value) return
  customWidth.value = clampWidth(dragStartWidth + (dragStartX - event.clientX))
}

function endDrag(event) {
  if (!dragging.value) return
  dragging.value = false
  event?.currentTarget?.releasePointerCapture?.(event.pointerId)
  document.body.classList.remove('agent-resizing')
  persistWidth()
}

function resetWidth() {
  customWidth.value = null
  persistWidth()
}

function onHandleKeydown(event) {
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
  event.preventDefault()
  const delta = event.key === 'ArrowLeft' ? KEY_STEP : -KEY_STEP
  customWidth.value = clampWidth(panelWidth.value + delta)
  persistWidth()
}

// ---------- 悬浮机器人：可自由拖拽并记忆位置 ----------
function clampFabPosition(x, y) {
  const maxX = Math.max(FAB_MARGIN, window.innerWidth - FAB_SIZE - FAB_MARGIN)
  const maxY = Math.max(FAB_MARGIN, window.innerHeight - FAB_SIZE - FAB_MARGIN)
  return {
    x: Math.round(Math.min(Math.max(x, FAB_MARGIN), maxX)),
    y: Math.round(Math.min(Math.max(y, FAB_MARGIN), maxY)),
  }
}

function readStoredFabPosition() {
  if (typeof window === 'undefined') return null
  try {
    const raw = JSON.parse(window.localStorage.getItem(FAB_POSITION_KEY) || 'null')
    if (!raw || !Number.isFinite(raw.x) || !Number.isFinite(raw.y)) return null
    return clampFabPosition(raw.x, raw.y)
  } catch {
    return null
  }
}

const fabPosition = ref(readStoredFabPosition())
const fabDragging = ref(false)
let fabDrag = null
let fabJustDragged = false

const fabStyle = computed(() => {
  if (!fabPosition.value) return null
  return {
    left: `${fabPosition.value.x}px`,
    top: `${fabPosition.value.y}px`,
    right: 'auto',
    bottom: 'auto',
  }
})

function persistFabPosition() {
  if (!fabPosition.value) return
  try {
    window.localStorage.setItem(FAB_POSITION_KEY, JSON.stringify(fabPosition.value))
  } catch {
    // localStorage 不可用时仅本次会话生效
  }
}

function finishFabDrag(event) {
  if (!fabDrag || (event && event.pointerId !== fabDrag.pointerId)) return
  const moved = fabDrag.moved
  const pointerId = fabDrag.pointerId
  fabDrag = null
  fabDragging.value = false
  document.body.classList.remove('agent-fab-dragging')
  event?.currentTarget?.releasePointerCapture?.(pointerId)
  if (moved) {
    fabJustDragged = true
    persistFabPosition()
  }
}

function onFabPointerDown(event) {
  if (event.button !== undefined && event.button !== 0) return
  const rect = event.currentTarget.getBoundingClientRect()
  fabJustDragged = false
  fabDrag = {
    pointerId: event.pointerId,
    startX: event.clientX,
    startY: event.clientY,
    originX: rect.left,
    originY: rect.top,
    moved: false,
  }
  event.currentTarget.setPointerCapture?.(event.pointerId)
}

function onFabPointerMove(event) {
  if (!fabDrag || event.pointerId !== fabDrag.pointerId) return
  const dx = event.clientX - fabDrag.startX
  const dy = event.clientY - fabDrag.startY
  if (!fabDrag.moved && Math.hypot(dx, dy) < FAB_DRAG_THRESHOLD) return
  if (!fabDrag.moved) {
    fabDrag.moved = true
    fabDragging.value = true
    document.body.classList.add('agent-fab-dragging')
  }
  event.preventDefault()
  fabPosition.value = clampFabPosition(fabDrag.originX + dx, fabDrag.originY + dy)
}

function onFabClick() {
  if (fabJustDragged) {
    fabJustDragged = false
    return
  }
  open('drawer')
}

watch(
  effectiveMode,
  next => {
    emit('mode-change', next)
  },
  { immediate: true },
)

async function loadSessions(keyword = sessionKeyword.value) {
  const seq = ++sessionsRequestSeq
  const trimmed = String(keyword || '').trim()
  sessionsLoading.value = true
  try {
    const res = await listSessions({ keyword: trimmed || undefined, page: 1, size: 50 })
    if (seq !== sessionsRequestSeq) return
    const items = Array.isArray(res?.items) ? res.items : (Array.isArray(res) ? res : [])
    if (trimmed) {
      filteredSessions.value = items
      // Also keep full list hydrated if not loaded yet so pending badge stays accurate
      if (!allSessions.value.length && !sessionsLoaded) {
        void loadAllSessionsQuietly()
      }
    } else {
      allSessions.value = items
      filteredSessions.value = items
      sessionsLoaded = true
      if (activeSessionId.value && !items.some(s => String(s.id) === String(activeSessionId.value))) {
        activeSessionId.value = items[0]?.id ?? null
      } else if (!activeSessionId.value && items.length > 0) {
        activeSessionId.value = items[0].id
      }
    }
  } catch (err) {
    if (seq !== sessionsRequestSeq) return
    ElMessage.error(err?.message || '加载会话列表失败')
  } finally {
    if (seq === sessionsRequestSeq) sessionsLoading.value = false
  }
}

async function loadAllSessionsQuietly() {
  try {
    const res = await listSessions({ page: 1, size: 50 })
    const items = Array.isArray(res?.items) ? res.items : (Array.isArray(res) ? res : [])
    allSessions.value = items
    sessionsLoaded = true
  } catch {
    // Keep existing list on background refresh failure.
  }
}

async function reloadSessionLists() {
  if (sessionKeyword.value.trim()) {
    await loadAllSessionsQuietly()
    await loadSessions(sessionKeyword.value)
  } else {
    await loadSessions('')
  }
}

function clearAutoTitlePolling() {
  if (autoTitleTimer) {
    clearTimeout(autoTitleTimer)
    autoTitleTimer = null
  }
  autoTitleAttempts = 0
}

// 后端在首轮问答结束后异步生成会话标题，标题未更新前短轮询会话列表（最多约 10 秒）
function pollAutoTitleOnce() {
  const current = activeSession.value
  if (!current || current.title !== DEFAULT_SESSION_TITLE) return
  if (autoTitleAttempts >= AUTO_TITLE_POLL_MAX) return
  autoTitleAttempts += 1
  autoTitleTimer = setTimeout(async () => {
    autoTitleTimer = null
    await reloadSessionLists()
    if (activeSession.value?.title === DEFAULT_SESSION_TITLE) {
      pollAutoTitleOnce()
    } else {
      clearAutoTitlePolling()
    }
  }, AUTO_TITLE_POLL_INTERVAL)
}

function refreshSessionsSoon() {
  if (refreshTimer) return
  refreshTimer = setTimeout(async () => {
    refreshTimer = null
    await reloadSessionLists()
    if (activeSession.value?.title === DEFAULT_SESSION_TITLE) {
      clearAutoTitlePolling()
      pollAutoTitleOnce()
    }
  }, 80)
}

async function ensureSession(onCreated) {
  if (activeSessionId.value) return activeSessionId.value
  const created = await createSession({ context: getPageContext() || undefined })
  // Invalidate any in-flight listSessions response so it cannot overwrite the newly created session
  sessionsRequestSeq += 1
  allSessions.value = [created, ...allSessions.value.filter(item => item.id !== created.id)]
  if (!sessionKeyword.value.trim()) filteredSessions.value = allSessions.value
  if (typeof onCreated === 'function') onCreated(created.id)
  activeSessionId.value = created.id
  return created.id
}

async function handleCreateSession() {
  clearAutoTitlePolling()
  try {
    const created = await createSession({ context: getPageContext() || undefined })
    sessionsRequestSeq += 1
    allSessions.value = [created, ...allSessions.value.filter(item => item.id !== created.id)]
    if (!sessionKeyword.value.trim()) filteredSessions.value = allSessions.value
    activeSessionId.value = created.id
    sidebarOpen.value = false
  } catch (err) {
    ElMessage.error(err?.message || '新建对话失败')
  }
}

function handleSelectSession(session) {
  activeSessionId.value = session.id
  sidebarOpen.value = false
}

async function handleTogglePin(session) {
  try {
    await updateSession(session.id, { pinned: !session.pinned })
    if (sessionKeyword.value.trim()) void loadAllSessionsQuietly()
    await loadSessions()
  } catch (err) {
    ElMessage.error(err?.message || '更新置顶状态失败')
  }
}

async function handleRename({ id, title }) {
  clearAutoTitlePolling()
  try {
    await updateSession(id, { title })
    if (sessionKeyword.value.trim()) void loadAllSessionsQuietly()
    await loadSessions()
    ElMessage.success('会话已重命名')
  } catch (err) {
    ElMessage.error(err?.message || '重命名失败')
  }
}

async function handleDelete(session) {
  clearAutoTitlePolling()
  try {
    await deleteSession(session.id)
    ElMessage.success('会话已删除')
    if (String(activeSessionId.value) === String(session.id)) {
      activeSessionId.value = null
    }
    if (sessionKeyword.value.trim()) void loadAllSessionsQuietly()
    await loadSessions()
  } catch (err) {
    ElMessage.error(err?.message || '删除会话失败')
  }
}

function open(nextMode) {
  if (nextMode === 'drawer' || nextMode === 'split') {
    mode.value = nextMode
  } else if (mode.value === 'closed') {
    mode.value = 'drawer'
  }
  if (!sessionsLoaded) void loadSessions()
}

function close() {
  mode.value = 'closed'
  sidebarOpen.value = false
}

function toggle() {
  if (mode.value === 'closed') {
    open('drawer')
  } else {
    close()
  }
}

function setMode(nextMode) {
  if (nextMode === 'closed') close()
  else open(nextMode)
}

function toggleDockMode() {
  if (isNarrow.value) {
    ElMessage.info('窄屏模式下自动使用抽屉覆盖视图')
    return
  }
  mode.value = mode.value === 'split' ? 'drawer' : 'split'
}

function hasBlockingOverlayOrEditor(target) {
  const el = target instanceof Element ? target : null
  const active = document.activeElement instanceof Element ? document.activeElement : null
  if (el?.closest('.monaco-editor') || active?.closest('.monaco-editor')) {
    return true
  }
  const dialogs = document.querySelectorAll('.el-overlay-dialog')
  for (const overlay of dialogs) {
    const style = window.getComputedStyle(overlay)
    const parentOverlay = overlay.closest('.el-overlay')
    const parentVisible = !parentOverlay || window.getComputedStyle(parentOverlay).display !== 'none'
    if (
      parentVisible &&
      style.display !== 'none' &&
      style.visibility !== 'hidden' &&
      overlay.querySelector('.el-dialog')
    ) {
      return true
    }
  }
  return false
}

function onGlobalKeydown(event) {
  if (
    (event.ctrlKey || event.metaKey) &&
    !event.shiftKey &&
    !event.altKey &&
    !event.isComposing &&
    event.key?.toLowerCase() === 'i'
  ) {
    if (hasBlockingOverlayOrEditor(event.target)) return
    event.preventDefault()
    toggle()
  }
}

function onResize() {
  isNarrow.value = window.innerWidth < NARROW_BREAKPOINT
  viewportWidth.value = window.innerWidth
  if (fabPosition.value) fabPosition.value = clampFabPosition(fabPosition.value.x, fabPosition.value.y)
}

onMounted(() => {
  window.addEventListener('keydown', onGlobalKeydown)
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  if (refreshTimer) {
    clearTimeout(refreshTimer)
    refreshTimer = null
  }
  clearAutoTitlePolling()
  window.removeEventListener('keydown', onGlobalKeydown)
  window.removeEventListener('resize', onResize)
  document.body.classList.remove('agent-resizing')
  document.body.classList.remove('agent-fab-dragging')
  document.documentElement.style.removeProperty('--agent-panel-width')
  emit('mode-change', 'closed')
})

defineExpose({ open, close, toggle, setMode, mode, effectiveMode })
</script>

<template>
  <div class="agent-copilot-host">
    <button
      v-if="effectiveMode === 'closed'"
      type="button"
      class="agent-fab"
      :class="{ 'is-dragging': fabDragging }"
      :style="fabStyle"
      title="AI 助手 · 点击打开（Ctrl+I），拖拽可移动位置"
      aria-label="打开 DataSphere AI 助手（Ctrl+I），可拖拽移动位置"
      @pointerdown="onFabPointerDown"
      @pointermove="onFabPointerMove"
      @pointerup="finishFabDrag"
      @pointercancel="finishFabDrag"
      @click="onFabClick"
    >
      <svg class="fab-robot" viewBox="0 0 24 24" aria-hidden="true">
        <defs>
          <linearGradient id="fab-head-grad" x1="8" y1="5" x2="16" y2="21" gradientUnits="userSpaceOnUse">
            <stop stop-color="#ffffff" />
            <stop offset="1" stop-color="#d6e6ff" />
          </linearGradient>
          <linearGradient id="fab-visor-grad" x1="8" y1="9" x2="16" y2="17" gradientUnits="userSpaceOnUse">
            <stop stop-color="#1746a8" />
            <stop offset="1" stop-color="#0a2a70" />
          </linearGradient>
        </defs>
        <!-- 天线 -->
        <path d="M12 4.7V6.8" stroke="#d7e8ff" stroke-width="1.5" stroke-linecap="round" />
        <circle cx="12" cy="3.4" r="1.45" fill="#ffd666" />
        <!-- 耳朵 -->
        <rect x="1.6" y="10.3" width="2.4" height="4.6" rx="1.2" fill="#d4e4ff" />
        <rect x="20" y="10.3" width="2.4" height="4.6" rx="1.2" fill="#d4e4ff" />
        <!-- 头部 -->
        <rect x="3.2" y="6.7" width="17.6" height="13.6" rx="5.2" fill="url(#fab-head-grad)" />
        <!-- 面屏 -->
        <rect x="5.9" y="9.3" width="12.2" height="7.6" rx="3.4" fill="url(#fab-visor-grad)" />
        <!-- 眼睛 -->
        <circle cx="9.6" cy="12.4" r="1.35" fill="#7fe6ff" />
        <circle cx="14.4" cy="12.4" r="1.35" fill="#7fe6ff" />
        <circle cx="9.15" cy="11.95" r="0.45" fill="#ffffff" opacity="0.85" />
        <circle cx="13.95" cy="11.95" r="0.45" fill="#ffffff" opacity="0.85" />
        <!-- 微笑 -->
        <path
          d="M10.6 15.1c.9.8 1.9.8 2.8 0"
          fill="none"
          stroke="#7fe6ff"
          stroke-width="1.05"
          stroke-linecap="round"
        />
      </svg>
      <span v-if="totalPendingCount > 0" class="fab-badge">{{ totalPendingCount }}</span>
    </button>

    <transition name="agent-backdrop">
      <div
        v-if="effectiveMode === 'drawer'"
        class="agent-drawer-backdrop"
        aria-hidden="true"
        @click="close"
      ></div>
    </transition>

    <transition name="agent-panel-slide">
      <section
        v-if="effectiveMode !== 'closed'"
        class="agent-panel"
        :class="`is-${effectiveMode}`"
        :style="panelStyle"
        role="complementary"
        aria-label="DataSphere AI 助手"
      >
        <div
          class="agent-resize-handle"
          :class="{ dragging }"
          role="separator"
          aria-orientation="vertical"
          aria-label="调整 AI 助手宽度（左右方向键微调，双击恢复默认）"
          :aria-valuenow="panelWidth"
          :aria-valuemin="MIN_PANEL_WIDTH"
          :aria-valuemax="Math.round(maxPanelWidth())"
          tabindex="0"
          title="拖拽调整宽度，双击恢复默认"
          @pointerdown="onHandlePointerDown"
          @pointermove="onHandlePointerMove"
          @pointerup="endDrag"
          @pointercancel="endDrag"
          @dblclick="resetWidth"
          @keydown="onHandleKeydown"
        ></div>
        <div v-if="dragging" class="agent-resize-shield" aria-hidden="true"></div>
        <header class="agent-panel-header">          <div class="header-brand">
            <span class="brand-spark" aria-hidden="true">✦</span>
            <strong>DataSphere AI 助手</strong>
          </div>
          <div class="header-tools">
            <button
              type="button"
              class="tool-btn"
              :class="{ active: sidebarOpen }"
              title="个人会话列表"
              aria-label="切换个人会话列表"
              @click="sidebarOpen = !sidebarOpen"
            >
              <svg viewBox="0 0 20 20" aria-hidden="true">
                <path d="M3 5h14M3 10h10M3 15h7" />
              </svg>
              <span v-if="totalPendingCount > 0" class="tool-dot"></span>
            </button>
            <button
              type="button"
              class="tool-btn"
              :disabled="isNarrow"
              :title="effectiveMode === 'split' ? '切换为抽屉模式' : '切换为分屏模式'"
              :aria-label="effectiveMode === 'split' ? '切换为抽屉模式' : '切换为分屏模式'"
              @click="toggleDockMode"
            >
              <svg v-if="effectiveMode === 'split'" viewBox="0 0 20 20" aria-hidden="true">
                <rect x="3" y="4" width="14" height="12" rx="2" />
                <path d="M12 4v12" />
              </svg>
              <svg v-else viewBox="0 0 20 20" aria-hidden="true">
                <rect x="3" y="4" width="14" height="12" rx="2" />
                <path d="M11 7h4v6h-4z" fill="currentColor" opacity="0.35" />
              </svg>
            </button>
            <button
              type="button"
              class="tool-btn"
              title="新建对话"
              aria-label="新建对话"
              @click="handleCreateSession"
            >
              <svg viewBox="0 0 20 20" aria-hidden="true">
                <path d="M10 4v12M4 10h12" />
              </svg>
            </button>
            <button
              type="button"
              class="tool-btn close"
              title="关闭（Ctrl+I）"
              aria-label="关闭 AI 助手"
              @click="close"
            >
              <svg viewBox="0 0 20 20" aria-hidden="true">
                <path d="m5 5 10 10M15 5 5 15" />
              </svg>
            </button>
          </div>
        </header>

        <div class="agent-panel-body">
          <transition name="sidebar-slide">
            <div v-if="sidebarOpen" class="sidebar-drawer-wrap">
              <div class="sidebar-overlay-scrim" @click="sidebarOpen = false"></div>
              <div class="sidebar-drawer">
                <AgentSessionSidebar
                  :sessions="displayedSessions"
                  :active-id="activeSessionId"
                  :loading="sessionsLoading"
                  v-model:keyword="sessionKeyword"
                  @search="kw => loadSessions(kw)"
                  @select="handleSelectSession"
                  @create="handleCreateSession"
                  @toggle-pin="handleTogglePin"
                  @rename="handleRename"
                  @delete="handleDelete"
                />
              </div>
            </div>
          </transition>

          <AgentChatPanel
            :session-id="activeSessionId"
            :session-title="activeSession?.title || ''"
            :ensure-session="ensureSession"
            @session-updated="refreshSessionsSoon"
            @pending-change="refreshSessionsSoon"
          />
        </div>
      </section>
    </transition>
  </div>
</template>

<style scoped>
.agent-fab {
  position: fixed;
  right: 22px;
  bottom: 72px;
  z-index: 45;
  width: 48px;
  height: 48px;
  padding: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  border-radius: 50%;
  background: linear-gradient(145deg, #62adff 0%, #1677ff 52%, #0b5ee0 100%);
  color: #ffffff;
  cursor: grab;
  touch-action: none;
  user-select: none;
  -webkit-tap-highlight-color: transparent;
  box-shadow:
    0 0 0 1px rgba(22, 119, 255, 0.14),
    0 10px 22px -6px rgba(22, 119, 255, 0.55),
    inset 0 1.5px 1px rgba(255, 255, 255, 0.42);
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}

.agent-fab:hover {
  transform: translateY(-2px) scale(1.03);
  box-shadow:
    0 0 0 1px rgba(22, 119, 255, 0.16),
    0 14px 26px -6px rgba(22, 119, 255, 0.58),
    inset 0 1.5px 1px rgba(255, 255, 255, 0.42);
}

.agent-fab:active {
  transform: scale(0.96);
}

.agent-fab:focus-visible {
  outline: 2px solid rgba(22, 119, 255, 0.55);
  outline-offset: 3px;
}

.agent-fab.is-dragging {
  cursor: grabbing;
  transform: scale(1.08);
  transition: box-shadow 0.18s ease;
  box-shadow:
    0 0 0 1px rgba(22, 119, 255, 0.18),
    0 18px 32px -8px rgba(12, 64, 158, 0.5),
    inset 0 1.5px 1px rgba(255, 255, 255, 0.42);
}

.fab-robot {
  position: relative;
  display: block;
  width: 29px;
  height: 29px;
  filter: drop-shadow(0 1px 1px rgba(9, 46, 120, 0.28));
}

.fab-badge {
  position: absolute;
  top: -3px;
  right: -3px;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 999px;
  background: #f5222d;
  border: 2px solid #ffffff;
  color: #ffffff;
  font-size: 10px;
  font-weight: 600;
  line-height: 1;
  pointer-events: none;
}

.agent-drawer-backdrop {
  position: fixed;
  inset: 0;
  z-index: 44;
  background: rgba(15, 23, 42, 0.32);
}

.agent-panel {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: 45;
  display: flex;
  flex-direction: column;
  background: #ffffff;
  border-left: 1px solid var(--color-border, #ebeef5);
  overflow: hidden;
}

.agent-panel.is-drawer {
  box-shadow: -6px 0 24px rgba(15, 23, 42, 0.08);
}

.agent-panel.is-split {
  top: var(--agent-top-offset, 0px);
  z-index: 30;
  box-shadow: -2px 0 10px rgba(15, 23, 42, 0.04);
}

.agent-panel-header {
  flex: none;
  height: 52px;
  padding: 0 10px 0 14px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  background: #ffffff;
  color: var(--ui-text-primary, #1d2129);
  border-bottom: 1px solid var(--color-border, #ebeef5);
}

.header-brand {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.brand-spark {
  width: 24px;
  height: 24px;
  flex: none;
  display: grid;
  place-items: center;
  border-radius: 6px;
  background: var(--color-primary-soft, #e8f3ff);
  color: var(--color-primary, #1677ff);
  font-size: 13px;
}

.header-brand strong {
  font-size: 14px;
  font-weight: 600;
  color: var(--ui-text-primary, #1d2129);
  letter-spacing: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.header-tools {
  display: flex;
  align-items: center;
  gap: 4px;
}

.tool-btn {
  position: relative;
  width: 30px;
  height: 30px;
  padding: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: #7a8699;
  cursor: pointer;
  transition: background 0.14s ease, color 0.14s ease;
}

.tool-btn svg {
  width: 16px;
  height: 16px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.75;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.tool-btn:hover:not(:disabled),
.tool-btn.active {
  background: #f2f4f7;
  color: var(--ui-text-primary, #1d2129);
}

.tool-btn.close:hover {
  background: #fff1f0;
  color: #cf1322;
}

.tool-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.tool-dot {
  position: absolute;
  top: 5px;
  right: 5px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #f5222d;
  border: 1px solid #ffffff;
}

.agent-panel-body {
  position: relative;
  flex: 1;
  min-height: 0;
  min-width: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.sidebar-drawer-wrap {
  position: absolute;
  inset: 0;
  z-index: 15;
  display: flex;
}

.sidebar-overlay-scrim {
  position: absolute;
  inset: 0;
  background: rgba(15, 23, 42, 0.24);
}

.sidebar-drawer {
  position: relative;
  z-index: 1;
  width: min(268px, 84%);
  height: 100%;
  box-shadow: 4px 0 16px rgba(15, 23, 42, 0.08);
}

.agent-panel-slide-enter-active,
.agent-panel-slide-leave-active {
  transition: transform 0.22s cubic-bezier(0.22, 1, 0.36, 1);
}

.agent-panel-slide-enter-from,
.agent-panel-slide-leave-to {
  transform: translateX(100%);
}

.agent-backdrop-enter-active,
.agent-backdrop-leave-active {
  transition: opacity 0.2s ease;
}

.agent-backdrop-enter-from,
.agent-backdrop-leave-to {
  opacity: 0;
}

.sidebar-slide-enter-active,
.sidebar-slide-leave-active {
  transition: opacity 0.18s ease;
}

.sidebar-slide-enter-active .sidebar-drawer,
.sidebar-slide-leave-active .sidebar-drawer {
  transition: transform 0.18s ease;
}

.sidebar-slide-enter-from,
.sidebar-slide-leave-to {
  opacity: 0;
}

.sidebar-slide-enter-from .sidebar-drawer,
.sidebar-slide-leave-to .sidebar-drawer {
  transform: translateX(-100%);
}

.agent-resize-handle {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  z-index: 20;
  width: 8px;
  cursor: col-resize;
  touch-action: none;
  background: transparent;
  outline: none;
}

/* 拖拽指示线：默认隐藏，悬停/拖拽时仅显示一条贴边的细线 */
.agent-resize-handle::before {
  content: '';
  position: absolute;
  top: 14px;
  bottom: 14px;
  left: 1px;
  width: 2px;
  border-radius: 999px;
  background: transparent;
  opacity: 0;
  transform: scaleY(0.9);
  transform-origin: center;
  transition: opacity 0.16s ease, background 0.16s ease, transform 0.16s ease;
}

.agent-resize-handle:hover::before,
.agent-resize-handle:focus-visible::before {
  opacity: 1;
  background: rgba(22, 119, 255, 0.32);
  transform: scaleY(1);
}

.agent-resize-handle.dragging::before {
  opacity: 1;
  background: var(--color-primary, #1677ff);
  box-shadow: 0 0 0 3px rgba(22, 119, 255, 0.1);
  transform: scaleY(1);
}

.agent-resize-handle:focus-visible {
  outline: none;
}

.agent-resize-shield {
  position: fixed;
  inset: 0;
  z-index: 100;
  cursor: col-resize;
}

:global(body.agent-resizing) {
  user-select: none;
  cursor: col-resize;
}

:global(body.agent-fab-dragging) {
  user-select: none;
  cursor: grabbing;
}

@media (prefers-reduced-motion: reduce) {
  .agent-panel-slide-enter-active,
  .agent-panel-slide-leave-active,
  .agent-backdrop-enter-active,
  .agent-backdrop-leave-active,
  .sidebar-slide-enter-active,
  .sidebar-slide-leave-active {
    transition: none;
  }
}
</style>
