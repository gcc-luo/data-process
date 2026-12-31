<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import DirectoryPanelHeader from '../DirectoryPanelHeader.vue'

const props = defineProps({
  items: { type: Array, default: () => [] },
  rootLabel: { type: String, required: true },
  search: { type: String, default: '' },
  selectedKey: { type: [Number, String], default: 0 },
  emptyText: { type: String, default: '暂无目录' },
  rootActions: { type: Array, default: () => [] },
  folderActions: { type: Array, default: () => [] },
  itemActions: { type: Array, default: () => [] },
  loading: Boolean,
})
const emit = defineEmits(['update:search', 'select', 'action'])

const tree = ref(null)
const menu = ref(null)
const treeData = computed(() => [{
  id: 0,
  name: props.rootLabel,
  nodeType: 'ROOT',
  parentId: null,
  children: props.items,
}])

function filterNode(value, data) {
  if (data.nodeType === 'ROOT' || !value) return true
  return String(data.name ?? '').toLowerCase().includes(value.trim().toLowerCase())
}

function actionsFor(node) {
  if (node.nodeType === 'ROOT') return props.rootActions
  if (node.nodeType === 'FOLDER') return props.folderActions
  return props.itemActions
}

function select(node) {
  emit('select', node)
  menu.value = null
  nextTick(() => tree.value?.setCurrentKey(props.selectedKey ?? 0))
}

function openMenu(event, node) {
  const actions = actionsFor(node)
  if (!actions.length) return
  event.preventDefault()
  event.stopPropagation()

  const row = event.target instanceof Element
    ? event.target.closest('.el-tree-node__content')
    : null
  const rect = event.type === 'contextmenu'
    ? row?.getBoundingClientRect()
    : event.currentTarget?.getBoundingClientRect?.()
  const fromPointer = event.type === 'contextmenu' && (event.clientX || event.clientY)
  const width = 160
  const height = actions.length * 34 + 16
  const x = fromPointer ? event.clientX : (rect?.right ?? 200) - width
  const y = fromPointer ? event.clientY : (rect?.bottom ?? 40) + 4

  menu.value = {
    node,
    x: Math.max(8, Math.min(x, window.innerWidth - width - 8)),
    y: Math.max(8, Math.min(y, window.innerHeight - height - 8)),
  }
}

function chooseAction(action) {
  const node = menu.value?.node
  menu.value = null
  if (node) emit('action', action.key, node)
}

function closeMenu() {
  menu.value = null
}

function handleOutsidePointerdown(event) {
  if (event.target instanceof Element && event.target.closest('.shared-directory-menu, .shared-directory-trigger')) return
  closeMenu()
}

function handleKeydown(event) {
  if (event.key === 'Escape') closeMenu()
}

watch([() => props.search, () => props.items], async () => {
  await nextTick()
  tree.value?.filter(props.search)
})

watch(() => props.selectedKey, async key => {
  await nextTick()
  tree.value?.setCurrentKey(key ?? 0)
}, { immediate: true })

onMounted(() => {
  document.addEventListener('pointerdown', handleOutsidePointerdown)
  document.addEventListener('keydown', handleKeydown)
  window.addEventListener('resize', closeMenu)
  window.addEventListener('scroll', closeMenu, true)
})

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', handleOutsidePointerdown)
  document.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('resize', closeMenu)
  window.removeEventListener('scroll', closeMenu, true)
})
</script>

