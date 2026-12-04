<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import BiChartDesigner from './BiChartDesigner.vue'
import BiChartRenderer from './BiChartRenderer.vue'
import BiDecoration from './BiDecoration.vue'
import BiFilterWidget from './BiFilterWidget.vue'
import BiFrame, { FRAMES } from './BiFrame.vue'
import BiThemePicker from './BiThemePicker.vue'
import { mergeChartFilters } from './bi-chart-model.js'
import { biDatasetApi } from './bi-dataset-api.js'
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
  formatClockTime,
  isDecorationType,
  itemBounds,
  newId,
  nextCarouselPageId,
  normalizeScreenConfig,
  selectionUnits,
  snapPosition,
} from './bi-screen-model.js'

const props = defineProps({
  screenId: { type: Number, default: 0 },
  mode: { type: String, required: true },
  canEdit: Boolean,
  published: Boolean,
  publicScreen: { type: Object, default: null },
  queryData: { type: Function, default: null },
  queryFieldValues: { type: Function, default: null },
  hideToolbar: Boolean,
})
const emit = defineEmits(['close', 'edit', 'saved'])
const effectiveQueryData = computed(() => props.queryData || biScreenApi.queryChartData)
const effectiveQueryFieldValues = computed(() => props.queryFieldValues || biScreenApi.queryFieldValues)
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
const screenCanvas = ref(null)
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
const openSections = ref({ theme: true, size: true, play: true, bg: true, guides: true, appearance: true, typo: true, layout: true })
const now = ref(new Date())
const filterValues = reactive({})
const linkageState = ref([])
const carouselPaused = ref(false)
const datasets = ref([])
const filterFields = ref([])
let observer
let gesture
let clockTimer = null
let carouselTimer = null
let refreshTimer = null

function toggleSection(key) {
  openSections.value[key] = !openSections.value[key]
}

