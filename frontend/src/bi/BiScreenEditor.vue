<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import BiChartDesigner from './BiChartDesigner.vue'
import BiChartRenderer from './BiChartRenderer.vue'
import BiDecoration from './BiDecoration.vue'
import BiFrame, { FRAMES } from './BiFrame.vue'
import BiThemePicker from './BiThemePicker.vue'
import { resolveTheme, themeToCssVars } from './bi-theme.js'
import { BACKGROUND_PRESETS, PATTERNS, buildBackgroundStyle, validateImageSource } from './bi-background.js'
import { DECORATION_TYPES, FONT_FAMILIES, buildTextStyle } from './bi-decoration-model.js'
import { biScreenApi } from './bi-screen-api.js'
import {
  BASIC_COMPONENTS,
  DECORATION_COMPONENTS,
  arrangeUnits,
  buildShowcasePageItems,
  createPage,
  createScreenItem,
  isDecorationType,
  itemBounds,
  newId,
  normalizeScreenConfig,
  selectionUnits,
  snapPosition,
} from './bi-screen-model.js'

const props = defineProps({
  screenId: { type: Number, required: true },
  mode: { type: String, required: true },
  canEdit: Boolean,
  published: Boolean,
})
const emit = defineEmits(['close', 'edit', 'saved'])
const screen = ref(null)
const error = ref('')
const loading = ref(true)
const saving = ref(false)
const history = ref([])
const historyIndex = ref(-1)
let savedDefinition = ''
const selection = ref([])
const marquee = ref(null)
const projecting = ref(false)
const stage = ref(null)
const stageSize = ref({ width: 0, height: 0 })
const pageId = ref(null)
const chartDialog = ref(false)
const refreshKey = ref(0)
const chartItemId = ref(null)
const snapping = ref(true)
const zoom = ref(null)
const guides = ref({})
const leftTab = ref('components')
const rightTab = ref('canvas')
const leftCollapsed = ref(false)
const rightCollapsed = ref(false)
let observer
let gesture

const COMPONENT_ICONS = Object.freeze({
  chart: 'M4 20h16M7 16V9M12 16V5M17 16v-4',
  text: 'M5 6h14M12 6v13',
  frame: 'M4 8V4h4M20 8V4h-4M4 16v4h4M20 16v4h-4',
  line: 'M3 12h18',
  header: 'M3 7h18l-3 8H6z',
  'section-title': 'M4 16l4-8h2l-4 8M4 19h16',
  'screen-border': 'M3 4h18v16H3z',
  'kpi-badge': 'M6 6h12l3 6-3 6H6l-3-6z',
  ring: 'M12 4a8 8 0 1 0 0 16 8 8 0 1 0 0-16M12 8a4 4 0 1 0 0 8 4 4 0 1 0 0-8',
})

function stepZoom(delta) {
  const current = zoom.value ?? scale.value
  const next = Math.round(Math.max(0.25, Math.min(1.5, current + delta)) * 20) / 20
  zoom.value = next
}

function applyResolution(width, height) {
  if (!config.value) return
  config.value.width = width
  config.value.height = height
}

const editing = computed(() => props.mode === 'edit')
const config = computed(() => screen.value?.config)
watch(() => screen.value?.config, value => normalizeScreenConfig(value), { immediate: true, flush: 'sync' })
const page = computed(() => screen.value?.pages.find(entry => entry.id === pageId.value))
const selectedItems = computed(() => page.value?.items.filter(entry => selection.value.includes(entry.id)) || [])
const item = computed(() => selectedItems.value.length === 1 ? selectedItems.value[0] : null)
watch(() => item.value?.id, id => {
  rightTab.value = id ? 'prop' : 'canvas'
})
const units = computed(() => selectionUnits(selectedItems.value))
const canArrange = computed(() => units.value.length >= 2 && selectedItems.value.every(entry => !entry.locked))
const canEditSelection = computed(() => selectedItems.value.length > 0 && selectedItems.value.every(entry => !entry.locked))
const canUngroup = computed(() => canEditSelection.value && selectedItems.value.some(entry => entry.groupId))
const selectionBounds = computed(() => selectedItems.value.length > 1 && canEditSelection.value ? itemBounds(selectedItems.value) : null)
const layerGroups = computed(() => {
  const ids = [...new Set((page.value?.items || []).map(entry => entry.groupId).filter(Boolean))]
  return new Map(ids.map((id, index) => [id, index + 1]))
})
const guideLines = computed(() => page.value?.guides || { x: [], y: [] })
const theme = computed(() => resolveTheme(config.value?.themeId ?? config.value?.theme, config.value?.themeOverrides))
const fit = computed(() => {
  if (!config.value) return 1
  const gutter = editing.value ? 30 : 0
  return Math.max(0.01, Math.min(
    (stageSize.value.width - gutter) / config.value.width,
    (stageSize.value.height - gutter) / config.value.height,
  ))
})
const scale = computed(() => editing.value ? zoom.value ?? Math.min(1, fit.value) : fit.value)
const canvasStyle = computed(() => ({
  width: `${config.value.width}px`, height: `${config.value.height}px`,
  transform: `scale(${scale.value})`,
  ...themeToCssVars(theme.value),
  ...buildBackgroundStyle(config.value.background, theme.value),
  '--screen-text': theme.value.textColor, '--screen-accent': theme.value.accent,
}))

function frameOf(layer) {
  return layer.frameId || config.value.frameId || 'none'
}

function onBackgroundImage() {
  const src = config.value.background?.image
  if (src && !validateImageSource(src).ok) {
    ElMessage.warning(validateImageSource(src).error)
    config.value.background.image = ''
  }
}

function uploadBackground(file) {
  const raw = file?.raw
  if (!raw) return
  if (raw.size > 2 * 1024 * 1024) return ElMessage.warning('图片不能超过 2 MB')
  const reader = new FileReader()
  reader.onload = () => {
    const result = String(reader.result || '')
    const check = validateImageSource(result)
    if (!check.ok) return ElMessage.warning(check.error)
    config.value.background = { ...(config.value.background || { mode: 'image' }), mode: 'image', image: result }
  }
  reader.readAsDataURL(raw)
}

onMounted(async () => {
  try {
    if (editing.value || props.published) {
      screen.value = await (editing.value ? biScreenApi.get(props.screenId) : biScreenApi.getPublished(props.screenId))
      pageId.value = screen.value.pages[0].id
      resetHistory()
    }
  } catch (cause) {
    error.value = cause.message
  } finally {
    loading.value = false
  }
  await nextTick()
  if (stage.value) {
    observer = new ResizeObserver(([entry]) => {
      stageSize.value = { width: entry.contentRect.width, height: entry.contentRect.height }
    })
    observer.observe(stage.value)
  }
})

