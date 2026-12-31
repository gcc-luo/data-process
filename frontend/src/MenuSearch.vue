<template>
  <el-tooltip :content="tooltip" placement="bottom" :show-after="400">
    <button type="button" :class="['menu-search-trigger', { compact }]" :aria-label="tooltip" @click="show">
      <svg class="trigger-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M10.5 4a6.5 6.5 0 1 0 0 13 6.5 6.5 0 0 0 0-13Zm5 11 4.5 4.5" /></svg>
      <template v-if="!compact">
        <span class="trigger-text">搜索菜单</span>
        <kbd class="trigger-kbd">{{ shortcut }} K</kbd>
      </template>
    </button>
  </el-tooltip>

  <Teleport to="body">
    <Transition name="menu-search-fade">
      <div v-if="open" class="menu-search-overlay" @mousedown.self="close">
        <div class="menu-search-modal" role="dialog" aria-modal="true" aria-label="搜索菜单">
          <div class="search-box">
            <svg class="input-icon" viewBox="0 0 24 24" aria-hidden="true"><path d="M10.5 4a6.5 6.5 0 1 0 0 13 6.5 6.5 0 0 0 0-13Zm5 11 4.5 4.5" /></svg>
            <input
              ref="inputRef"
              v-model="keyword"
              class="search-input"
              type="text"
              autocomplete="off"
              spellcheck="false"
              placeholder="搜索页面名称、模块或分组…"
              aria-label="搜索菜单"
              @keydown="onKeydown"
            />
            <button v-if="keyword" type="button" class="input-clear" aria-label="清空关键字" @click="clearKeyword">
              <svg viewBox="0 0 20 20" aria-hidden="true"><path d="m5 5 10 10M15 5 5 15" /></svg>
            </button>
          </div>

          <div class="result-title">
            {{ keyword.trim() ? `找到 ${results.length} 个结果` : `全部菜单（${results.length}）` }}
          </div>

          <ul ref="listRef" class="result-list">
            <li
              v-for="(item, index) in results"
              :key="`${item.section}:${item.child || ''}`"
              :class="['result-item', { active: index === activeIndex }]"
              @mouseenter="activeIndex = index"
              @click="go(item)"
            >
              <span class="item-icon">
                <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="item.icon" /></svg>
              </span>
              <span class="item-main">
                <span class="item-title">
                  <template v-for="(part, partIndex) in highlightTitle(item.title, keyword)" :key="partIndex">
                    <mark v-if="part.hit">{{ part.text }}</mark>
                    <template v-else>{{ part.text }}</template>
                  </template>
                </span>
                <span class="item-chain">{{ item.chain }}</span>
              </span>
              <svg v-if="index === activeIndex" class="item-enter" viewBox="0 0 24 24" aria-hidden="true">
                <path d="M9 10 4 15l5 5M4 15h11a5 5 0 0 0 5-5V4" />
              </svg>
            </li>
            <li v-if="!results.length" class="empty">
              {{ keyword.trim() ? '没有匹配的页面' : '暂无可用菜单' }}
            </li>
          </ul>

          <div class="footer-tip">
            <span><kbd>↑</kbd><kbd>↓</kbd> 选择</span>
            <span><kbd>Enter</kbd> 打开</span>
            <span><kbd>Esc</kbd> 关闭</span>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { buildSearchPages, highlightTitle, searchPages } from './menu-search.js'

/**
 * 菜单搜索：按页面名称、所属模块搜索当前用户可访问的页面，⌘/Ctrl + K 打开；
 * 没有输入时按菜单顺序显示全部可访问页面，交互与柠檬 ERP 菜单搜索一致。
 */
const props = defineProps({
  menus: { type: Array, default: () => [] },
  compact: { type: Boolean, default: false },
})
const emit = defineEmits(['select'])

const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent || '')
const shortcut = isMac ? '⌘' : 'Ctrl'
const tooltip = computed(() => `搜索菜单（${shortcut} + K）`)

const open = ref(false)
const keyword = ref('')
const activeIndex = ref(0)
const inputRef = ref(null)
const listRef = ref(null)

const pages = computed(() => buildSearchPages(props.menus))
const results = computed(() => searchPages(pages.value, keyword.value))
watch(results, () => { activeIndex.value = 0 })

function clearKeyword() {
  keyword.value = ''
  inputRef.value?.focus()
}

function show() {
  keyword.value = ''
  activeIndex.value = 0
  open.value = true
}

function close() {
  open.value = false
}

// 等弹窗渲染、过渡开始后再聚焦输入框
watch(open, visible => {
  if (!visible) return
  setTimeout(() => inputRef.value?.focus(), 50)
})

function go(item) {
  if (!item) return
  open.value = false
  emit('select', { section: item.section, child: item.child })
}

function onKeydown(event) {
  const count = results.value.length
  if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault()
    if (!count) return
    activeIndex.value = (activeIndex.value + (event.key === 'ArrowDown' ? 1 : count - 1)) % count
    nextTick(() => {
      listRef.value?.querySelector('.result-item.active')?.scrollIntoView({ block: 'nearest' })
    })
  } else if (event.key === 'Enter' && !event.isComposing && event.keyCode !== 229 && count) {
    event.preventDefault()
    go(results.value[activeIndex.value])
  } else if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    close()
  }
}

function onGlobalKeydown(event) {
  if (
    (event.metaKey || event.ctrlKey) &&
    !event.altKey &&
    !event.shiftKey &&
    !event.isComposing &&
    event.key?.toLowerCase() === 'k'
  ) {
    // 编辑器内保留其自身的 Ctrl/Cmd+K 组合键
    if (event.target instanceof Element && event.target.closest('.monaco-editor')) return
    event.preventDefault()
    open.value ? close() : show()
  }
}