const COMPONENT_ICONS = Object.freeze({
  chart: 'M4 20h16M7 16V9M12 16V5M17 16v-4',
  text: 'M5 6h14M12 6v13',
  image: 'M4 5h16v14H4zM8.5 10.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM20 15l-4.5-4.5L7 19',
  clock: 'M12 4a8 8 0 1 0 0 16 8 8 0 1 0 0-16M12 8v4l3 2',
  filter: 'M4 5h16l-6 7v6l-4 2v-8z',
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

const pageChartItems = computed(() => (page.value?.items || []).filter(entry => entry.type === 'chart'))
const pageBindableTargets = computed(() => (page.value?.items || [])
  .filter(entry => entry.type === 'chart' || (['kpi-badge', 'ring'].includes(entry.type) && entry.dataMode === 'dataset')))
const pageFilterWidgets = computed(() => (page.value?.items || [])
  .filter(entry => entry.type === 'filter' && entry.widget)
  .map(entry => ({
    ...entry.widget,
    ...(filterValues[entry.id] || {}),
    field: entry.widget.field,
    targetChartIds: entry.widget.targetChartIds,
  })))

function extraFiltersFor(layer) {
  return mergeChartFilters(pageFilterWidgets.value, layer.id, linkageState.value)
}

function onChartSelect({ chartId, field, value }) {
  if (editing.value || config.value?.enableLinkage === false || !field) return
  const targets = pageChartItems.value.map(c => c.id).filter(id => id !== chartId)
  if (!targets.length) return
  const same = linkageState.value.find(e => e.sourceChartId === chartId && e.field === field && e.values[0] === value)
  linkageState.value = linkageState.value.filter(e => e.sourceChartId !== chartId)
  if (!same) {
    linkageState.value.push({ sourceChartId: chartId, targetChartIds: targets, field, operator: 'EQ', values: [value] })
  }
}

function clearLinkage() {
  linkageState.value = []
}

function onItemImageChange(target) {
  if (!target?.src) return
  const check = validateImageSource(target.src)
  if (!check.ok) {
    ElMessage.warning(check.error)
    target.src = ''
  }
}

function uploadItemImage(file, target) {
  const raw = file?.raw
  if (!raw || !target) return
  if (raw.size > 2 * 1024 * 1024) return ElMessage.warning('图片不能超过 2 MB')
  const reader = new FileReader()
  reader.onload = () => {
    const result = String(reader.result || '')
    const check = validateImageSource(result)
    if (!check.ok) return ElMessage.warning(check.error)
    target.src = result
  }
  reader.readAsDataURL(raw)
}

async function ensureDatasetsLoaded() {
  if (datasets.value.length) return
  const rows = await biDatasetApi.tree().catch(() => [])
  datasets.value = (rows || []).filter(n => n.nodeType === 'DATASET' && n.datasetId)
}

async function loadFilterFields(datasetId) {
  filterFields.value = []
  if (!datasetId) return
  try {
    const d = await biDatasetApi.get(datasetId)
    filterFields.value = (d?.fields || []).filter(f => f.checked).map(f => (f.displayName || f.originName || '').trim()).filter(Boolean)
  } catch {
    filterFields.value = []
  }
}

watch(
  () => [item.value?.id, item.value?.type, item.value?.widget?.datasetId, item.value?.dataMode, item.value?.datasetId],
  ([, type, filterDsId, dataMode, decoDsId]) => {
    if (!editing.value) return
    if (type === 'filter') {
      ensureDatasetsLoaded()
      if (filterDsId) loadFilterFields(filterDsId)
      else filterFields.value = []
    } else if (['kpi-badge', 'ring'].includes(type) && dataMode === 'dataset') {
      ensureDatasetsLoaded()
      if (decoDsId) loadFilterFields(decoDsId)
      else filterFields.value = []
    }
  },
)

function resetPlayTimers() {
  if (carouselTimer) { clearInterval(carouselTimer); carouselTimer = null }
  if (refreshTimer) { clearInterval(refreshTimer); refreshTimer = null }
  if (editing.value || !screen.value) return
  const cs = Number(config.value?.carouselSeconds) || 0
  if (cs >= 3 && (screen.value.pages?.length || 0) > 1 && !carouselPaused.value) {
    carouselTimer = setInterval(() => {
      const next = nextCarouselPageId(screen.value?.pages, pageId.value)
      if (next && next !== pageId.value) selectPage(next)
    }, cs * 1000)
  }
  const rs = Number(config.value?.refreshSeconds) || 0
  if (rs >= 5) {
    refreshTimer = setInterval(() => { refreshKey.value++ }, rs * 1000)
  }
}

watch(() => [editing.value, screen.value?.pages?.length, config.value?.carouselSeconds, config.value?.refreshSeconds, carouselPaused.value], resetPlayTimers)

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
  clockTimer = setInterval(() => { now.value = new Date() }, 1000)
  try {
    if (props.publicScreen) {
      screen.value = JSON.parse(JSON.stringify(props.publicScreen))
      pageId.value = screen.value.pages?.[0]?.id ?? null
      resetHistory()
      resetPlayTimers()
    } else if (editing.value || props.published) {
      screen.value = await (editing.value ? biScreenApi.get(props.screenId) : biScreenApi.getPublished(props.screenId))
      pageId.value = screen.value.pages[0].id
      resetHistory()
      resetPlayTimers()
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

watch(() => props.publicScreen, next => {
  if (!next) return
  screen.value = JSON.parse(JSON.stringify(next))
  pageId.value = screen.value.pages?.[0]?.id ?? null
  loading.value = false
  resetHistory()
  resetPlayTimers()
})

onBeforeUnmount(() => {
  if (clockTimer) clearInterval(clockTimer)
  if (carouselTimer) clearInterval(carouselTimer)
  if (refreshTimer) clearInterval(refreshTimer)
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
  linkageState.value = []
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
  const cleanName = screen.value.name?.trim() || ''
  if (!cleanName) {
    ElMessage.warning('请输入大屏名称')
    return
  }
  screen.value.name = cleanName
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

function getExportElement() {
  return screenCanvas.value
}

function getExportSnapshot() {
  if (!screen.value) return null
  return {
    name: screen.value.name,
    config: screen.value.config,
    pages: screen.value.pages,
    activePageId: pageId.value,
    filterWidgets: pageFilterWidgets.value,
    linkageState: linkageState.value,
  }
}

defineExpose({
  confirmLeave,
  getExportElement,
  getExportSnapshot,
  refresh: () => { refreshKey.value++ },
  fullscreen,
})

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
      <header v-if="!hideToolbar" class="screen-toolbar">
        <div class="tb-group">
          <template v-if="editing">
            <div class="studio-brand">
              <svg viewBox="0 0 24 24" class="brand-svg" aria-hidden="true">
                <path d="M12 2L3 7l9 5 9-5-9-5z" fill="#3b82f6" />
                <path d="M3 12l9 5 9-5" stroke="#2563eb" stroke-width="2" fill="none" stroke-linecap="round" stroke-linejoin="round" />
                <path d="M3 17l9 5 9-5" stroke="#60a5fa" stroke-width="2" fill="none" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
              <span>大屏可视化编辑器</span>
            </div>
            <span class="tb-divider" />
            <button type="button" class="tb-btn" :disabled="saving" @click="close">
              <svg viewBox="0 0 24 24"><path d="M19 12H5m6-6l-6 6 6 6" /></svg>
              <span>退出编辑</span>
            </button>
            <input v-model="screen.name" class="tb-name-input" maxlength="128" aria-label="大屏名称" placeholder="请输入大屏名称" :disabled="saving" />
            <button type="button" class="tb-btn tb-toggle" :class="{ active: !leftCollapsed }" @click="leftCollapsed = !leftCollapsed">
              <svg viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="2" /><line x1="9" y1="4" x2="9" y2="20" /></svg>
              <span>左侧栏</span>
            </button>
          </template>
          <strong v-else class="tb-title">{{ screen.name }}</strong>
        </div>

        <div v-if="editing" class="tb-group tb-center">
          <button type="button" class="tb-btn" :disabled="saving || historyIndex <= 0" @click="travelHistory(-1)">
            <svg viewBox="0 0 24 24"><path d="M9 14L4 9l5-5" /><path d="M4 9h10.5a5.5 5.5 0 0 1 0 11H11" /></svg>
            <span>撤销</span>
          </button>
          <button type="button" class="tb-btn" :disabled="saving || historyIndex >= history.length - 1" @click="travelHistory(1)">
            <svg viewBox="0 0 24 24"><path d="M15 14l5-5-5-5" /><path d="M20 9H9.5a5.5 5.5 0 0 0 0 11H13" /></svg>
            <span>重做</span>
          </button>
          <label class="tb-btn tb-check" :class="{ active: snapping }">
            <el-checkbox v-model="snapping">吸附</el-checkbox>
          </label>
          <el-dropdown trigger="click" :disabled="!canArrange">
            <button type="button" class="tb-btn" :disabled="!canArrange">
              <svg viewBox="0 0 24 24"><line x1="4" y1="4" x2="4" y2="20" /><rect x="8" y="6" width="12" height="5" rx="1" /><rect x="8" y="13" width="8" height="5" rx="1" /></svg>
              <span>对齐与分布</span>
            </button>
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
          <button type="button" class="tb-btn" :disabled="!canArrange" @click="changeGroup(true)">
            <svg viewBox="0 0 24 24"><rect x="4" y="4" width="7" height="7" rx="1" /><rect x="13" y="4" width="7" height="7" rx="1" /><rect x="4" y="13" width="7" height="7" rx="1" /><rect x="13" y="13" width="7" height="7" rx="1" /></svg>
            <span>组合</span>
          </button>
          <button type="button" class="tb-btn" :disabled="!canUngroup" @click="changeGroup(false)">
            <svg viewBox="0 0 24 24"><rect x="4" y="4" width="16" height="16" rx="2" stroke-dasharray="3 2" /><rect x="8" y="8" width="8" height="8" rx="1" /></svg>
            <span>解组</span>
          </button>
          <button type="button" class="tb-btn" :disabled="saving" @click="loadShowcase">
            <svg viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="2" /><path d="M3 10h18M10 10v10" /></svg>
            <span>载入示例布局</span>
          </button>
        </div>

        <div class="tb-group toolbar-actions">
          <template v-if="editing">
            <button type="button" class="tb-btn tb-toggle" :class="{ active: !rightCollapsed }" @click="rightCollapsed = !rightCollapsed">
              <svg viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="2" /><line x1="15" y1="4" x2="15" y2="20" /></svg>
              <span>属性栏</span>
            </button>
            <button v-if="published" type="button" class="tb-btn" :disabled="saving" @click="restorePublished">恢复已发布</button>
            <button type="button" class="tb-btn tb-primary" :disabled="saving" @click="save">
              <svg viewBox="0 0 24 24"><path d="M19 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v11a2 2 0 0 1-2 2z" /><polyline points="17 21 17 13 7 13 7 21" /><polyline points="7 3 7 8 15 8" /></svg>
              <span>{{ saving ? '保存中...' : '保存草稿' }}</span>
            </button>
          </template>
          <template v-else>
            <button v-if="linkageState.length" type="button" class="tb-btn" @click="clearLinkage">
              <span>清除联动</span>
            </button>
            <button type="button" class="tb-btn" @click="refreshKey++">
              <svg viewBox="0 0 24 24"><path d="M23 4v6h-6M1 20v-6h6" /><path d="M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15" /></svg>
              <span>刷新数据</span>
            </button>
            <button v-if="canEdit" type="button" class="tb-btn" @click="emit('edit')">
              <svg viewBox="0 0 24 24"><path d="M12 20h9M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z" /></svg>
              <span>编辑草稿</span>
            </button>
            <button v-if="screen.status === 'PUBLISHED'" type="button" class="tb-btn tb-primary" @click="fullscreen">
              <svg viewBox="0 0 24 24"><path d="M8 3H5a2 2 0 0 0-2 2v3m18 0V5a2 2 0 0 0-2-2h-3m0 18h3a2 2 0 0 0 2-2v-3M3 16v3a2 2 0 0 0 2 2h3" /></svg>
              <span>全屏投屏</span>
            </button>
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
              <div ref="screenCanvas" class="screen-canvas" :tabindex="editing ? 0 : undefined" :aria-label="editing ? '大屏画布' : undefined" :style="canvasStyle" @pointerdown.self="startMarquee" @pointermove="pointerMove" @pointerup="pointerEnd"
                @pointercancel="pointerEnd" @lostpointercapture="pointerEnd">
                <div v-for="layer in page.items.filter(entry => !entry.hidden)" :key="layer.id" class="screen-item"
                  :class="[{ selected: editing && selection.includes(layer.id), draggable: editing && !layer.locked, 'editing-item': editing }, layer.type]"
                  :style="rectStyle(layer)" @pointerdown="pointerStart($event, layer)">
                  <div v-if="layer.type === 'text'" class="screen-text" :style="buildTextStyle(layer)">{{ layer.text }}</div>
                  <div v-else-if="layer.type === 'image'" class="screen-image" :style="{ borderRadius: `${layer.radius ?? 6}px`, opacity: layer.opacity ?? 1 }">
                    <img v-if="validateImageSource(layer.src).ok" :src="layer.src" :alt="layer.name" :style="{ objectFit: layer.fit || 'contain' }" />
                    <div v-else class="image-placeholder">请配置图片地址或上传</div>
                  </div>
                  <div v-else-if="layer.type === 'clock'" class="screen-clock" :style="buildTextStyle(layer)">
                    {{ formatClockTime(now, layer.format, layer.showWeekday) }}
                  </div>
                  <BiFrame v-else-if="layer.type === 'filter'" :frame-id="frameOf(layer)" :opacity="1">
                    <div class="screen-filter">
                      <BiFilterWidget v-if="layer.widget?.datasetId && layer.widget?.field"
                        :config="{ ...layer.widget, id: layer.id }"
                        :query-values="effectiveQueryFieldValues"
                        :model-value="filterValues[layer.id] || { operator: 'EQ', values: [] }"
                        @update:model-value="filterValues[layer.id] = $event" />
                      <div v-else class="image-placeholder">请在右侧配置过滤数据集与字段</div>
                    </div>
                  </BiFrame>
                  <BiFrame v-else-if="layer.type === 'frame'" :frame-id="layer.frameId || config.frameId || 'corner'" :opacity="layer.opacity ?? 1" />
                  <BiDecoration v-else-if="isDecorationType(layer.type)" :item="layer" :theme="theme"
                    :query-data="effectiveQueryData" :extra-filters="extraFiltersFor(layer)" :refresh-key="refreshKey" />
                  <BiFrame v-else-if="layer.type === 'chart'" :frame-id="frameOf(layer)" :title="layer.chart?.name" :show-title="true"><BiChartRenderer :chart="frameOf(layer) === 'titlebar' ? { ...layer.chart, styleConfig: { ...layer.chart.styleConfig, showTitle: false } } : layer.chart"
                    :extra-filters="extraFiltersFor(layer)" :theme="theme"
                    :interactive="!editing" :refresh-key="refreshKey" :query-data="effectiveQueryData"
                    @select="onChartSelect({ chartId: layer.id, field: $event.field, value: $event.value })" /></BiFrame>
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
              <button v-if="Number(config.carouselSeconds) >= 3" type="button" @click="carouselPaused = !carouselPaused">
                {{ carouselPaused ? '继续轮播' : '暂停轮播' }}
              </button>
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
                  <div class="prop-section">
                    <button type="button" class="prop-section-head" @click="toggleSection('appearance')">
                      <span>外观与内容</span>
                      <svg viewBox="0 0 24 24" :class="{ open: openSections.appearance }"><path d="M6 9l6 6 6-6" /></svg>
                    </button>
                    <div v-show="openSections.appearance" class="prop-section-body">
                      <el-form-item label="图层名称"><el-input v-model="item.name" maxlength="128" :disabled="item.locked" /></el-form-item>
                      <el-form-item v-if="item.type === 'text'" label="显示文本">
                        <el-input v-model="item.text" type="textarea" :rows="3" :disabled="item.locked" />
                      </el-form-item>
                      <template v-else-if="item.type === 'image'">
                        <el-form-item label="图片地址（http/https 或上传 ≤ 2 MB）">
                          <el-input v-model="item.src" placeholder="https://" :disabled="item.locked" @change="onItemImageChange(item)" />
                          <el-upload :show-file-list="false" accept="image/png,image/jpeg,image/webp" :auto-upload="false"
                            :disabled="item.locked" :on-change="f => uploadItemImage(f, item)">
                            <el-button size="small" style="margin-top: 6px" :disabled="item.locked">上传图片</el-button>
                          </el-upload>
                        </el-form-item>
                        <div class="geometry">
                          <el-form-item label="填充方式">
                            <el-select v-model="item.fit" :disabled="item.locked">
                              <el-option label="等比完整" value="contain" /><el-option label="铺满裁剪" value="cover" /><el-option label="拉伸填充" value="fill" />
                            </el-select>
                          </el-form-item>
                          <el-form-item label="圆角(px)">
                            <el-input-number v-model="item.radius" :min="0" :max="200" :controls="false" :disabled="item.locked" />
                          </el-form-item>
                        </div>
                        <el-form-item label="不透明度">
                          <el-slider v-model="item.opacity" :min="0.1" :max="1" :step="0.05" :disabled="item.locked" />
                        </el-form-item>
                      </template>
                      <template v-else-if="item.type === 'clock'">
                        <el-form-item label="时间格式">
                          <el-select v-model="item.format" :disabled="item.locked">
                            <el-option label="YYYY-MM-DD HH:mm:ss" value="YYYY-MM-DD HH:mm:ss" />
                            <el-option label="YYYY年MM月DD日 HH:mm:ss" value="YYYY年MM月DD日 HH:mm:ss" />
                            <el-option label="HH:mm:ss" value="HH:mm:ss" />
                            <el-option label="YYYY-MM-DD" value="YYYY-MM-DD" />
                          </el-select>
                        </el-form-item>
                        <el-form-item label="显示星期">
                          <el-switch v-model="item.showWeekday" :disabled="item.locked" />
                        </el-form-item>
                      </template>
                      <template v-else-if="item.type === 'filter' && item.widget">
                        <el-form-item label="显示名称">
                          <el-input v-model="item.widget.label" maxlength="60" :disabled="item.locked" />
                        </el-form-item>
                        <el-form-item label="数据集">
                          <el-select v-model="item.widget.datasetId" filterable :disabled="item.locked"
                            @change="item.widget.field = ''; loadFilterFields(item.widget.datasetId)">
                            <el-option v-for="d in datasets" :key="d.datasetId" :label="d.name" :value="d.datasetId" />
                          </el-select>
                        </el-form-item>
                        <el-form-item label="过滤字段">
                          <el-select v-model="item.widget.field" filterable :disabled="item.locked">
                            <el-option v-for="f in filterFields" :key="f" :label="f" :value="f" />
                          </el-select>
                        </el-form-item>
                        <el-form-item label="控件类型">
                          <el-select v-model="item.widget.kind" :disabled="item.locked">
                            <el-option label="文本模糊" value="text" /><el-option label="单选下拉" value="select" />
                            <el-option label="多选下拉" value="multi" /><el-option label="数值区间" value="number" />
                            <el-option label="日期区间" value="date" />
                          </el-select>
                        </el-form-item>
                        <el-form-item label="作用本页组件（空=全部）">
                          <el-select v-model="item.widget.targetChartIds" multiple :disabled="item.locked">
                            <el-option v-for="c in pageBindableTargets" :key="c.id" :label="c.name" :value="c.id" />
                          </el-select>
                        </el-form-item>
                      </template>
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
                        <template v-if="['kpi-badge', 'ring'].includes(item.type)">
                          <el-form-item label="数值来源">
                            <el-radio-group v-model="item.dataMode" :disabled="item.locked" size="small"
                              @change="item.dataMode === 'dataset' && ensureDatasetsLoaded()">
                              <el-radio-button value="static">静态文本</el-radio-button>
                              <el-radio-button value="dataset">数据集动态取数</el-radio-button>
                            </el-radio-group>
                          </el-form-item>
                          <template v-if="item.dataMode === 'dataset'">
                            <el-form-item label="数据集">
                              <el-select v-model="item.datasetId" filterable :disabled="item.locked"
                                @change="item.metricField = ''; loadFilterFields(item.datasetId)">
                                <el-option v-for="d in datasets" :key="d.datasetId" :label="d.name" :value="d.datasetId" />
                              </el-select>
                            </el-form-item>
                            <el-form-item label="度量字段">
                              <el-select v-model="item.metricField" filterable :disabled="item.locked">
                                <el-option v-for="f in filterFields" :key="f" :label="f" :value="f" />
                              </el-select>
                            </el-form-item>
                            <div class="geometry">
                              <el-form-item label="聚合方式">
                                <el-select v-model="item.aggregation" :disabled="item.locked">
                                  <el-option label="求和(SUM)" value="SUM" />
                                  <el-option label="平均(AVG)" value="AVG" />
                                  <el-option label="计数(COUNT)" value="COUNT" />
                                  <el-option label="去重(COUNT_DISTINCT)" value="COUNT_DISTINCT" />
                                  <el-option label="最大(MAX)" value="MAX" />
                                  <el-option label="最小(MIN)" value="MIN" />
                                </el-select>
                              </el-form-item>
                              <el-form-item label="小数位">
                                <el-input-number v-model="item.decimals" :min="0" :max="6" :precision="0" :controls="false" :disabled="item.locked" />
                              </el-form-item>
                            </div>
                            <div class="geometry">
                              <el-form-item label="千分位"><el-switch v-model="item.thousandsSep" :disabled="item.locked" /></el-form-item>
                              <el-form-item label="单位"><el-input v-model="item.unit" maxlength="16" :disabled="item.locked" /></el-form-item>
                            </div>
                          </template>
                          <div v-else class="geometry">
                            <el-form-item label="指标数值"><el-input v-model="item.value" maxlength="40" :disabled="item.locked" /></el-form-item>
                            <el-form-item label="单位"><el-input v-model="item.unit" maxlength="16" :disabled="item.locked" /></el-form-item>
                          </div>
                        </template>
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

                  <div v-if="item.type === 'text' || item.type === 'clock' || isDecorationType(item.type)" class="prop-section">
                    <button type="button" class="prop-section-head" @click="toggleSection('typo')">
                      <span>排版与动效</span>
                      <svg viewBox="0 0 24 24" :class="{ open: openSections.typo }"><path d="M6 9l6 6 6-6" /></svg>
                    </button>
                    <div v-show="openSections.typo" class="prop-section-body">
                      <template v-if="item.type === 'text' || item.type === 'clock' || item.type !== 'screen-border'">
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

                  <div class="prop-section">
                    <button type="button" class="prop-section-head" @click="toggleSection('layout')">
                      <span>位置与尺寸</span>
                      <svg viewBox="0 0 24 24" :class="{ open: openSections.layout }"><path d="M6 9l6 6 6-6" /></svg>
                    </button>
                    <div v-show="openSections.layout" class="prop-section-body">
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
                <div class="prop-section">
                  <button type="button" class="prop-section-head" @click="toggleSection('theme')">
                    <span>主题风格</span>
                    <svg viewBox="0 0 24 24" :class="{ open: openSections.theme }"><path d="M6 9l6 6 6-6" /></svg>
                  </button>
                  <div v-show="openSections.theme" class="prop-section-body">
                    <BiThemePicker v-model="config.themeId" compact />
                  </div>
                </div>

                <div class="prop-section">
                  <button type="button" class="prop-section-head" @click="toggleSection('size')">
                    <span>尺寸与页面</span>
                    <svg viewBox="0 0 24 24" :class="{ open: openSections.size }"><path d="M6 9l6 6 6-6" /></svg>
                  </button>
                  <div v-show="openSections.size" class="prop-section-body">
                    <el-form-item label="大屏名称"><el-input v-model="screen.name" maxlength="128" /></el-form-item>
                    <div class="geometry">
                      <el-form-item label="画布宽度"><el-input-number v-model="config.width" :min="320" :max="7680" :precision="0" :controls="false" /></el-form-item>
                      <el-form-item label="画布高度"><el-input-number v-model="config.height" :min="320" :max="7680" :precision="0" :controls="false" /></el-form-item>
                    </div>
                    <div class="preset-pills">
                      <button v-for="[pw, ph] in [[1920, 1080], [2560, 1440], [3840, 2160]]" :key="pw" type="button"
                        class="preset-pill" :class="{ active: config.width === pw && config.height === ph }"
                        @click="applyResolution(pw, ph)">{{ pw }}×{{ ph }}</button>
                    </div>
                    <el-form-item label="当前页面名"><el-input v-model="page.name" maxlength="128" /></el-form-item>
                    <el-button v-if="screen.pages.length > 1" size="small" type="danger" plain @click="removePage">删除页面</el-button>
                  </div>
                </div>

                <div class="prop-section">
                  <button type="button" class="prop-section-head" @click="toggleSection('play')">
                    <span>播放与联动</span>
                    <svg viewBox="0 0 24 24" :class="{ open: openSections.play }"><path d="M6 9l6 6 6-6" /></svg>
                  </button>
                  <div v-show="openSections.play" class="prop-section-body">
                    <div class="geometry">
                      <el-form-item label="轮播秒数(0关闭)"><el-input-number v-model="config.carouselSeconds" :min="0" :max="600" :precision="0" :controls="false" /></el-form-item>
                      <el-form-item label="刷新秒数(0关闭)"><el-input-number v-model="config.refreshSeconds" :min="0" :max="3600" :precision="0" :controls="false" /></el-form-item>
                    </div>
                    <el-form-item label="开启图表联动">
                      <el-switch v-model="config.enableLinkage" />
                    </el-form-item>
                  </div>
                </div>

                <div class="prop-section">
                  <button type="button" class="prop-section-head" @click="toggleSection('bg')">
                    <span>外框与背景</span>
                    <svg viewBox="0 0 24 24" :class="{ open: openSections.bg }"><path d="M6 9l6 6 6-6" /></svg>
                  </button>
                  <div v-show="openSections.bg" class="prop-section-body">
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

                <div v-if="guideLines.x.length || guideLines.y.length" class="prop-section">
                  <button type="button" class="prop-section-head" @click="toggleSection('guides')">
                    <span>参考线</span>
                    <svg viewBox="0 0 24 24" :class="{ open: openSections.guides }"><path d="M6 9l6 6 6-6" /></svg>
                  </button>
                  <div v-show="openSections.guides" class="prop-section-body">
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
          :query-data="effectiveQueryData" @confirm="saveChart" @cancel="chartDialog = false" />
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.screen-workspace { height: 100%; display: flex; flex-direction: column; min-height: 0; background: #fff; }
.draft-placeholder { flex: 1; display: grid; place-items: center; }
.screen-toolbar {
  height: 54px; flex: none; display: flex; align-items: center; justify-content: space-between;
  gap: 10px; padding: 0 16px; background: #fff; border-bottom: 1px solid #e8edf5;
}
.studio-brand { display: flex; align-items: center; gap: 8px; font-size: 15px; font-weight: 700; color: #1e293b; white-space: nowrap; }
.brand-svg { width: 22px; height: 22px; flex: none; }
.tb-group { display: flex; align-items: center; gap: 8px; min-width: 0; flex-wrap: nowrap; }
.tb-center { overflow-x: auto; padding: 2px 0; }
.tb-title { font-size: 14px; font-weight: 700; color: #1e293b; white-space: nowrap; padding: 0 2px; }
.tb-name-input {
  width: 180px; max-width: 240px; height: 30px; padding: 0 8px;
  font-size: 14px; font-weight: 700; color: #1e293b;
  border: 1px solid transparent; border-radius: 6px; background: transparent;
  outline: none; transition: all .15s ease;
}
.tb-name-input:hover:not(:disabled) { border-color: #cbd5e1; background: #f8fafc; }
.tb-name-input:focus { border-color: #3b82f6; background: #fff; box-shadow: 0 0 0 2px rgba(59, 130, 246, .14); }
.tb-divider { width: 1px; height: 18px; background: #e2e8f0; margin: 0 2px; flex: none; }
.tb-btn {
  height: 32px; padding: 0 12px; border-radius: 8px; border: 1px solid #e6ecf4; background: #fff;
  color: #475569; font-size: 12px; font-weight: 500; display: inline-flex; align-items: center; gap: 6px;
  cursor: pointer; white-space: nowrap; transition: all .15s ease;
}
.tb-btn svg { width: 14px; height: 14px; stroke: currentColor; fill: none; stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round; flex: none; }
.tb-btn:hover:not(:disabled) { border-color: #cbd5e1; background: #f8fafc; color: #1e293b; }
.tb-btn:disabled { opacity: 0.45; cursor: not-allowed; }
.tb-btn.tb-toggle.active { border-color: #bfdbfe; background: #eff6ff; color: #2563eb; }
.tb-btn.tb-check { padding: 0 10px; }
.tb-btn.tb-check :deep(.el-checkbox) { height: auto; color: inherit; font-weight: 500; }
.tb-btn.tb-primary {
  border: 0; color: #fff; font-weight: 600;
  background: linear-gradient(135deg, #3b82f6 0%, #2563eb 100%);
  box-shadow: 0 4px 12px rgba(37, 99, 235, .26);
}
.tb-btn.tb-primary:hover:not(:disabled) { filter: brightness(1.06); color: #fff; background: linear-gradient(135deg, #3b82f6 0%, #2563eb 100%); }
.toolbar-actions { display: flex; align-items: center; gap: 8px; }
.screen-body { min-height: 0; flex: 1; display: grid; grid-template-columns: minmax(0, 1fr); transition: grid-template-columns .18s ease; }
.screen-body.editing { grid-template-columns: 236px minmax(0, 1fr) 288px; }
.screen-body.editing.collapse-left { grid-template-columns: 0px minmax(0, 1fr) 288px; }
.screen-body.editing.collapse-right { grid-template-columns: 236px minmax(0, 1fr) 0px; }
.screen-body.editing.collapse-left.collapse-right { grid-template-columns: 0px minmax(0, 1fr) 0px; }
.screen-body.editing.collapse-left .dock-left,
.screen-body.editing.collapse-right .dock-right { border: 0; }
.dock { min-height: 0; min-width: 0; display: flex; flex-direction: column; background: #fff; overflow: hidden; }
.dock-left { border-right: 1px solid #e8edf5; }
.dock-right { border-left: 1px solid #e8edf5; }
.dock-tabs {
  flex: none; height: 44px; padding: 0 12px; border-bottom: 1px solid #eef2f7;
  display: grid; grid-template-columns: 1fr 1fr; align-items: stretch; background: #fff;
}
.dock-tab {
  position: relative; border: 0; background: transparent; color: #64748b;
  font-size: 13px; font-weight: 500; cursor: pointer; transition: color .15s;
}
.dock-tab:hover { color: #334155; }
.dock-tab.active { color: #2563eb; font-weight: 600; }
.dock-tab.active::after {
  content: ""; position: absolute; left: 16%; right: 16%; bottom: 0; height: 2px;
  border-radius: 2px 2px 0 0; background: #2563eb;
}
.dock-scroll { flex: 1; min-height: 0; overflow-y: auto; padding: 12px 14px; }
.dock-right .dock-scroll { padding: 0; }
.dock-empty { padding: 32px 14px; text-align: center; font-size: 12px; color: #94a3b8; }
.panel-title { font-size: 13px; font-weight: 600; color: #334155; margin: 14px 0 10px; }
.panel-title:first-child { margin-top: 2px; }
.tile-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px; }
.comp-tile {
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 7px;
  padding: 13px 6px; border: 1px solid #e8edf5; border-radius: 8px;
  background: #fafcff; color: #334155; font-size: 12px; font-weight: 500;
  cursor: pointer; transition: all .15s ease; box-shadow: 0 1px 2px rgba(15, 23, 42, .03);
}
.comp-tile:hover {
  border-color: #93c5fd; background: #eff6ff; color: #2563eb;
  box-shadow: 0 2px 8px rgba(37, 99, 235, .1); transform: translateY(-1px);
}
.comp-tile svg { width: 20px; height: 20px; stroke: currentColor; fill: none; stroke-width: 1.7; stroke-linecap: round; stroke-linejoin: round; }
.guide-list { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
.screen-body :deep(.el-button + .el-button) { margin-left: 0; }
.layer-list { display: flex; flex-direction: column; gap: 4px; }
.layer-row { display: flex; align-items: center; gap: 6px; padding: 5px 8px; border-radius: 6px; border: 1px solid transparent; }
.layer-row:hover { background: #f8fafc; }
.layer-row.active { background: #eff6ff; border-color: #bfdbfe; }
.layer-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; text-align: left; background: transparent; color: #334155; border: 0; padding: 4px 2px; font-size: 12px; cursor: pointer; }
.layer-name[aria-pressed=true] { color: #2563eb; font-weight: 600; }
.layer-icon-btn { width: 24px; height: 24px; flex: none; padding: 0; border: 0; background: transparent; color: #94a3b8; cursor: pointer; display: grid; place-items: center; border-radius: 4px; }
.layer-icon-btn:hover { background: #e0f2fe; color: #2563eb; }
.layer-icon-btn.muted { opacity: 0.4; }
.layer-icon-btn.locked { color: #f59e0b; }
.layer-icon-btn svg { width: 14px; height: 14px; stroke: currentColor; fill: none; stroke-width: 1.8; }
.layer-footer {
  flex: none; padding: 10px 12px; border-top: 1px solid #eef2f7;
  background: #f8fafc; display: grid; grid-template-columns: repeat(4, 1fr); gap: 6px;
}
.prop-section { border-bottom: 1px solid #eef2f7; }
.prop-section-head {
  width: 100%; border: 0; background: transparent; padding: 12px 14px;
  display: flex; align-items: center; justify-content: space-between;
  font-size: 13px; font-weight: 600; color: #1e293b; cursor: pointer;
}
.prop-section-head:hover { background: #fafcff; }
.prop-section-head svg { width: 14px; height: 14px; stroke: #94a3b8; fill: none; stroke-width: 2; transition: transform .15s; }
.prop-section-head svg.open { transform: rotate(180deg); }
.prop-section-body { padding: 0 14px 14px; display: flex; flex-direction: column; gap: 6px; }
.prop-section-body :deep(.el-form-item) { margin-bottom: 8px; }
.prop-section-body :deep(.el-form-item:last-child) { margin-bottom: 0; }
.prop-section-body :deep(.el-form-item__label) { font-size: 12px; color: #64748b; padding-bottom: 4px; }
.prop-section-body :deep(.el-input__wrapper),
.prop-section-body :deep(.el-select__wrapper) { border-radius: 7px; box-shadow: 0 0 0 1px #e2e8f0 inset; }
.preset-pills { display: flex; gap: 6px; flex-wrap: wrap; margin: 2px 0 6px; }
.preset-pill { padding: 4px 9px; font-size: 11px; border: 1px solid #e2e8f0; border-radius: 6px; background: #f8fafc; color: #64748b; cursor: pointer; transition: all .14s; }
.preset-pill:hover { border-color: #93c5fd; color: #2563eb; }
.preset-pill.active { border-color: #93c5fd; background: #eff6ff; color: #2563eb; font-weight: 600; }
.geometry { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 8px; }
.geometry :deep(.el-input-number) { width: 100%; }
.stage-column { min-width: 0; min-height: 0; display: flex; flex-direction: column; }
.screen-stage { flex: 1; min-height: 0; overflow: auto; display: grid; place-items: safe center; background: #eef3f9; position: relative; }
.screen-stage.projecting { position: fixed; inset: 0; z-index: 3000; background: #000; }
.exit-projection { position: absolute; top: 12px; right: 12px; }
.stage-surface { position: relative; flex: none; }
.stage-surface.rulers { margin: 24px 8px 8px 24px; }
.screen-canvas { position: absolute; inset: 0 auto auto 0; transform-origin: top left; color: var(--screen-text); overflow: hidden; border-radius: 2px; box-shadow: 0 10px 30px rgba(15, 23, 42, .16); }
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
.screen-image { width: 100%; height: 100%; overflow: hidden; display: flex; align-items: center; justify-content: center; }
.screen-image img { width: 100%; height: 100%; display: block; }
.image-placeholder { width: 100%; height: 100%; display: grid; place-items: center; border: 1px dashed rgba(148, 163, 184, .45); color: var(--bi-sub-text, #94a3b8); font-size: 12px; padding: 8px; text-align: center; }
.screen-clock { width: 100%; height: 100%; display: flex; align-items: center; padding: 0 8px; white-space: nowrap; overflow: hidden; font-variant-numeric: tabular-nums; }
.screen-filter { width: 100%; height: 100%; display: flex; align-items: center; padding: 2px 6px; }
.screen-item.screen-border:not(.editing-item) { pointer-events: none; }
.screen-item.line { background: linear-gradient(var(--screen-accent), var(--screen-accent)) center / 100% 2px no-repeat; }
.resize-grip { position: absolute; bottom: 0; right: 0; border: 0; padding: 0; width: 22px; height: 22px; background: var(--screen-accent); cursor: nwse-resize; pointer-events: auto !important; }
.ruler { position: absolute; overflow: hidden; background: #f8fafc; color: #64748b; font: 10px system-ui; cursor: crosshair; }
.ruler span { position: absolute; pointer-events: none; padding: 2px; }
.ruler-x { bottom: 100%; left: 0; right: 0; height: 20px; border-bottom: 1px solid #e2e8f0; }
.ruler-x span { border-left: 1px solid #cbd5e1; }
.ruler-y { right: 100%; top: 0; bottom: 0; width: 20px; border-right: 1px solid #e2e8f0; }
.ruler-y span { border-top: 1px solid #cbd5e1; writing-mode: vertical-rl; }
.guide { position: absolute; pointer-events: none; background: #efb944; z-index: 999; }
.guide.x { top: 0; bottom: 0; width: 1px; }
.guide.y { left: 0; right: 0; height: 1px; }
.guide.snap { background: #49e4dc; }
.stage-bottom {
  height: 46px; flex: none; display: flex; align-items: center; justify-content: space-between;
  gap: 8px; padding: 0 16px; background: #fff; border-top: 1px solid #e8edf5;
}
.page-tabs { display: flex; align-items: center; gap: 8px; overflow: auto; }
.page-tabs :deep(.el-button) { border-radius: 7px; }
.zoom-bar { display: flex; align-items: center; gap: 6px; flex: none; }
.zoom-bar :deep(.el-button), .zoom-bar :deep(.el-select__wrapper) { border-radius: 7px; }
.zoom-select { width: 132px; }
.fullscreen-pages { display: flex; gap: 6px; position: absolute; bottom: 12px; }
.exit-projection, .fullscreen-pages button { color: white; background: #202d40; border: 1px solid #8497aa; padding: 5px 10px; cursor: pointer; }
.fullscreen-pages button[aria-pressed=true] { background: #225d79; }
@media (max-width: 1120px) {
  .screen-body.editing { grid-template-columns: 204px minmax(0, 1fr) 256px; }
}
@media (max-width: 760px) {
  .screen-toolbar { height: auto; padding: 8px 10px; flex-wrap: wrap; }
  .screen-body.editing { display: flex; flex-direction: column; overflow: auto; }
  .stage-column { min-height: 320px; }
  .dock { flex: none; max-height: 260px; }
}
</style>