onBeforeUnmount(() => {
  observer?.disconnect()
  document.removeEventListener('fullscreenchange', syncFullscreen)
  document.removeEventListener('keydown', closeProjectionOnEscape)
})

function definition() {
  const { name, description, parentId, config, pages } = screen.value
  return JSON.stringify({ name, description, parentId, config, pages })
}

function resetHistory() {
  savedDefinition = definition()
  history.value = [{ definition: savedDefinition, pageId: pageId.value }]
  historyIndex.value = 0
}

function recordEdit() {
  if (!editing.value || !screen.value || gesture || historyIndex.value < 0) return
  const current = definition()
  if (current === history.value[historyIndex.value]?.definition) return
  history.value = [...history.value.slice(0, historyIndex.value + 1), {
    definition: current, pageId: pageId.value,
  }].slice(-50)
  historyIndex.value = history.value.length - 1
}

watch(screen, recordEdit, { deep: true })

function travelHistory(direction) {
  if (gesture || saving.value || chartDialog.value) return
  recordEdit()
  const index = historyIndex.value + direction
  const entry = history.value[index]
  if (!entry) return
  historyIndex.value = index
  screen.value = { ...screen.value, ...JSON.parse(entry.definition) }
  selectPage(screen.value.pages.some(entry => entry.id === pageId.value) ? pageId.value : entry.pageId)
}

function onEditorKey(event) {
  if (!editing.value || !(event.ctrlKey || event.metaKey) || event.altKey
      || event.target.closest('input, textarea, select, [contenteditable]')) return
  const key = event.key.toLowerCase()
  if (key !== 'z' && key !== 'y') return
  event.preventDefault()
  travelHistory(key === 'y' || event.shiftKey ? 1 : -1)
}

function membersOf(target) {
  return target.groupId ? page.value.items.filter(entry => entry.groupId === target.groupId) : [target]
}

function selectItem(target, toggle = false, preserve = false) {
  const ids = membersOf(target).map(entry => entry.id)
  const included = ids.every(id => selection.value.includes(id))
  if (toggle) {
    selection.value = included ? selection.value.filter(id => !ids.includes(id)) : [...new Set([...selection.value, ...ids])]
  } else if (!preserve || !included) {
    selection.value = ids
  }
}

function changeGroup(group) {
  const groupId = group ? newId() : undefined
  for (const entry of selectedItems.value) {
    if (groupId) entry.groupId = groupId
    else delete entry.groupId
  }
}

function arrange(axis, action) {
  if (!canArrange.value || (action === 'distribute' && units.value.length < 3)) return
  if (!arrangeUnits(units.value, axis, action)) ElMessage.warning('选区空间不足，无法等距分布')
}

function selectPage(id) {
  pageId.value = id
  selection.value = []
}

async function removePage() {
  const target = page.value
  try {
    await ElMessageBox.confirm(`删除“${target.name}”及其全部组件？保存后生效。`, '删除页面', { type: 'warning' })
  } catch { return }
  screen.value.pages = screen.value.pages.filter(entry => entry.id !== target.id)
  selectPage(screen.value.pages[0].id)
}

function addPage() {
  const created = createPage(screen.value.pages.length + 1)
  screen.value.pages.push(created)
  selectPage(created.id)
}

function addItem(type, chart) {
  const created = createScreenItem(type, config.value, chart)
  page.value.items.push(created)
  selection.value = [created.id]
}