<template>
  <aside class="bi-directory-pane catalog-panel" v-loading="loading">
    <DirectoryPanelHeader
      :title="rootLabel"
      :model-value="search"
      placeholder="搜索目录或名称"
      @update:model-value="emit('update:search', $event)"
    />
    <el-tree
      ref="tree"
      class="directory-tree"
      :data="treeData"
      node-key="id"
      :current-node-key="selectedKey"
      :props="{ label: 'name', children: 'children' }"
      :filter-node-method="filterNode"
      :empty-text="emptyText"
      default-expand-all
      highlight-current
      @node-click="select"
      @node-contextmenu="openMenu"
    >
      <template #default="{ data }">
        <span class="tree-node">
          <svg v-if="data.nodeType === 'FOLDER'" class="directory-folder-icon" viewBox="0 0 16 14" aria-hidden="true">
            <path d="M1 2.5c0-.8.7-1.5 1.5-1.5h3l1.6 1.7h6.4c.8 0 1.5.7 1.5 1.5v7.1c0 .9-.7 1.6-1.6 1.6H2.6c-.9 0-1.6-.7-1.6-1.6Z" />
            <path class="folder-highlight" d="M1.4 4.1h13" />
          </svg>
          <svg v-else-if="data.nodeType !== 'ROOT'" class="resource-icon" viewBox="0 0 16 16" aria-hidden="true">
            <rect x="2" y="2" width="12" height="12" rx="2" />
            <path d="M2 6h12M6 6v8" />
          </svg>
          <span class="tree-label" :title="data.name">{{ data.name }}</span>
          <slot v-if="data.nodeType !== 'ROOT' && data.nodeType !== 'FOLDER'" name="badge" :data="data" />
          <button
            v-if="actionsFor(data).length"
            type="button"
            class="shared-directory-trigger"
            :aria-label="data.nodeType === 'FOLDER' || data.nodeType === 'ROOT' ? `${data.name}目录操作` : `${data.name}操作`"
            aria-haspopup="menu"
            @pointerdown.stop
            @click.stop="openMenu($event, data)"
            @contextmenu.stop.prevent="openMenu($event, data)"
          >
            ⋯
          </button>
        </span>
      </template>
    </el-tree>

    <Teleport to="body">
      <div
        v-if="menu"
        class="shared-directory-menu"
        role="menu"
        :aria-label="`${menu.node.name}操作`"
        :style="{ left: `${menu.x}px`, top: `${menu.y}px` }"
        @pointerdown.stop
      >
        <template v-for="action in actionsFor(menu.node)" :key="action.key">
          <span v-if="action.separatorBefore" class="divider" role="separator" />
          <button
            type="button"
            role="menuitem"
            class="directory-context-item"
            :class="{ danger: action.danger }"
            @click="chooseAction(action)"
          >
            <svg v-if="action.icon === 'folder-add'" viewBox="0 0 16 16" aria-hidden="true">
              <path d="M1.7 4.2c0-.8.6-1.4 1.4-1.4h2.6l1.4 1.5h5.8c.8 0 1.4.6 1.4 1.4v5.6c0 .8-.6 1.4-1.4 1.4H3.1c-.8 0-1.4-.6-1.4-1.4Z" />
              <path d="M8 6.2v4.2M5.9 8.3h4.2" />
            </svg>
            <svg v-else-if="action.icon === 'dataset-add'" viewBox="0 0 16 16" aria-hidden="true">
              <rect x="2" y="2" width="12" height="12" rx="2" />
              <path d="M2 6h12M6 6v8M10 8v4M8 10h4" />
            </svg>
            <svg v-else-if="action.icon === 'rename'" viewBox="0 0 16 16" aria-hidden="true">
              <path d="m3 10.9-.7 2.8 2.8-.7 7.3-7.3a1.5 1.5 0 0 0-2.1-2.1Z" />
              <path d="m9.4 4.5 2.1 2.1" />
            </svg>
            <svg v-else-if="action.icon === 'delete'" viewBox="0 0 16 16" aria-hidden="true">
              <path d="M2.5 4.2h11M6 4.2V2.7h4v1.5M4.3 4.7l.6 8.1h6.2l.6-8.1M6.4 6.5v4.5M9.6 6.5v4.5" />
            </svg>
            {{ action.label }}
          </button>
        </template>
      </div>
    </Teleport>
  </aside>
</template>

<style scoped>
.bi-directory-pane {
  flex: 0 0 clamp(180px, 15%, 210px);
}

.directory-tree {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 10px 8px;
}

.tree-node {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-width: 0;
}

.tree-label {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.resource-icon {
  width: 15px;
  height: 15px;
  flex: none;
  fill: none;
  stroke: #4c86c6;
  stroke-width: 1.4;
}

.tree-node :deep(.el-tag) {
  flex: none;
}

.directory-folder-icon {
  width: 15px;
  height: 14px;
  flex: none;
  color: #c3c9d1;
  fill: currentColor;
}

.folder-highlight {
  fill: none;
  stroke: #fff;
  stroke-opacity: .72;
  stroke-width: .85;
}

.directory-tree :deep(.el-tree-node.is-current > .el-tree-node__content .directory-folder-icon) {
  color: var(--color-primary);
}

.directory-tree :deep(.el-tree-node.is-current > .el-tree-node__content .resource-icon) {
  stroke: var(--color-primary);
}

.shared-directory-trigger {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 23px;
  height: 23px;
  flex: none;
  margin-left: auto;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #61758e;
  font-size: 19px;
  line-height: 1;
  opacity: 0;
  cursor: pointer;
}

.directory-tree :deep(.el-tree-node__content:hover) .shared-directory-trigger,
.directory-tree :deep(.el-tree-node__content:focus-within) .shared-directory-trigger {
  opacity: 1;
}

.shared-directory-trigger:hover {
  background: var(--color-primary-soft);
  color: var(--color-primary);
}

.shared-directory-trigger:focus-visible {
  opacity: 1;
  outline: 2px solid rgba(52, 120, 190, .35);
  outline-offset: 1px;
}

.shared-directory-menu {
  position: fixed;
  z-index: 3000;
  width: 160px;
  padding: 5px;
  background: #fff;
  border: 1px solid #dce4ed;
  border-radius: 6px;
  box-shadow: 0 8px 22px rgba(29, 48, 76, .17);
}

.directory-context-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  height: 34px;
  padding: 0 8px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #43566e;
  text-align: left;
  white-space: nowrap;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.directory-context-item svg {
  width: 15px;
  height: 15px;
  flex: none;
  fill: none;
  stroke: #7e91a8;
  stroke-width: 1.4;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.directory-context-item:hover,
.directory-context-item:focus-visible {
  background: #f0f5fb;
  color: #2b69ae;
  outline: none;
}

.directory-context-item:hover svg,
.directory-context-item:focus-visible svg {
  stroke: #2b69ae;
}

.directory-context-item.danger,
.directory-context-item.danger svg {
  color: #c75454;
  stroke: #c75454;
}

.directory-context-item.danger:hover,
.directory-context-item.danger:focus-visible {
  background: #fff2f0;
  color: #b64d4d;
}

.divider {
  display: block;
  height: 1px;
  margin: 5px 4px;
  background: #edf0f4;
}

@media (hover: none) {
  .shared-directory-trigger {
    opacity: 1;
  }
}

@media (max-width: 700px) {
  .bi-directory-pane {
    flex: none;
    width: 100%;
    max-height: 240px;
  }
}
</style>
