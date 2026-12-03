<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import BiChartDesigner from './BiChartDesigner.vue'
import BiChartRenderer from './BiChartRenderer.vue'
import { biScreenApi } from './bi-screen-api.js'
import { createPage, createScreenItem, newId, screenComponents, screenThemes, snapPosition } from './bi-screen-model.js'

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
const dirty = ref(false)
const projecting = ref(false)
const stage = ref(null)
const stageSize = ref({ width: 0, height: 0 })
const pageId = ref(null)
const itemId = ref(null)
const chartDialog = ref(false)
const refreshKey = ref(0)
const chartItemId = ref(null)
const snapping = ref(true)
const zoom = ref(null)
const guides = ref({})
let observer
let gesture

const editing = computed(() => props.mode === 'edit')
const config = computed(() => screen.value?.config)
const page = computed(() => screen.value?.pages.find(entry => entry.id === pageId.value))
const item = computed(() => page.value?.items.find(entry => entry.id === itemId.value))
const guideLines = computed(() => page.value?.guides || { x: [], y: [] })
const theme = computed(() => screenThemes[config.value?.theme] || screenThemes.ocean)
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
  '--screen-bg': theme.value.background, '--screen-text': theme.value.foreground, '--screen-accent': theme.value.accent,
}))

onMounted(async () => {
  try {
    if (editing.value || props.published) {
      screen.value = await (editing.value ? biScreenApi.get(props.screenId) : biScreenApi.getPublished(props.screenId))
      pageId.value = screen.value.pages[0].id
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

function selectPage(id) {
  pageId.value = id
  itemId.value = null
}

async function removePage() {
  const target = page.value
  try {
    await ElMessageBox.confirm(`删除“${target.name}”及其全部组件？保存后生效。`, '删除页面', { type: 'warning' })
  } catch { return }
  screen.value.pages = screen.value.pages.filter(entry => entry.id !== target.id)
  selectPage(screen.value.pages[0].id)
  dirty.value = true
}

function addPage() {
  const created = createPage(screen.value.pages.length + 1)
  screen.value.pages.push(created)
  selectPage(created.id)
  dirty.value = true
}

function addItem(type, chart) {
  const created = createScreenItem(type, config.value, chart)
  page.value.items.push(created)
  itemId.value = created.id
  dirty.value = true
}

function duplicateItem() {
  const copy = JSON.parse(JSON.stringify(item.value))
  copy.id = newId()
  copy.name = `${copy.name.slice(0, 124)}（副本）`
  copy.x = limit(copy.x + 20, config.value.width - copy.width)
  copy.y = limit(copy.y + 20, config.value.height - copy.height)
  copy.locked = false
  const index = page.value.items.indexOf(item.value)
  page.value.items.splice(index + 1, 0, copy)
  itemId.value = copy.id
  dirty.value = true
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
    dirty.value = false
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
    dirty.value = true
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
  itemId.value = null
  dirty.value = true
}

function moveLayer(direction) {
  const index = page.value.items.indexOf(item.value)
  const destination = index + direction
  if (destination < 0 || destination >= page.value.items.length) return
  const [target] = page.value.items.splice(index, 1)
  page.value.items.splice(destination, 0, target)
  dirty.value = true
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
    dirty.value = true
  }
}

function removeGuide(axis, value) {
  page.value.guides[axis] = guideLines.value[axis].filter(position => position !== value)
  dirty.value = true
}

function pointerStart(event, target, resize = false) {
  if (!editing.value || event.button !== 0) return
  itemId.value = target.id
  if (target.locked) return
  event.preventDefault()
  event.currentTarget.setPointerCapture(event.pointerId)
  gesture = {
    id: event.pointerId, target, resize, clientX: event.clientX, clientY: event.clientY,
    x: target.x, y: target.y, width: target.width, height: target.height,
  }
}

function pointerMove(event) {
  if (gesture?.id !== event.pointerId) return
  const { target, resize, x, y, width, height } = gesture
  const dx = (event.clientX - gesture.clientX) / scale.value
  const dy = (event.clientY - gesture.clientY) / scale.value
  if (resize) {
    target.width = Math.max(1, limit(width + dx, config.value.width - x))
    target.height = Math.max(1, limit(height + dy, config.value.height - y))
  } else {
    const peers = page.value.items.filter(entry => entry.id !== target.id && !entry.hidden)
    const move = (axis, value, length, extent) => {
      const max = Math.max(0, extent - target[length])
      const bounded = limit(value, max)
      if (!snapping.value || event.altKey) return bounded
      const candidates = [0, extent / 2, extent, ...guideLines.value[axis]]
      for (const peer of peers) candidates.push(peer[axis], peer[axis] + peer[length] / 2, peer[axis] + peer[length])
      const result = snapPosition(bounded, target[length], candidates, 6 / scale.value)
      if (result.value >= 0 && result.value <= max) {
        guides.value[axis] = result.guide
        return Math.round(result.value)
      }
      return bounded
    }
    guides.value = {}
    target.x = move('x', x + dx, 'width', config.value.width)
    target.y = move('y', y + dy, 'height', config.value.height)
  }
  dirty.value = true
}

function pointerEnd(event) {
  if (gesture?.id !== event.pointerId) return
  gesture = null
  guides.value = {}
}

async function save() {
  if (saving.value) return
  saving.value = true
  try {
    const { name, description, parentId, config, pages } = screen.value
    await biScreenApi.update(props.screenId, { name, description, parentId, config, pages })
    dirty.value = false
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
  if (!dirty.value) return true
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
  <div class="screen-workspace" v-loading="loading">
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <div v-else-if="!loading && !screen" class="draft-placeholder">
      <el-empty description="大屏尚未发布">
        <el-button v-if="canEdit" type="primary" @click="emit('edit')">编辑草稿</el-button>
      </el-empty>
    </div>
    <template v-if="screen">
      <header class="screen-toolbar">
        <strong>{{ screen.name }}</strong>
        <div class="toolbar-actions">
          <template v-if="editing">
            <el-button v-if="published" :disabled="saving" @click="restorePublished">恢复已发布版本</el-button>
            <el-button @click="close" :disabled="saving">退出编辑</el-button>
            <el-button type="primary" :loading="saving" @click="save">保存草稿</el-button>
          </template>
          <template v-else>
            <el-button @click="refreshKey++">刷新数据</el-button>
            <el-button v-if="canEdit" @click="emit('edit')">编辑草稿</el-button>
            <el-button v-if="screen.status === 'PUBLISHED'" type="primary" @click="fullscreen">全屏投屏</el-button>
          </template>
        </div>
      </header>
      <div class="screen-body" :class="{ editing }" :inert="saving">
        <aside v-if="editing" class="screen-panel" aria-label="图层和组件">
          <div class="panel-title">添加组件</div>
          <div class="add-components">
            <el-button v-for="(label, type) in screenComponents" :key="type" size="small"
              @click="type === 'chart' ? openChart() : addItem(type)">{{ label }}</el-button>
          </div>
          <div class="panel-title">图层</div>
          <div v-for="layer in [...page.items].reverse()" :key="layer.id" class="layer-row">
            <button type="button" class="layer-name" :aria-pressed="itemId === layer.id"
              @click="itemId = layer.id">{{ layer.name }}</button>
            <el-checkbox v-model="layer.hidden" @change="dirty = true">隐藏</el-checkbox>
          </div>
          <div v-if="item" class="layer-actions">
            <el-button size="small" @click="duplicateItem">复制</el-button>
            <el-button size="small" @click="moveLayer(1)">上移</el-button>
            <el-button size="small" @click="moveLayer(-1)">下移</el-button>
            <el-checkbox v-model="item.locked" @change="dirty = true">锁定</el-checkbox>
          </div>
        </aside>

        <div class="stage-column">
          <div v-if="editing" class="stage-tools">
            <el-select v-model="zoom" :value-on-clear="null" size="small" aria-label="画布缩放">
              <el-option label="适应画布" :value="null" />
              <el-option v-for="factor in [0.25, 0.5, 0.75, 1]" :key="factor" :label="`${factor * 100}%`" :value="factor" />
            </el-select>
            <el-checkbox v-model="snapping">吸附</el-checkbox>
            <span>点击标尺添加参考线</span>
          </div>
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
              <div class="screen-canvas" :style="canvasStyle" @pointerdown.self="itemId = null">
                <div v-for="layer in page.items.filter(entry => !entry.hidden)" :key="layer.id" class="screen-item"
                  :class="[{ selected: editing && layer.id === itemId, draggable: editing && !layer.locked }, layer.type]"
                  :style="{ left: `${layer.x}px`, top: `${layer.y}px`, width: `${layer.width}px`, height: `${layer.height}px` }"
                  @pointerdown="pointerStart($event, layer)" @pointermove="pointerMove"
                  @pointerup="pointerEnd" @pointercancel="pointerEnd" @lostpointercapture="pointerEnd">
                  <div v-if="layer.type === 'text'" class="screen-text" :style="{ fontSize: `${layer.fontSize}px` }">{{ layer.text }}</div>
                  <BiChartRenderer v-else-if="layer.type === 'chart'" :chart="layer.chart" :theme="theme.chart"
                    :interactive="!editing" :refresh-key="refreshKey" :query-data="biScreenApi.queryChartData" />
                  <button v-if="editing && layer.id === itemId && !layer.locked" type="button" class="resize-grip"
                    aria-label="拖动调整大小" @pointerdown.stop="pointerStart($event, layer, true)" />
                </div>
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
          <div class="page-tabs" aria-label="大屏页面">
            <el-button v-for="entry in screen.pages" :key="entry.id" size="small"
              :type="entry.id === pageId ? 'primary' : 'default'" @click="selectPage(entry.id)">{{ entry.name }}</el-button>
            <el-button v-if="editing" size="small" @click="addPage">新增页面</el-button>
          </div>
        </div>

        <aside v-if="editing" class="screen-panel properties" aria-label="属性">
          <el-form label-position="top" size="small" @change="dirty = true">
            <div class="panel-title">大屏设置</div>
            <el-form-item label="大屏名称"><el-input v-model="screen.name" maxlength="128" @input="dirty = true" /></el-form-item>
            <div class="geometry">
              <el-form-item label="画布宽度"><el-input-number v-model="config.width" :min="320" :max="7680" :precision="0" :controls="false" @change="dirty = true" /></el-form-item>
              <el-form-item label="画布高度"><el-input-number v-model="config.height" :min="320" :max="7680" :precision="0" :controls="false" @change="dirty = true" /></el-form-item>
            </div>
            <el-form-item label="主题">
              <el-select v-model="config.theme" @change="dirty = true">
                <el-option v-for="(value, key) in screenThemes" :key="key" :label="value.label" :value="key" />
              </el-select>
            </el-form-item>
            <el-form-item label="页面名称"><el-input v-model="page.name" maxlength="128" @input="dirty = true" /></el-form-item>
            <el-button v-if="screen.pages.length > 1" size="small" @click="removePage">删除页面</el-button>
            <template v-if="guideLines.x.length || guideLines.y.length">
              <div class="panel-title">参考线</div>
              <div class="guide-list">
                <template v-for="axis in ['x', 'y']" :key="axis">
                  <el-tag v-for="position in guideLines[axis]" :key="position" closable @close="removeGuide(axis, position)">
                    {{ axis.toUpperCase() }} {{ position }}
                  </el-tag>
                </template>
              </div>
            </template>
            <template v-if="item">
              <div class="panel-title">组件属性</div>
              <el-form-item label="图层名称"><el-input v-model="item.name" maxlength="128" :disabled="item.locked" @input="dirty = true" /></el-form-item>
              <div class="geometry">
                <el-form-item v-for="(label, key) in { x: 'X', y: 'Y', width: '宽度', height: '高度' }" :key="key" :label="label">
                  <el-input-number v-model="item[key]" :min="['x', 'y'].includes(key) ? 0 : 1"
                    :max="7680" :precision="0" :controls="false" :disabled="item.locked" @change="dirty = true" />
                </el-form-item>
              </div>
              <template v-if="item.type === 'text'">
                <el-form-item label="显示文本"><el-input v-model="item.text" type="textarea" :disabled="item.locked" @input="dirty = true" /></el-form-item>
                <el-form-item label="字号"><el-input-number v-model="item.fontSize" :min="8" :max="240" :disabled="item.locked" @change="dirty = true" /></el-form-item>
              </template>
              <el-button v-if="item.type === 'chart'" size="small" :disabled="item.locked" @click="openChart(item)">配置图表</el-button>
              <el-button size="small" type="danger" plain :disabled="item.locked" @click="removeItem">删除组件</el-button>
            </template>
          </el-form>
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
.screen-workspace { height: 100%; display: flex; flex-direction: column; min-height: 0; }
.draft-placeholder { flex: 1; display: grid; place-items: center; }
.screen-toolbar, .stage-tools, .page-tabs { display: flex; align-items: center; gap: 8px; padding: 8px 12px; background: var(--el-bg-color); }
.screen-toolbar { justify-content: space-between; border-bottom: 1px solid var(--el-border-color-lighter); }
.toolbar-actions { display: flex; flex-wrap: wrap; }
.screen-body { min-height: 0; flex: 1; display: grid; grid-template-columns: minmax(0, 1fr); }
.screen-body.editing { grid-template-columns: 165px minmax(0, 1fr) 210px; }
.screen-panel { min-height: 0; overflow: auto; padding: 12px; background: var(--el-bg-color); }
.screen-panel:first-child { border-right: 1px solid var(--el-border-color-lighter); }
.properties { border-left: 1px solid var(--el-border-color-lighter); }
.panel-title { font-size: 13px; font-weight: 650; margin: 12px 0 8px; }
.panel-title:first-child { margin-top: 0; }
.add-components, .layer-actions, .guide-list { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
.screen-body :deep(.el-button + .el-button) { margin-left: 0; }
.layer-row { display: flex; align-items: center; gap: 6px; }
.layer-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; text-align: left; background: transparent; color: inherit; border: 0; border-radius: 3px; padding: 6px; cursor: pointer; }
.layer-name[aria-pressed=true] { background: var(--el-color-primary-light-9); color: var(--el-color-primary); }
.geometry { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 8px; }
.geometry :deep(.el-input-number) { width: 100%; }
.stage-column { min-width: 0; min-height: 0; display: flex; flex-direction: column; }
.stage-tools { flex-wrap: wrap; color: var(--el-text-color-secondary); font-size: 12px; }
.stage-tools .el-select { width: 114px; }
.screen-stage { flex: 1; min-height: 0; overflow: auto; display: grid; place-items: safe center; background: #243345; position: relative; }
.screen-stage.projecting { position: fixed; inset: 0; z-index: 3000; background: #000; }
.exit-projection { position: absolute; top: 12px; right: 12px; }
.stage-surface { position: relative; flex: none; }
.stage-surface.rulers { margin: 24px 6px 6px 24px; }
.screen-canvas { position: absolute; inset: 0 auto auto 0; transform-origin: top left; background: var(--screen-bg); color: var(--screen-text); overflow: hidden; }
.screen-item { position: absolute; box-sizing: border-box; }
.screen-item.draggable { touch-action: none; cursor: move; }
.screen-item.draggable > :deep(*) { pointer-events: none; }
.screen-item.selected { outline: 2px solid var(--screen-accent); }
.screen-text { white-space: pre-wrap; overflow-wrap: anywhere; overflow: hidden; height: 100%; }
.screen-item.frame { border: 2px solid var(--screen-accent); box-shadow: inset 0 0 20px color-mix(in srgb, var(--screen-accent) 28%, transparent); }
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
.page-tabs { overflow: auto; }
.fullscreen-pages { display: flex; gap: 6px; position: absolute; bottom: 12px; }
.exit-projection, .fullscreen-pages button { color: white; background: #202d40; border: 1px solid #8497aa; padding: 5px 10px; cursor: pointer; }
.fullscreen-pages button[aria-pressed=true] { background: #225d79; }
@media (max-width: 1240px) {
  .screen-body.editing { grid-template-columns: minmax(0, 1fr) 190px; grid-template-rows: auto minmax(0, 1fr); }
  .screen-panel:first-child { grid-column: 1 / -1; max-height: 105px; border-bottom: 1px solid var(--el-border-color-lighter); }
}
@media (max-width: 760px) {
  .screen-body.editing { display: flex; flex-direction: column; overflow: auto; }
  .stage-column { min-height: 300px; }
  .screen-panel { flex: none; }
  .screen-panel.properties { max-height: 245px; }
}
</style>