async function loadShowcase() {
  if (!page.value) return
  if (page.value.items.length > 0) {
    try {
      await ElMessageBox.confirm('载入示例布局将替换当前页面的全部组件，是否继续？', '载入示例布局', {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  page.value.items = buildShowcasePageItems(config.value)
  selection.value = []
  ElMessage.success('已载入示例大屏布局')
}

function duplicateItem() {
  const copy = JSON.parse(JSON.stringify(item.value))
  copy.id = newId()
  copy.name = `${copy.name.slice(0, 124)}（副本）`
  copy.x = limit(copy.x + 20, config.value.width - copy.width)
  copy.y = limit(copy.y + 20, config.value.height - copy.height)
  copy.locked = false
  delete copy.groupId
  const index = page.value.items.indexOf(item.value)
  page.value.items.splice(index + 1, 0, copy)
  selection.value = [copy.id]
}

async function restorePublished() {
  try {
    await ElMessageBox.confirm('将草稿和当前编辑内容恢复为已发布版本。', '恢复已发布版本', {
      type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
    })
  } catch { return }
  saving.value = true
  try {
    await biScreenApi.restore(props.screenId)
    screen.value = await biScreenApi.get(props.screenId)
    selectPage(screen.value.pages[0].id)
    resetHistory()
    emit('saved')
    ElMessage.success('草稿已恢复')
  } catch (cause) {
    ElMessage.error(cause.message)
  } finally {
    saving.value = false
  }
}

function openChart(target = null) {
  chartItemId.value = target?.id ?? null
  chartDialog.value = true
}

function saveChart(chart) {
  const target = page.value.items.find(entry => entry.id === chartItemId.value)
  if (target) {
    target.chart = chart
    target.name = chart.name
  } else {
    addItem('chart', chart)
  }
  chartDialog.value = false
}

async function removeItem() {
  const target = item.value
  try {
    await ElMessageBox.confirm(`删除组件“${target.name}”？保存后生效。`, '删除组件', { type: 'warning' })
  } catch { return }
  page.value.items = page.value.items.filter(entry => entry.id !== target.id)
  selection.value = []
}

function moveLayer(direction) {
  const index = page.value.items.indexOf(item.value)
  const destination = index + direction
  if (destination < 0 || destination >= page.value.items.length) return
  const [target] = page.value.items.splice(index, 1)
  page.value.items.splice(destination, 0, target)
}

function limit(value, max) {
  return Math.max(0, Math.min(max, Math.round(value)))
}

function addGuide(axis, event) {
  const bounds = event.currentTarget.getBoundingClientRect()
  const raw = axis === 'x' ? event.clientX - bounds.left : event.clientY - bounds.top
  const value = limit(raw / scale.value, axis === 'x' ? config.value.width : config.value.height)
  page.value.guides ??= { x: [], y: [] }
  const positions = page.value.guides[axis]
  if (!positions.includes(value)) {
    positions.push(value)
  }
}

function removeGuide(axis, value) {
  page.value.guides[axis] = guideLines.value[axis].filter(position => position !== value)
}

function beginGesture(event, details) {
  event.preventDefault()
  event.currentTarget.setPointerCapture(event.pointerId)
  gesture = { ...details, id: event.pointerId, clientX: event.clientX, clientY: event.clientY }
}

function pointerStart(event, target, resize = false) {
  if (!editing.value || event.button !== 0 || gesture) return
  event.currentTarget.closest('.screen-canvas').focus({ preventScroll: true })
  if (target && (event.shiftKey || event.ctrlKey || event.metaKey)) {
    selectItem(target, true)
    return
  }
  if (target) selectItem(target, false, true)
  if (!canEditSelection.value) return
  const entries = selectedItems.value.map(target => ({
    target, x: target.x, y: target.y, width: target.width, height: target.height,
  }))
  beginGesture(event, { entries, resize, bounds: itemBounds(entries) })
}

function startMarquee(event) {
  if (!editing.value || event.button !== 0 || gesture) return
  event.currentTarget.focus({ preventScroll: true })
  const canvas = event.currentTarget.getBoundingClientRect()
  const x = (event.clientX - canvas.left) / scale.value
  const y = (event.clientY - canvas.top) / scale.value
  if (!(event.shiftKey || event.ctrlKey || event.metaKey)) selection.value = []
  beginGesture(event, { marquee: true, x, y, initialSelection: [...selection.value] })
}

function pointerMove(event) {
  if (gesture?.id !== event.pointerId) return
  const dx = (event.clientX - gesture.clientX) / scale.value
  const dy = (event.clientY - gesture.clientY) / scale.value
  if (gesture.marquee) {
    if (Math.hypot(dx, dy) * scale.value < 3 && !marquee.value) return
    const { x, y } = gesture
    const rect = { x: Math.min(x, x + dx), y: Math.min(y, y + dy), width: Math.abs(dx), height: Math.abs(dy) }
    marquee.value = rect
    const hits = page.value.items.filter(entry => !entry.hidden &&
      entry.x < rect.x + rect.width && entry.x + entry.width > rect.x &&
      entry.y < rect.y + rect.height && entry.y + entry.height > rect.y)
    selection.value = [...new Set([...gesture.initialSelection, ...hits.flatMap(entry => membersOf(entry).map(member => member.id))])]
    return
  }
  const { entries, resize, bounds } = gesture
  if (resize) {
    const width = Math.max(1, limit(bounds.width + dx, config.value.width - bounds.x))
    const height = Math.max(1, limit(bounds.height + dy, config.value.height - bounds.y))
    const proportional = entries.length > 1 ? Math.min(width / bounds.width, height / bounds.height) : null
    const sx = proportional ?? width / bounds.width
    const sy = proportional ?? height / bounds.height
    for (const entry of entries) {
      entry.target.x = Math.round(bounds.x + (entry.x - bounds.x) * sx)
      entry.target.y = Math.round(bounds.y + (entry.y - bounds.y) * sy)
      entry.target.width = Math.max(1, Math.round(entry.width * sx))
      entry.target.height = Math.max(1, Math.round(entry.height * sy))
    }
    return
  }
  const peers = page.value.items.filter(entry => !selection.value.includes(entry.id) && !entry.hidden)
  const move = (axis, value, length, extent) => {
    const max = Math.max(0, extent - bounds[length])
    const bounded = limit(value, max)
    if (!snapping.value || event.altKey) return bounded
    const candidates = [0, extent / 2, extent, ...guideLines.value[axis]]
    for (const peer of peers) candidates.push(peer[axis], peer[axis] + peer[length] / 2, peer[axis] + peer[length])
    const result = snapPosition(bounded, bounds[length], candidates, 6 / scale.value)
    if (result.value >= 0 && result.value <= max) {
      guides.value[axis] = result.guide
      return Math.round(result.value)
    }
    return bounded
  }
  guides.value = {}
  const shiftX = move('x', bounds.x + dx, 'width', config.value.width) - bounds.x
  const shiftY = move('y', bounds.y + dy, 'height', config.value.height) - bounds.y
  for (const entry of entries) {
    entry.target.x = entry.x + shiftX
    entry.target.y = entry.y + shiftY
  }
}

function pointerEnd(event) {
  if (gesture?.id !== event.pointerId) return
  gesture = null
  guides.value = {}
  marquee.value = null
  recordEdit()
}

function rectStyle(rect) {
  return { left: `${rect.x}px`, top: `${rect.y}px`, width: `${rect.width}px`, height: `${rect.height}px` }
}

async function save() {
  if (saving.value) return
  saving.value = true
  try {
    const { name, description, parentId, config, pages } = screen.value
    await biScreenApi.update(props.screenId, { name, description, parentId, config, pages })
    savedDefinition = definition()
    ElMessage.success('大屏已保存')
    emit('saved')
  } catch (cause) {
    ElMessage.error(cause.message)
  } finally {
    saving.value = false
  }
}

async function confirmLeave() {
  if (saving.value) return false
  if (!screen.value || definition() === savedDefinition) return true
  try {
    await ElMessageBox.confirm('退出后，本次未保存的修改将丢失。', '退出大屏编辑', { type: 'warning' })
    return true
  } catch { return false }
}

defineExpose({ confirmLeave })

async function close() {
  if (await confirmLeave()) emit('close')
}

function syncFullscreen() {
  if (document.fullscreenElement !== stage.value) projecting.value = false
}

function closeProjectionOnEscape(event) {
  if (event.key === 'Escape' && projecting.value && !document.fullscreenElement) projecting.value = false
}

async function closeProjection() {
  if (document.fullscreenElement === stage.value) await document.exitFullscreen()
  projecting.value = false
}

async function fullscreen() {
  projecting.value = true
  document.addEventListener('fullscreenchange', syncFullscreen)
  document.addEventListener('keydown', closeProjectionOnEscape)
  try {
    if (document.fullscreenEnabled) await stage.value.requestFullscreen()
  } catch {
    // The projection can also fill the viewport when native fullscreen is unavailable.
  }
}
</script>

<template>
  <div class="screen-workspace" v-loading="loading" @keydown="onEditorKey">
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <div v-else-if="!loading && !screen" class="draft-placeholder">
      <el-empty description="大屏尚未发布">
        <el-button v-if="canEdit" type="primary" @click="emit('edit')">编辑草稿</el-button>
      </el-empty>
    </div>
    <template v-if="screen">
      <header class="screen-toolbar">
        <div class="tb-group">
          <template v-if="editing">
            <el-button size="small" @click="close" :disabled="saving">← 退出编辑</el-button>
            <strong class="tb-title">{{ screen.name }}</strong>
            <span class="tb-divider" />
            <el-button size="small" :type="!leftCollapsed ? 'primary' : 'default'" plain @click="leftCollapsed = !leftCollapsed">◧ 左侧栏</el-button>
          </template>
          <strong v-else class="tb-title">{{ screen.name }}</strong>
        </div>

        <div v-if="editing" class="tb-group tb-center">
          <el-button size="small" :disabled="saving || historyIndex <= 0" @click="travelHistory(-1)">撤销</el-button>
          <el-button size="small" :disabled="saving || historyIndex >= history.length - 1" @click="travelHistory(1)">重做</el-button>
          <span class="tb-divider" />
          <el-checkbox v-model="snapping">吸附</el-checkbox>
          <el-dropdown trigger="click" :disabled="!canArrange">
            <el-button size="small" :disabled="!canArrange">对齐与分布</el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-for="option in [
                  ['x', 'start', '左对齐'], ['x', 'center', '水平居中'], ['x', 'end', '右对齐'],
                  ['y', 'start', '顶部对齐'], ['y', 'center', '垂直居中'], ['y', 'end', '底部对齐'],
                  ['x', 'distribute', '水平等距'], ['y', 'distribute', '垂直等距'],
                ]" :key="option[2]" :disabled="option[1] === 'distribute' && units.length < 3"
                  @click="arrange(option[0], option[1])">{{ option[2] }}</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button size="small" :disabled="!canArrange" @click="changeGroup(true)">组合</el-button>
          <el-button size="small" :disabled="!canUngroup" @click="changeGroup(false)">解组</el-button>
          <el-button size="small" :disabled="saving" @click="loadShowcase">载入示例布局</el-button>
        </div>

        <div class="tb-group toolbar-actions">
          <template v-if="editing">
            <el-button size="small" :type="!rightCollapsed ? 'primary' : 'default'" plain @click="rightCollapsed = !rightCollapsed">◨ 属性栏</el-button>
            <el-button v-if="published" size="small" :disabled="saving" @click="restorePublished">恢复已发布</el-button>
            <el-button size="small" type="primary" :loading="saving" @click="save">保存草稿</el-button>
          </template>
          <template v-else>
            <el-button @click="refreshKey++">刷新数据</el-button>
            <el-button v-if="canEdit" @click="emit('edit')">编辑草稿</el-button>
            <el-button v-if="screen.status === 'PUBLISHED'" type="primary" @click="fullscreen">全屏投屏</el-button>
          </template>
        </div>
      </header>

      <div class="screen-body" :class="{ editing, 'collapse-left': editing && leftCollapsed, 'collapse-right': editing && rightCollapsed }" :inert="saving">
        <aside v-if="editing" class="dock dock-left" aria-label="图层和组件">
          <div class="dock-tabs">
            <button type="button" class="dock-tab" :class="{ active: leftTab === 'components' }" @click="leftTab = 'components'">组件库</button>
            <button type="button" class="dock-tab" :class="{ active: leftTab === 'layers' }" @click="leftTab = 'layers'">
              图层 ({{ page.items.length }})
            </button>
          </div>
          <div class="dock-scroll">
            <template v-if="leftTab === 'components'">
              <div class="panel-title">基础与图表</div>
              <div class="tile-grid">
                <button v-for="[type, label] in BASIC_COMPONENTS" :key="type" type="button" class="comp-tile"
                  @click="type === 'chart' ? openChart() : addItem(type)">
                  <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="COMPONENT_ICONS[type]" /></svg>
                  <span>{{ label }}</span>
                </button>
              </div>
              <div class="panel-title">科技装饰</div>
              <div class="tile-grid">
                <button v-for="[type, label] in DECORATION_COMPONENTS" :key="type" type="button" class="comp-tile"
                  @click="addItem(type)">
                  <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="COMPONENT_ICONS[type]" /></svg>
                  <span>{{ label }}</span>
                </button>
              </div>
            </template>

            <template v-else>
              <div v-if="!page.items.length" class="dock-empty">画布暂无图层，请先在「组件库」中添加</div>
              <div class="layer-list">
                <div v-for="layer in [...page.items].reverse()" :key="layer.id" class="layer-row"
                  :class="{ active: selection.includes(layer.id) }">
                  <el-checkbox :model-value="selection.includes(layer.id)" :aria-label="`选择图层 ${layer.name}`"
                    @change="selectItem(layer, true)" />
                  <button type="button" class="layer-name" :aria-pressed="selection.includes(layer.id)"
                    :title="layer.name" @click="selectItem(layer, $event.shiftKey || $event.ctrlKey || $event.metaKey)">{{ layer.name }}</button>
                  <span v-if="layer.groupId" class="group-label" :title="`组 ${layerGroups.get(layer.groupId)}`">{{ layerGroups.get(layer.groupId) }}</span>
                  <button type="button" class="layer-icon-btn" :class="{ muted: layer.hidden }" :title="layer.hidden ? '显示' : '隐藏'"
                    :aria-label="layer.hidden ? `显示 ${layer.name}` : `隐藏 ${layer.name}`" @click="layer.hidden = !layer.hidden">
                    <svg viewBox="0 0 24 24"><path d="M2 12s3.5-6 10-6 10 6 10 6-3.5 6-10 6-10-6-10-6z"/><circle cx="12" cy="12" r="2.5"/></svg>
                  </button>
                  <button type="button" class="layer-icon-btn" :class="{ locked: layer.locked }" :title="layer.locked ? '解锁' : '锁定'"
                    :aria-label="layer.locked ? `解锁 ${layer.name}` : `锁定 ${layer.name}`" @click="layer.locked = !layer.locked">
                    <svg viewBox="0 0 24 24"><rect x="5" y="11" width="14" height="9" rx="2"/><path d="M8 11V7a4 4 0 0 1 8 0v4"/></svg>
                  </button>
                </div>
              </div>
            </template>
          </div>
          <div v-if="leftTab === 'layers' && item" class="layer-footer">
            <el-button size="small" @click="duplicateItem">复制</el-button>
            <el-button size="small" @click="moveLayer(1)">上移</el-button>
            <el-button size="small" @click="moveLayer(-1)">下移</el-button>
            <el-button size="small" type="danger" plain @click="removeItem">删除</el-button>
          </div>
        </aside>

        <div class="stage-column">
          <div ref="stage" class="screen-stage" :class="{ projecting }">
            <div class="stage-surface" :class="{ rulers: editing }"
              :style="{ width: `${config.width * scale}px`, height: `${config.height * scale}px` }">
              <template v-if="editing">
                <div class="ruler ruler-x" title="点击添加竖参考线" @click="addGuide('x', $event)">
                  <span v-for="index in Math.floor(config.width / 100) + 1" :key="index"
                    :style="{ left: `${(index - 1) * 100 * scale}px` }">{{ (index - 1) * 100 }}</span>
                </div>
                <div class="ruler ruler-y" title="点击添加横参考线" @click="addGuide('y', $event)">
                  <span v-for="index in Math.floor(config.height / 100) + 1" :key="index"
                    :style="{ top: `${(index - 1) * 100 * scale}px` }">{{ (index - 1) * 100 }}</span>
                </div>
              </template>
              <div class="screen-canvas" :tabindex="editing ? 0 : undefined" :aria-label="editing ? '大屏画布' : undefined" :style="canvasStyle" @pointerdown.self="startMarquee" @pointermove="pointerMove" @pointerup="pointerEnd"
                @pointercancel="pointerEnd" @lostpointercapture="pointerEnd">
                <div v-for="layer in page.items.filter(entry => !entry.hidden)" :key="layer.id" class="screen-item"
                  :class="[{ selected: editing && selection.includes(layer.id), draggable: editing && !layer.locked, 'editing-item': editing }, layer.type]"
                  :style="rectStyle(layer)" @pointerdown="pointerStart($event, layer)">
                  <div v-if="layer.type === 'text'" class="screen-text" :style="buildTextStyle(layer)">{{ layer.text }}</div>
                  <BiFrame v-else-if="layer.type === 'frame'" :frame-id="layer.frameId || config.frameId || 'corner'" :opacity="layer.opacity ?? 1" />
                  <BiDecoration v-else-if="isDecorationType(layer.type)" :item="layer" :theme="theme" />
                  <BiFrame v-else-if="layer.type === 'chart'" :frame-id="frameOf(layer)" :title="layer.chart?.name" :show-title="true"><BiChartRenderer :chart="frameOf(layer) === 'titlebar' ? { ...layer.chart, styleConfig: { ...layer.chart.styleConfig, showTitle: false } } : layer.chart" :theme="theme"
                    :interactive="!editing" :refresh-key="refreshKey" :query-data="biScreenApi.queryChartData" /></BiFrame>
                  <button v-if="editing && item?.id === layer.id && !layer.locked" type="button" class="resize-grip"
                    aria-label="拖动调整大小" @pointerdown.stop="pointerStart($event, layer, true)" />
                </div>
                <div v-if="editing && selectionBounds" class="selection-box" :style="rectStyle(selectionBounds)">
                  <button type="button" class="resize-grip" aria-label="等比缩放选区" @pointerdown.stop="pointerStart($event, null, true)" />
                </div>
                <div v-if="marquee" class="marquee" :style="rectStyle(marquee)" />
                <template v-if="editing">
                  <template v-for="axis in ['x', 'y']" :key="axis">
                    <div v-for="position in guideLines[axis]" :key="position" class="guide" :class="axis"
                      :style="{ [axis === 'x' ? 'left' : 'top']: `${position}px` }" />
                    <div v-if="guides[axis] != null" class="guide snap" :class="axis"
                      :style="{ [axis === 'x' ? 'left' : 'top']: `${guides[axis]}px` }" />
                  </template>
                </template>
              </div>
            </div>
            <button v-if="projecting" type="button" class="exit-projection" @click="closeProjection">退出投屏</button>
            <div v-if="projecting && screen.pages.length > 1" class="fullscreen-pages">
              <button v-for="entry in screen.pages" :key="entry.id" type="button" :aria-pressed="entry.id === pageId"
                @click="selectPage(entry.id)">{{ entry.name }}</button>
            </div>
          </div>
          <div class="stage-bottom">
            <div class="page-tabs" aria-label="大屏页面">
              <el-button v-for="entry in screen.pages" :key="entry.id" size="small"
                :type="entry.id === pageId ? 'primary' : 'default'" @click="selectPage(entry.id)">{{ entry.name }}</el-button>
              <el-button v-if="editing" size="small" @click="addPage">+ 新增页面</el-button>
            </div>
            <div v-if="editing" class="zoom-bar">
              <el-button size="small" @click="stepZoom(-0.1)">-</el-button>
              <el-select v-model="zoom" :value-on-clear="null" size="small" aria-label="画布缩放" class="zoom-select">
                <el-option :label="`适应画布 (${Math.round(fit * 100)}%)`" :value="null" />
                <el-option v-for="factor in [0.25, 0.5, 0.75, 1, 1.25]" :key="factor" :label="`${Math.round(factor * 100)}%`" :value="factor" />
              </el-select>
              <el-button size="small" @click="stepZoom(0.1)">+</el-button>
            </div>
          </div>
        </div>

        <aside v-if="editing" class="dock dock-right properties" aria-label="属性">
          <div class="dock-tabs">
            <button type="button" class="dock-tab" :class="{ active: rightTab === 'prop' }" @click="rightTab = 'prop'">属性</button>
            <button type="button" class="dock-tab" :class="{ active: rightTab === 'canvas' }" @click="rightTab = 'canvas'">画布</button>
          </div>
          <div class="dock-scroll">
            <el-form label-position="top" size="small">
              <template v-if="rightTab === 'prop'">
                <div v-if="!item" class="dock-empty">请在画布或「图层」中选择一个组件</div>
                <template v-else>
                  <div class="sec-card">
                    <div class="sec-head">外观与内容</div>
                    <div class="sec-body">
                      <el-form-item label="图层名称"><el-input v-model="item.name" maxlength="128" :disabled="item.locked" /></el-form-item>
                      <el-form-item v-if="item.type === 'text'" label="显示文本">
                        <el-input v-model="item.text" type="textarea" :rows="3" :disabled="item.locked" />
                      </el-form-item>
                      <template v-else-if="item.type === 'frame'">
                        <el-form-item label="边框风格">
                          <el-select v-model="item.frameId" :disabled="item.locked">
                            <el-option v-for="f in FRAMES" :key="f.id" :label="f.label" :value="f.id" />
                          </el-select>
                        </el-form-item>
                        <el-form-item label="背景透明度">
                          <el-slider v-model="item.opacity" :min="0.1" :max="1" :step="0.05" :disabled="item.locked" />
                        </el-form-item>
                      </template>
                      <template v-else-if="isDecorationType(item.type)">
                        <el-form-item label="装饰风格">
                          <el-select v-model="item.variant" :disabled="item.locked">
                            <el-option v-for="v in DECORATION_TYPES[item.type].variants" :key="v.id" :label="v.label" :value="v.id" />
                          </el-select>
                        </el-form-item>
                        <el-form-item v-if="item.type !== 'screen-border'" label="标题文本">
                          <el-input v-model="item.text" maxlength="120" :disabled="item.locked" />
                        </el-form-item>
                        <el-form-item v-if="item.type === 'header'" label="副标题">
                          <el-input v-model="item.subtitle" maxlength="120" placeholder="可选英文或说明" :disabled="item.locked" />
                        </el-form-item>
                        <div v-if="['kpi-badge', 'ring'].includes(item.type)" class="geometry">
                          <el-form-item label="指标数值"><el-input v-model="item.value" maxlength="40" :disabled="item.locked" /></el-form-item>
                          <el-form-item label="单位"><el-input v-model="item.unit" maxlength="16" :disabled="item.locked" /></el-form-item>
                        </div>
                      </template>
                      <template v-else-if="item.type === 'chart'">
                        <el-form-item label="组件外框">
                          <el-select v-model="item.frameId" clearable placeholder="跟随画布" :disabled="item.locked">
                            <el-option v-for="f in FRAMES" :key="f.id" :label="f.label" :value="f.id" />
                          </el-select>
                        </el-form-item>
                        <el-button size="small" type="primary" plain :disabled="item.locked" @click="openChart(item)">配置图表</el-button>
                      </template>
                    </div>
                  </div>

                  <div v-if="item.type === 'text' || isDecorationType(item.type)" class="sec-card">
                    <div class="sec-head">排版与动效</div>
                    <div class="sec-body">
                      <template v-if="item.type === 'text' || item.type !== 'screen-border'">
                        <div class="geometry">
                          <el-form-item label="字号"><el-input-number v-model="item.fontSize" :min="8" :max="240" :controls="false" :disabled="item.locked" /></el-form-item>
                          <el-form-item v-if="['kpi-badge', 'ring'].includes(item.type)" label="数值字号">
                            <el-input-number v-model="item.valueSize" :min="14" :max="160" :controls="false" :disabled="item.locked" />
                          </el-form-item>
                          <el-form-item v-else label="字重">
                            <el-select v-model="item.fontWeight" :disabled="item.locked">
                              <el-option label="常规" :value="400" /><el-option label="中等" :value="600" /><el-option label="加粗" :value="700" /><el-option label="特粗" :value="800" />
                            </el-select>
                          </el-form-item>
                        </div>
                        <div class="geometry">
                          <el-form-item label="字体">
                            <el-select v-model="item.fontFamily" :disabled="item.locked">
                              <el-option v-for="f in FONT_FAMILIES" :key="f.id" :label="f.label" :value="f.id" />
                            </el-select>
                          </el-form-item>
                          <el-form-item label="字间距"><el-input-number v-model="item.letterSpacing" :min="0" :max="40" :controls="false" :disabled="item.locked" /></el-form-item>
                        </div>
                        <div class="geometry">
                          <el-form-item v-if="item.type === 'text'" label="对齐">
                            <el-select v-model="item.textAlign" :disabled="item.locked">
                              <el-option label="左对齐" value="left" /><el-option label="居中" value="center" /><el-option label="右对齐" value="right" />
                            </el-select>
                          </el-form-item>
                          <el-form-item label="文字颜色"><el-color-picker v-model="item.color" :disabled="item.locked" /></el-form-item>
                          <el-form-item label="文字发光"><el-switch v-model="item.textGlow" :disabled="item.locked" /></el-form-item>
                        </div>
                      </template>
                      <template v-if="isDecorationType(item.type)">
                        <div class="geometry">
                          <el-form-item label="装饰配色"><el-color-picker v-model="item.accent" :disabled="item.locked" /></el-form-item>
                          <el-form-item label="开启动画"><el-switch v-model="item.animate" :disabled="item.locked" /></el-form-item>
                        </div>
                        <el-form-item label="发光强度">
                          <el-slider v-model="item.glow" :min="0" :max="1.5" :step="0.1" :disabled="item.locked" />
                        </el-form-item>
                        <div v-if="['header', 'screen-border', 'ring'].includes(item.type)" class="geometry">
                          <el-form-item label="描边线宽"><el-input-number v-model="item.strokeWidth" :min="1" :max="8" :controls="false" :disabled="item.locked" /></el-form-item>
                          <el-form-item v-if="item.animate" label="动画周期(秒)"><el-input-number v-model="item.animSpeed" :min="2" :max="60" :controls="false" :disabled="item.locked" /></el-form-item>
                        </div>
                      </template>
                    </div>
                  </div>

                  <div class="sec-card">
                    <div class="sec-head">位置与尺寸</div>
                    <div class="sec-body">
                      <div class="geometry">
                        <el-form-item v-for="(label, key) in { x: 'X', y: 'Y', width: '宽度', height: '高度' }" :key="key" :label="label">
                          <el-input-number v-model="item[key]" :min="['x', 'y'].includes(key) ? 0 : 1"
                            :max="7680" :precision="0" :controls="false" :disabled="item.locked" />
                        </el-form-item>
                      </div>
                      <el-button size="small" type="danger" plain :disabled="item.locked" @click="removeItem">删除组件</el-button>
                    </div>
                  </div>
                </template>
              </template>

              <template v-else>
                <div class="sec-card">
                  <div class="sec-head">主题风格</div>
                  <div class="sec-body">
                    <BiThemePicker v-model="config.themeId" compact />
                  </div>
                </div>

                <div class="sec-card">
                  <div class="sec-head">尺寸与页面</div>
                  <div class="sec-body">
                    <el-form-item label="大屏名称"><el-input v-model="screen.name" maxlength="128" /></el-form-item>
                    <div class="geometry">
                      <el-form-item label="画布宽度"><el-input-number v-model="config.width" :min="320" :max="7680" :precision="0" :controls="false" /></el-form-item>
                      <el-form-item label="画布高度"><el-input-number v-model="config.height" :min="320" :max="7680" :precision="0" :controls="false" /></el-form-item>
                    </div>
                    <div class="preset-pills">
                      <button v-for="[pw, ph] in [[1920, 1080], [2560, 1440], [3840, 2160]]" :key="pw" type="button"
                        class="preset-pill" @click="applyResolution(pw, ph)">{{ pw }}×{{ ph }}</button>
                    </div>
                    <el-form-item label="当前页面名"><el-input v-model="page.name" maxlength="128" /></el-form-item>
                    <el-button v-if="screen.pages.length > 1" size="small" type="danger" plain @click="removePage">删除页面</el-button>
                  </div>
                </div>

                <div class="sec-card">
                  <div class="sec-head">外框与背景</div>
                  <div class="sec-body">
                    <el-form-item label="默认组件外框">
                      <el-select v-model="config.frameId"><el-option v-for="f in FRAMES" :key="f.id" :label="f.label" :value="f.id" /></el-select>
                    </el-form-item>
                    <el-form-item label="画布背景">
                      <el-select v-model="config.background.mode"><el-option v-for="m in BACKGROUND_PRESETS" :key="m.id" :label="m.label" :value="m.id" /></el-select>
                    </el-form-item>
                    <el-form-item v-if="['solid', 'linear', 'radial'].includes(config.background.mode)" label="颜色">
                      <el-color-picker v-model="config.background.color" />
                      <el-color-picker v-if="config.background.mode !== 'solid'" v-model="config.background.color2" style="margin-left: 8px" />
                    </el-form-item>
                    <el-form-item v-if="config.background.mode === 'image'" label="背景图（http/https 或上传 ≤ 2 MB）">
                      <el-input v-model="config.background.image" placeholder="https://" @change="onBackgroundImage" />
                      <el-upload :show-file-list="false" accept="image/png,image/jpeg,image/webp" :auto-upload="false" :on-change="uploadBackground">
                        <el-button size="small" style="margin-top: 6px">上传图片</el-button>
                      </el-upload>
                    </el-form-item>
                    <el-form-item label="纹理">
                      <el-select v-model="config.background.pattern" clearable placeholder="跟随主题"><el-option v-for="p in PATTERNS" :key="p.id" :label="p.label" :value="p.id" /></el-select>
                    </el-form-item>
                  </div>
                </div>

                <div v-if="guideLines.x.length || guideLines.y.length" class="sec-card">
                  <div class="sec-head">参考线</div>
                  <div class="sec-body">
                    <div class="guide-list">
                      <template v-for="axis in ['x', 'y']" :key="axis">
                        <el-tag v-for="position in guideLines[axis]" :key="position" closable @close="removeGuide(axis, position)">
                          {{ axis.toUpperCase() }} {{ position }}
                        </el-tag>
                      </template>
                    </div>
                  </div>
                </div>
              </template>
            </el-form>
          </div>
        </aside>
      </div>
      <el-dialog v-model="chartDialog" title="图表配置" width="min(1040px, 95vw)" destroy-on-close append-to-body>
        <BiChartDesigner v-if="chartDialog" :model-value="page.items.find(entry => entry.id === chartItemId)?.chart"
          :query-data="biScreenApi.queryChartData" @confirm="saveChart" @cancel="chartDialog = false" />
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.screen-workspace { height: 100%; display: flex; flex-direction: column; min-height: 0; background: #fff; }
.draft-placeholder { flex: 1; display: grid; place-items: center; }
.screen-toolbar {
  height: 44px; flex: none; display: flex; align-items: center; justify-content: space-between;
  gap: 8px; padding: 0 12px; background: #fff; border-bottom: 1px solid var(--el-border-color-lighter);
}
.tb-group { display: flex; align-items: center; gap: 6px; min-width: 0; flex-wrap: nowrap; }
.tb-center { overflow-x: auto; }
.tb-title { font-size: 14px; font-weight: 600; color: var(--el-text-color-primary); white-space: nowrap; }
.tb-divider { width: 1px; height: 16px; background: var(--el-border-color-light); margin: 0 2px; flex: none; }
.toolbar-actions { display: flex; align-items: center; gap: 6px; }
.screen-body { min-height: 0; flex: 1; display: grid; grid-template-columns: minmax(0, 1fr); transition: grid-template-columns .18s ease; }
.screen-body.editing { grid-template-columns: 232px minmax(0, 1fr) 280px; }
.screen-body.editing.collapse-left { grid-template-columns: 0px minmax(0, 1fr) 280px; }
.screen-body.editing.collapse-right { grid-template-columns: 232px minmax(0, 1fr) 0px; }
.screen-body.editing.collapse-left.collapse-right { grid-template-columns: 0px minmax(0, 1fr) 0px; }
.dock { min-height: 0; min-width: 0; display: flex; flex-direction: column; background: #fff; overflow: hidden; }
.dock-left { border-right: 1px solid var(--el-border-color-lighter); }
.dock-right { border-left: 1px solid var(--el-border-color-lighter); }
.dock-tabs {
  flex: none; height: 38px; padding: 0 10px; border-bottom: 1px solid var(--el-border-color-lighter);
  display: grid; grid-template-columns: 1fr 1fr; gap: 4px; align-items: center; background: #fafbfc;
}
.dock-tab {
  height: 28px; border: 0; border-radius: 4px; background: transparent;
  color: var(--el-text-color-regular); font-size: 12px; font-weight: 500; cursor: pointer;
}
.dock-tab.active {
  background: #fff; color: var(--el-color-primary); font-weight: 600;
  box-shadow: 0 1px 3px rgba(0, 0, 0, .08);
}
.dock-scroll { flex: 1; min-height: 0; overflow-y: auto; padding: 10px 12px; }
.dock-empty { padding: 28px 10px; text-align: center; font-size: 12px; color: var(--el-text-color-secondary); }
.panel-title { font-size: 12px; font-weight: 600; color: var(--el-text-color-secondary); margin: 10px 0 8px; }
.panel-title:first-child { margin-top: 2px; }
.tile-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 8px; }
.comp-tile {
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 5px;
  padding: 10px 6px; border: 1px solid var(--el-border-color-lighter); border-radius: 4px;
  background: #fafcff; color: var(--el-text-color-primary); font-size: 12px; cursor: pointer; transition: all .14s;
}
.comp-tile:hover { border-color: var(--el-color-primary); background: var(--el-color-primary-light-9); color: var(--el-color-primary); }
.comp-tile svg { width: 18px; height: 18px; stroke: currentColor; fill: none; stroke-width: 1.7; stroke-linecap: round; stroke-linejoin: round; }
.guide-list { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
.screen-body :deep(.el-button + .el-button) { margin-left: 0; }
.layer-list { display: flex; flex-direction: column; gap: 4px; }
.layer-row { display: flex; align-items: center; gap: 6px; padding: 3px 6px; border-radius: 4px; border: 1px solid transparent; }
.layer-row:hover { background: #f5f7fa; }
.layer-row.active { background: var(--el-color-primary-light-9); border-color: var(--el-color-primary-light-7); }
.layer-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; text-align: left; background: transparent; color: inherit; border: 0; padding: 4px 2px; font-size: 12px; cursor: pointer; }
.layer-name[aria-pressed=true] { color: var(--el-color-primary); font-weight: 500; }
.layer-icon-btn { width: 22px; height: 22px; flex: none; padding: 0; border: 0; background: transparent; color: var(--el-text-color-secondary); cursor: pointer; display: grid; place-items: center; border-radius: 3px; }
.layer-icon-btn:hover { background: #eaf1fa; color: var(--el-color-primary); }
.layer-icon-btn.muted { opacity: 0.4; }
.layer-icon-btn.locked { color: #e6a23c; }
.layer-icon-btn svg { width: 14px; height: 14px; stroke: currentColor; fill: none; stroke-width: 1.8; }
.layer-footer {
  flex: none; padding: 8px 10px; border-top: 1px solid var(--el-border-color-lighter);
  background: #fafbfc; display: grid; grid-template-columns: repeat(4, 1fr); gap: 6px;
}
.sec-card { border: 1px solid var(--el-border-color-lighter); border-radius: 4px; margin-bottom: 10px; overflow: hidden; }
.sec-head { padding: 7px 10px; background: #f8fafc; border-bottom: 1px solid var(--el-border-color-lighter); font-size: 12px; font-weight: 600; color: var(--el-text-color-primary); }
.sec-body { padding: 10px; display: flex; flex-direction: column; gap: 6px; }
.sec-body :deep(.el-form-item) { margin-bottom: 6px; }
.sec-body :deep(.el-form-item:last-child) { margin-bottom: 0; }
.preset-pills { display: flex; gap: 4px; flex-wrap: wrap; margin-bottom: 4px; }
.preset-pill { padding: 2px 7px; font-size: 11px; border: 1px solid var(--el-border-color); border-radius: 3px; background: #f5f7fa; color: var(--el-text-color-regular); cursor: pointer; }
.preset-pill:hover { border-color: var(--el-color-primary); color: var(--el-color-primary); }
.geometry { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 8px; }
.geometry :deep(.el-input-number) { width: 100%; }
.stage-column { min-width: 0; min-height: 0; display: flex; flex-direction: column; }
.screen-stage { flex: 1; min-height: 0; overflow: auto; display: grid; place-items: safe center; background: #1b2838; position: relative; }
.screen-stage.projecting { position: fixed; inset: 0; z-index: 3000; background: #000; }
.exit-projection { position: absolute; top: 12px; right: 12px; }
.stage-surface { position: relative; flex: none; }
.stage-surface.rulers { margin: 24px 6px 6px 24px; }
.screen-canvas { position: absolute; inset: 0 auto auto 0; transform-origin: top left; color: var(--screen-text); overflow: hidden; }
.screen-item { position: absolute; box-sizing: border-box; }
.screen-item.draggable { touch-action: none; cursor: move; }
.screen-item.draggable > :deep(*) { pointer-events: none; }
.screen-body.editing .screen-canvas { touch-action: none; }
.selection-box, .marquee { position: absolute; pointer-events: none; z-index: 998; box-sizing: border-box; }
.selection-box { border: 2px dashed var(--screen-accent); }
.marquee { border: 2px solid var(--screen-accent); background: color-mix(in srgb, var(--screen-accent) 20%, transparent); }
.group-label { color: var(--el-color-primary); font-size: 12px; }
.screen-item.selected { outline: 2px solid var(--screen-accent); }
.screen-text { white-space: pre-wrap; overflow-wrap: anywhere; overflow: hidden; height: 100%; }
.screen-item.screen-border:not(.editing-item) { pointer-events: none; }
.screen-item.line { background: linear-gradient(var(--screen-accent), var(--screen-accent)) center / 100% 2px no-repeat; }
.resize-grip { position: absolute; bottom: 0; right: 0; border: 0; padding: 0; width: 22px; height: 22px; background: var(--screen-accent); cursor: nwse-resize; pointer-events: auto !important; }
.ruler { position: absolute; overflow: hidden; background: #dbe4ec; color: #293b4b; font: 10px system-ui; cursor: crosshair; }
.ruler span { position: absolute; pointer-events: none; padding: 2px; }
.ruler-x { bottom: 100%; left: 0; right: 0; height: 19px; }
.ruler-x span { border-left: 1px solid #8497aa; }
.ruler-y { right: 100%; top: 0; bottom: 0; width: 19px; }
.ruler-y span { border-top: 1px solid #8497aa; writing-mode: vertical-rl; }
.guide { position: absolute; pointer-events: none; background: #efb944; z-index: 999; }
.guide.x { top: 0; bottom: 0; width: 1px; }
.guide.y { left: 0; right: 0; height: 1px; }
.guide.snap { background: #49e4dc; }
.stage-bottom {
  height: 36px; flex: none; display: flex; align-items: center; justify-content: space-between;
  gap: 8px; padding: 0 12px; background: #fff; border-top: 1px solid var(--el-border-color-lighter);
}
.page-tabs { display: flex; align-items: center; gap: 6px; overflow: auto; }
.zoom-bar { display: flex; align-items: center; gap: 4px; flex: none; }
.zoom-select { width: 128px; }
.fullscreen-pages { display: flex; gap: 6px; position: absolute; bottom: 12px; }
.exit-projection, .fullscreen-pages button { color: white; background: #202d40; border: 1px solid #8497aa; padding: 5px 10px; cursor: pointer; }
.fullscreen-pages button[aria-pressed=true] { background: #225d79; }
@media (max-width: 1120px) {
  .screen-body.editing { grid-template-columns: 200px minmax(0, 1fr) 248px; }
}
@media (max-width: 760px) {
  .screen-toolbar { height: auto; padding: 6px 10px; flex-wrap: wrap; }
  .screen-body.editing { display: flex; flex-direction: column; overflow: auto; }
  .stage-column { min-height: 320px; }
  .dock { flex: none; max-height: 260px; }
}
</style>
