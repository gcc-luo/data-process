<script setup>
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'

const props = defineProps({
  sessions: { type: Array, default: () => [] },
  activeId: { type: [Number, String], default: null },
  loading: { type: Boolean, default: false },
  keyword: { type: String, default: '' },
})

const emit = defineEmits([
  'update:keyword',
  'search',
  'select',
  'create',
  'toggle-pin',
  'rename',
  'delete',
])

const localKeyword = ref(props.keyword || '')
const editingId = ref(null)
const editingTitle = ref('')
const editInputRef = ref(null)
let searchTimer = null
let cancellingEdit = false

watch(
  () => props.keyword,
  value => {
    if (value !== localKeyword.value) localKeyword.value = value || ''
  },
)

onBeforeUnmount(() => {
  if (searchTimer) {
    clearTimeout(searchTimer)
    searchTimer = null
  }
})

function onKeywordInput(value) {
  emit('update:keyword', value)
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    emit('search', value.trim())
  }, 280)
}

function triggerSearch() {
  if (searchTimer) {
    clearTimeout(searchTimer)
    searchTimer = null
  }
  emit('update:keyword', localKeyword.value)
  emit('search', localKeyword.value.trim())
}

function formatTime(raw) {
  if (!raw) return ''
  const date = new Date(raw)
  if (Number.isNaN(date.getTime())) return ''
  const now = new Date()
  const pad = n => String(n).padStart(2, '0')
  const sameDay =
    date.getFullYear() === now.getFullYear() &&
    date.getMonth() === now.getMonth() &&
    date.getDate() === now.getDate()
  if (sameDay) return `${pad(date.getHours())}:${pad(date.getMinutes())}`
  if (date.getFullYear() === now.getFullYear()) {
    return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
  }
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

function startRename(session) {
  cancellingEdit = false
  editingId.value = session.id
  editingTitle.value = session.title || ''
  nextTick(() => {
    const el = Array.isArray(editInputRef.value) ? editInputRef.value[0] : editInputRef.value
    if (el) {
      el.focus()
      el.select?.()
    }
  })
}

function cancelRename() {
  cancellingEdit = true
  editingId.value = null
  editingTitle.value = ''
}

function saveRename(session) {
  if (cancellingEdit) {
    cancellingEdit = false
    return
  }
  if (editingId.value !== session.id) return
  const nextTitle = editingTitle.value.trim()
  const prevTitle = (session.title || '').trim()
  editingId.value = null
  editingTitle.value = ''
  if (!nextTitle || nextTitle === prevTitle) return
  emit('rename', { id: session.id, title: nextTitle })
}

async function confirmDelete(session) {
  const title = session.title || `会话 #${session.id}`
  try {
    await ElMessageBox.confirm(
      `确定删除会话“${title}”吗？删除后该会话内的对话记录与待确认操作将不可恢复。`,
      '删除会话',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
    emit('delete', session)
  } catch {
    // User cancelled or dismissed modal; do not delete.
  }
}
</script>

<template>
  <aside class="agent-session-sidebar" aria-label="个人会话列表">
    <div class="sidebar-top">
      <button type="button" class="new-chat-btn" @click="emit('create')">
        <svg viewBox="0 0 20 20" aria-hidden="true">
          <path d="M10 4v12M4 10h12" />
        </svg>
        <span>新建对话</span>
      </button>
      <div class="session-search">
        <el-input
          v-model="localKeyword"
          size="small"
          clearable
          placeholder="搜索会话..."
          aria-label="搜索个人会话"
          @input="onKeywordInput"
          @keyup.enter="triggerSearch"
          @clear="triggerSearch"
        />
        <button
          type="button"
          class="search-trigger"
          title="搜索"
          aria-label="搜索会话"
          @click="triggerSearch"
        >
          <svg viewBox="0 0 20 20" aria-hidden="true">
            <circle cx="9" cy="9" r="5.5" />
            <path d="m13.5 13.5 3.5 3.5" />
          </svg>
        </button>
      </div>
    </div>

    <div class="session-list-scroll" v-loading="loading">
      <div v-if="!loading && sessions.length === 0" class="session-empty">
        <div class="empty-icon" aria-hidden="true">
          <svg viewBox="0 0 24 24">
            <path d="M5 6.5A2.5 2.5 0 0 1 7.5 4h9A2.5 2.5 0 0 1 19 6.5v7A2.5 2.5 0 0 1 16.5 16H10l-4 3.5V16H7.5A2.5 2.5 0 0 1 5 13.5v-7Z" />
          </svg>
        </div>
        <p>{{ localKeyword.trim() ? '未找到匹配的会话' : '暂无历史会话，点击上方新建对话' }}</p>
      </div>

      <ul v-else class="session-list">
        <li
          v-for="session in sessions"
          :key="session.id"
          class="session-item"
          :class="{ active: String(session.id) === String(activeId), pinned: session.pinned }"
          @click="editingId !== session.id && emit('select', session)"
        >
          <div class="session-main">
            <template v-if="editingId === session.id">
              <input
                ref="editInputRef"
                v-model="editingTitle"
                type="text"
                class="rename-input"
                maxlength="120"
                aria-label="重命名会话"
                @click.stop
                @keyup.enter.stop="saveRename(session)"
                @keyup.esc.stop="cancelRename"
                @blur="saveRename(session)"
              />
            </template>
            <template v-else>
              <div class="session-title-row">
                <span v-if="session.pinned" class="pin-dot" title="已置顶" aria-label="已置顶">
                  <svg viewBox="0 0 16 16" aria-hidden="true">
                    <path d="m9.8 2.2 4 4-1.3 1.3-1-.5-2.7 2.7.5 2.2-1.2 1.2-2.2-2.2L2.8 14l-.8-.8 3.1-3.1-2.2-2.2 1.2-1.2 2.2.5L9 4.5l-.5-1 1.3-1.3Z" />
                  </svg>
                </span>
                <span class="session-title" :title="session.title" @dblclick.stop="startRename(session)">
                  {{ session.title || '新对话' }}
                </span>
                <span
                  v-if="session.pendingCount > 0"
                  class="pending-badge"
                  :title="`${session.pendingCount} 个待确认操作`"
                >
                  {{ session.pendingCount > 99 ? '99+' : session.pendingCount }}
                </span>
              </div>
              <div class="session-meta">
                <span>{{ formatTime(session.lastMessageAt || session.updatedAt || session.createdAt) }}</span>
              </div>
            </template>
          </div>

          <div v-if="editingId !== session.id" class="session-actions" @click.stop>
            <button
              type="button"
              class="icon-btn"
              :class="{ 'is-active': session.pinned }"
              :title="session.pinned ? '取消置顶' : '置顶会话'"
              :aria-label="session.pinned ? '取消置顶' : '置顶会话'"
              @click="emit('toggle-pin', session)"
            >
              <svg viewBox="0 0 16 16" aria-hidden="true">
                <path d="m9.8 2.2 4 4-1.3 1.3-1-.5-2.7 2.7.5 2.2-1.2 1.2-2.2-2.2L2.8 14l-.8-.8 3.1-3.1-2.2-2.2 1.2-1.2 2.2.5L9 4.5l-.5-1 1.3-1.3Z" />
              </svg>
            </button>
            <button
              type="button"
              class="icon-btn"
              title="重命名"
              aria-label="重命名会话"
              @click="startRename(session)"
            >
              <svg viewBox="0 0 16 16" aria-hidden="true">
                <path d="M11.3 2.5a1.5 1.5 0 0 1 2.1 2.1L6 12l-3.1.8.8-3.1 7.6-7.2Z" />
              </svg>
            </button>
            <button
              type="button"
              class="icon-btn danger"
              title="删除会话"
              aria-label="删除会话"
              @click="confirmDelete(session)"
            >
              <svg viewBox="0 0 16 16" aria-hidden="true">
                <path d="M3 4.5h10M6 4.5V3a1 1 0 0 1 1-1h2a1 1 0 0 1 1 1v1.5M5 4.5l.6 8.5a1 1 0 0 0 1 .9h2.8a1 1 0 0 0 1-.9l.6-8.5" />
              </svg>
            </button>
          </div>
        </li>
      </ul>
    </div>
  </aside>
</template>

<style scoped>
.agent-session-sidebar {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  min-width: 0;
  background: #f7f9fc;
  border-right: 1px solid var(--color-border, #ebeef5);
}

.sidebar-top {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  border-bottom: 1px solid var(--color-border, #ebeef5);
  background: #ffffff;
}

.new-chat-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  width: 100%;
  height: 34px;
  padding: 0 12px;
  border: 0;
  border-radius: 6px;
  background: var(--color-primary, #1677ff);
  color: #ffffff;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.15s ease;
}

.new-chat-btn svg {
  width: 15px;
  height: 15px;
  fill: none;
  stroke: currentColor;
  stroke-width: 2;
  stroke-linecap: round;
}

.new-chat-btn:hover {
  background: var(--color-primary-hover, #4096ff);
}

.new-chat-btn:active {
  background: var(--color-primary-active, #0958d9);
}

.session-search {
  display: flex;
  align-items: center;
  gap: 6px;
}

.session-search :deep(.el-input) {
  flex: 1;
  min-width: 0;
}

.search-trigger {
  flex: none;
  width: 28px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--color-border, #e2e8f0);
  border-radius: 6px;
  background: #ffffff;
  color: var(--ui-text-secondary, #475569);
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background 0.15s ease;
}

.search-trigger:hover {
  border-color: var(--color-primary, #1677ff);
  color: var(--color-primary, #1677ff);
  background: var(--color-primary-soft, #edf5ff);
}

.search-trigger svg {
  width: 14px;
  height: 14px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linecap: round;
}

.session-list-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px;
  overscroll-behavior: contain;
}

.session-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 36px 12px;
  text-align: center;
  color: var(--ui-text-muted, #64748b);
  font-size: 12.5px;
}

.empty-icon svg {
  width: 28px;
  height: 28px;
  fill: none;
  stroke: #94a3b8;
  stroke-width: 1.5;
  stroke-linejoin: round;
}

.session-empty p {
  margin: 0;
  line-height: 1.5;
}

.session-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.session-item {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 8px 9px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  cursor: pointer;
  transition: background 0.14s ease, border-color 0.14s ease;
}

.session-item:hover {
  background: #ffffff;
  border-color: var(--color-border, #e2e8f0);
}

.session-item.active {
  background: var(--color-primary-soft, #edf5ff);
  border-color: #bfdbfe;
}

.session-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.session-title-row {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
}

.pin-dot {
  flex: none;
  display: inline-flex;
  color: var(--color-primary, #1677ff);
}

.pin-dot svg {
  width: 12px;
  height: 12px;
  fill: currentColor;
}

.session-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
  color: var(--ui-text-primary, #0f172a);
}

.session-item.active .session-title {
  color: var(--color-primary-active, #0958d9);
  font-weight: 600;
}

.pending-badge {
  flex: none;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 999px;
  background: #d97706;
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.session-meta {
  font-size: 11.5px;
  color: var(--ui-text-muted, #64748b);
  font-variant-numeric: tabular-nums;
}

.session-actions {
  flex: none;
  display: flex;
  align-items: center;
  gap: 2px;
  opacity: 0;
  transition: opacity 0.14s ease;
}

.session-item:hover .session-actions,
.session-item:focus-within .session-actions,
.session-item.active .session-actions {
  opacity: 1;
}

.icon-btn {
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--ui-text-muted, #64748b);
  cursor: pointer;
  padding: 0;
}

.icon-btn svg {
  width: 13px;
  height: 13px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.65;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.icon-btn:hover {
  background: rgba(15, 23, 42, 0.06);
  color: var(--ui-text-primary, #0f172a);
}

.icon-btn.is-active {
  color: var(--color-primary, #1677ff);
}

.icon-btn.is-active svg {
  fill: currentColor;
}

.icon-btn.danger:hover {
  background: #fee2e2;
  color: #dc2626;
}

.rename-input {
  width: 100%;
  height: 26px;
  padding: 0 7px;
  border: 1px solid var(--color-primary, #1677ff);
  border-radius: 5px;
  background: #ffffff;
  color: var(--ui-text-primary, #0f172a);
  font: inherit;
  font-size: 13px;
  outline: none;
  box-shadow: 0 0 0 2px rgba(22, 119, 255, 0.14);
}
</style>