onMounted(() => window.addEventListener('keydown', onGlobalKeydown))
onBeforeUnmount(() => window.removeEventListener('keydown', onGlobalKeydown))
</script>

<style scoped>
.menu-search-trigger {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 32px;
  padding: 0 8px 0 10px;
  margin-right: 4px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  background: var(--color-surface-subtle);
  color: var(--ui-text-muted);
  font-family: inherit;
  font-size: 13px;
  cursor: pointer;
  transition: color .2s, border-color .2s;
}
.menu-search-trigger:hover {
  color: var(--color-primary);
  border-color: var(--color-primary);
}
.menu-search-trigger:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 2px;
}
.trigger-icon {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.trigger-text {
  white-space: nowrap;
}
.trigger-kbd {
  padding: 0 5px;
  border-radius: 4px;
  font-family: inherit;
  font-size: 11px;
  line-height: 18px;
  color: var(--ui-text-muted);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
}
.menu-search-trigger.compact {
  width: 32px;
  padding: 0;
  justify-content: center;
  border-color: transparent;
  background: transparent;
  font-size: 16px;
}
.menu-search-trigger.compact:hover {
  background: var(--color-surface-subtle);
  border-color: var(--color-border);
}
@media (max-width: 575px) {
  .trigger-text,
  .trigger-kbd {
    display: none;
  }
  .menu-search-trigger:not(.compact) {
    width: 32px;
    padding: 0;
    justify-content: center;
    border-color: transparent;
    background: transparent;
    font-size: 16px;
  }
}

/* 弹窗通过 Teleport 挂在 body 下，scoped 样式仍随组件生效 */
.menu-search-overlay {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: rgba(0, 0, 0, .45);
}
.menu-search-modal {
  position: absolute;
  top: 80px;
  left: 50%;
  transform: translateX(-50%);
  width: min(560px, calc(100vw - 24px));
  padding: 8px 8px 0;
  overflow: hidden;
  border-radius: 10px;
  background: var(--color-surface);
  box-shadow: 0 6px 16px rgba(0, 0, 0, .08), 0 3px 6px -4px rgba(0, 0, 0, .12), 0 9px 28px 8px rgba(0, 0, 0, .05);
}
.search-box {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
}
.input-icon {
  width: 17px;
  height: 17px;
  flex: 0 0 17px;
  fill: none;
  stroke: var(--ui-text-muted);
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.search-input {
  flex: 1;
  min-width: 0;
  height: 32px;
  padding: 0;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--ui-text-primary);
  font-family: inherit;
  font-size: 16px;
  line-height: 32px;
}
.search-input::placeholder {
  color: #A8B2C1;
}
.input-clear {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: var(--color-border);
  color: var(--color-surface);
  cursor: pointer;
  transition: background .15s;
}
.input-clear:hover {
  background: #C0C8D4;
}
.input-clear svg {
  width: 12px;
  height: 12px;
  fill: none;
  stroke: currentColor;
  stroke-width: 2;
  stroke-linecap: round;
}
.result-title {
  padding: 8px 12px 4px;
  border-top: 1px solid var(--color-border);
  font-size: 12px;
  color: var(--ui-text-muted);
}
.result-list {
  max-height: min(420px, 60vh);
  margin: 0;
  padding: 4px;
  overflow-y: auto;
  overscroll-behavior: contain;
  list-style: none;
}
.result-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 12px;
  border-radius: 8px;
  cursor: pointer;
}
.result-item.active {
  background: var(--color-primary-soft);
}
.item-icon {
  width: 32px;
  height: 32px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  color: var(--ui-text-body);
  background: #F5F7FA;
}
.item-icon svg {
  width: 17px;
  height: 17px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.result-item.active .item-icon {
  color: var(--color-primary);
  background: var(--color-surface);
}
.item-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.item-title {
  color: var(--ui-text-primary);
  font-size: 14px;
  line-height: 20px;
}
.item-title mark {
  padding: 0;
  color: var(--color-primary);
  background: transparent;
  font-weight: 600;
}
.item-chain {
  font-size: 12px;
  line-height: 18px;
  color: var(--ui-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.item-enter {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  fill: none;
  stroke: var(--color-primary);
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.empty {
  padding: 24px 12px;
  text-align: center;
  font-size: 13px;
  color: var(--ui-text-muted);
}
.footer-tip {
  display: flex;
  gap: 16px;
  padding: 8px 12px;
  border-top: 1px solid var(--color-border);
  font-size: 12px;
  color: var(--ui-text-muted);
}
.footer-tip kbd {
  display: inline-block;
  min-width: 18px;
  margin-right: 3px;
  padding: 0 4px;
  border-radius: 4px;
  font-family: inherit;
  font-size: 11px;
  line-height: 16px;
  text-align: center;
  border: 1px solid var(--color-border);
  background: #F5F7FA;
}

.menu-search-fade-enter-active,
.menu-search-fade-leave-active {
  transition: opacity .18s ease;
}
.menu-search-fade-enter-active .menu-search-modal,
.menu-search-fade-leave-active .menu-search-modal {
  transition: transform .18s ease, opacity .18s ease;
}
.menu-search-fade-enter-from,
.menu-search-fade-leave-to {
  opacity: 0;
}
.menu-search-fade-enter-from .menu-search-modal,
.menu-search-fade-leave-to .menu-search-modal {
  transform: translateX(-50%) translateY(-8px) scale(.98);
  opacity: 0;
}

@media (max-width: 575px) {
  .menu-search-modal {
    top: 56px;
  }
  .footer-tip {
    display: none;
  }
}
</style>
