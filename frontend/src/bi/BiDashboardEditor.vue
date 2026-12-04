<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { GridLayout } from 'grid-layout-plus'
import BiChartRenderer from './BiChartRenderer.vue'
import BiChartDesigner from './BiChartDesigner.vue'
import BiFilterWidget from './BiFilterWidget.vue'
import { biDashboardApi } from './bi-dashboard-api.js'
import { biDatasetApi } from './bi-dataset-api.js'
import { DEFAULT_CANVAS_STYLE, mergeChartFilters } from './bi-chart-model.js'
import BiFrame, { FRAMES } from './BiFrame.vue'
import BiThemePicker from './BiThemePicker.vue'
import { normalizeThemeId, resolveTheme, themeToCssVars } from './bi-theme.js'
import { BACKGROUND_PRESETS, PATTERNS, buildBackgroundStyle, validateImageSource } from './bi-background.js'

const props = defineProps({
  dashboardId: { type: Number, default: 0 },
  mode: { type: String, default: 'view' },
  publicDashboard: { type: Object, default: null },
  queryData: { type: Function, default: null },
  queryFieldValues: { type: Function, default: null },
  hideToolbar: Boolean,
})
const emit = defineEmits(['close', 'saved', 'edit', 'changed'])

const editing = computed(() => props.mode === 'edit')
const effectiveQueryData = computed(() => props.queryData || biDashboardApi.queryChartData)
const effectiveQueryFieldValues = computed(() => props.queryFieldValues || biDashboardApi.queryFieldValues)
const root = ref(null)
const canvasEl = ref(null)
const loading = ref(false)
const saving = ref(false)
const detail = ref(null)
const layout = ref([])
const charts = reactive({})
const removedChartIds = ref([])
const canvasStyle = reactive({ ...DEFAULT_CANVAS_STYLE, themeId: 'business-white', frameId: 'plain', background: { mode: 'theme' }, linkages: [] })
const activeTheme = computed(() => resolveTheme(canvasStyle.themeId))
const themeVars = computed(() => themeToCssVars(activeTheme.value))
const canvasBackground = computed(() => buildBackgroundStyle(canvasStyle.background, activeTheme.value))
const filterValues = reactive({})
const linkageState = ref([])
const refreshKey = ref(0)
const isFullscreen = ref(false)
let newCounter = 0

const designerVisible = ref(false)
const designerModel = ref({})
const filterDialog = reactive({ visible: false, form: {}, fields: [] })
const textDialog = reactive({ visible: false, key: null, text: '' })
const linkageDialog = ref(false)
const styleDrawer = ref(false)
const dirty = ref(false)

function onBackgroundImage() {
  const src = canvasStyle.background.image
  if (src && !validateImageSource(src).ok) {
    ElMessage.warning(validateImageSource(src).error)
    canvasStyle.background.image = ''
  }
  dirty.value = true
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
    canvasStyle.background.image = result
    dirty.value = true
  }
  reader.readAsDataURL(raw)
}

function frameOf(item) {
  if (item.type === 'chart') return charts[item.chartKey]?.styleConfig?.frameId || canvasStyle.frameId
  return canvasStyle.frameId
}

const chartList = computed(() => Object.values(charts))
const filterWidgets = computed(() => layout.value.filter(i => i.type === 'filter').map(i => ({
  ...i.widget,
  ...(filterValues[i.i] || {}),
  field: i.widget.field,
  targetChartIds: i.widget.targetChartIds,
})))
const datasetOptions = ref([])

function chartFor(item) {
  const c = charts[item.chartKey]
  if (!c) return null
  const hideTitle = frameOf(item) === 'titlebar'
  return { ...c, id: c.key, styleConfig: hideTitle ? { ...c.styleConfig, showTitle: false } : c.styleConfig }
}

function extraFiltersFor(item) {
  return mergeChartFilters(filterWidgets.value, item.chartKey, linkageState.value)
}

function applyLoadedDetail(d) {
  detail.value = d
  Object.keys(charts).forEach(k => delete charts[k])
  ;(d.charts || []).forEach(c => {
    charts[String(c.id)] = { key: String(c.id), id: c.id, name: c.name, datasetId: c.datasetId, chartType: c.chartType, queryConfig: c.queryConfig, styleConfig: c.styleConfig }
  })
  const style = d.canvasStyle || {}
  Object.assign(canvasStyle, DEFAULT_CANVAS_STYLE, style, {
    themeId: normalizeThemeId(style.themeId ?? style.theme),
    frameId: style.frameId || 'plain',
    background: style.background && typeof style.background === 'object' ? style.background : { mode: 'theme' },
    linkages: Array.isArray(style.linkages) ? style.linkages : [],
  })
  const raw = Array.isArray(d.layout) ? d.layout : []
  layout.value = raw.map((it, idx) => ({
    x: it.x ?? 0, y: it.y ?? 0, w: it.w ?? 6, h: it.h ?? 6,
    i: it.i || `w${idx}`,
    type: it.type || 'chart',
    chartKey: it.chartId != null ? String(it.chartId) : null,
    widget: it.widget || null,
    text: it.text || '',
  })).filter(it => it.type !== 'chart' || charts[it.chartKey])
  dirty.value = false
}

async function load() {
  if (props.publicDashboard) {
    applyLoadedDetail(props.publicDashboard)
    return
  }
  loading.value = true
  try {
    const d = await biDashboardApi.get(props.dashboardId)
    applyLoadedDetail(d)
  } catch (error) {
    ElMessage.error(error?.message || '加载仪表板失败')
  } finally {
    loading.value = false
  }
}

function nextY() {
  return layout.value.reduce((m, it) => Math.max(m, it.y + it.h), 0)
}

function uid() {
  newCounter++
  return `w${Date.now().toString(36)}${newCounter}`
}

let editingKey = null
function openDesigner(chart) {
  editingKey = chart ? chart.key : null
  designerModel.value = chart ? { ...chart } : {}
  designerVisible.value = true
}

function onDesignerConfirm(model) {
  if (editingKey && charts[editingKey]) {
    Object.assign(charts[editingKey], { ...model, id: charts[editingKey].id, key: editingKey })
  } else {
    newCounter++
    const key = `n${newCounter}`
    charts[key] = { ...model, key, id: null }
    layout.value.push({ i: uid(), x: 0, y: nextY(), w: 6, h: 8, type: 'chart', chartKey: key, widget: null, text: '' })
  }
  designerVisible.value = false
  dirty.value = true
  refreshKey.value++
}

function editChart(item) {
  const c = charts[item.chartKey]
  if (c) openDesigner({ ...c })
}

async function confirmRemove(item) {
  const label = item.type === 'chart' ? charts[item.chartKey]?.name : item.type === 'filter' ? item.widget.label : '文本组件'
  try {
    await ElMessageBox.confirm(`确定从仪表板移除“${label}”吗？保存后生效，图表配置将一并删除。`, `删除${item.type === 'chart' ? '图表' : '组件'}`, {
      type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
    })
  } catch { return }
  layout.value = layout.value.filter(i => i.i !== item.i)
  if (item.type === 'chart') {
    const c = charts[item.chartKey]
    if (c?.id != null) removedChartIds.value.push(c.id)
    delete charts[item.chartKey]
    canvasStyle.linkages = canvasStyle.linkages.filter(l => l.sourceChartId !== item.chartKey)
      .map(l => ({ ...l, targetChartIds: l.targetChartIds.filter(t => t !== item.chartKey) }))
  }
  delete filterValues[item.i]
  dirty.value = true
}

async function openFilterDialog() {
  filterDialog.form = { label: '', datasetId: null, field: '', kind: 'select', targetChartIds: [] }
  filterDialog.fields = []
  const ids = [...new Set(chartList.value.map(c => c.datasetId))]
  const rows = await biDatasetApi.tree().catch(() => [])
  datasetOptions.value = (rows || []).filter(n => n.nodeType === 'DATASET' && ids.includes(n.datasetId))
  filterDialog.visible = true
}

async function onFilterDatasetChange() {
  const f = filterDialog.form
  f.field = ''
  f.targetChartIds = chartList.value.filter(c => c.datasetId === f.datasetId).map(c => c.key)
  const d = await biDatasetApi.get(f.datasetId).catch(() => null)
  filterDialog.fields = (d?.fields || []).filter(x => x.checked).map(x => (x.displayName || x.originName || '').trim())
}

function confirmFilter() {
  const f = filterDialog.form
  if (!f.datasetId || !f.field) return ElMessage.warning('请选择数据集和字段')
  if (!f.targetChartIds.length) return ElMessage.warning('请至少选择一个作用图表')
  layout.value.push({
    i: uid(), x: 0, y: nextY(), w: 4, h: 3, type: 'filter', chartKey: null, text: '',
    widget: { label: f.label || f.field, field: f.field, datasetId: f.datasetId, kind: f.kind, targetChartIds: [...f.targetChartIds] },
  })
  filterDialog.visible = false
  dirty.value = true
}

function openText(item) {
  textDialog.key = item ? item.i : null
  textDialog.text = item ? item.text : ''
  textDialog.visible = true
}

function confirmText() {
  if (!textDialog.text.trim()) return ElMessage.warning('请输入文本内容')
  if (textDialog.key) {
    const it = layout.value.find(i => i.i === textDialog.key)
    if (it) it.text = textDialog.text
  } else {
    layout.value.push({ i: uid(), x: 0, y: nextY(), w: 12, h: 3, type: 'text', chartKey: null, widget: null, text: textDialog.text })
  }
  textDialog.visible = false
  dirty.value = true
}

function linkageFor(key) {
  return canvasStyle.linkages.find(l => l.sourceChartId === key)
}

function setLinkageTargets(key, targets) {
  const existing = linkageFor(key)
  if (existing) existing.targetChartIds = targets
  else canvasStyle.linkages.push({ sourceChartId: key, targetChartIds: targets })
  canvasStyle.linkages = canvasStyle.linkages.filter(l => l.targetChartIds.length)
  dirty.value = true
}

function onChartSelect({ chartId, field, value }) {
  const link = linkageFor(chartId)
  if (!link || !link.targetChartIds.length) return
  const same = linkageState.value.find(e => e.sourceChartId === chartId && e.field === field && e.values[0] === value)
  linkageState.value = linkageState.value.filter(e => e.sourceChartId !== chartId)
  if (!same) linkageState.value.push({ sourceChartId: chartId, targetChartIds: [...link.targetChartIds], field, operator: 'EQ', values: [value] })
}

function onJump({ url, newWindow }) {
  if (!/^https?:\/\//i.test(url)) return ElMessage.warning('仅支持 http/https 跳转链接')
  if (newWindow) window.open(url, '_blank', 'noopener')
  else window.location.href = url
}

async function save() {
  saving.value = true
  try {
    const keyMap = {}
    for (const c of chartList.value) {
      const body = { dashboardId: props.dashboardId, datasetId: c.datasetId, name: c.name, chartType: c.chartType, queryConfig: c.queryConfig, styleConfig: c.styleConfig }
      if (c.id != null) {
        await biDashboardApi.updateChart(c.id, body)
        keyMap[c.key] = c.id
      } else {
        const created = await biDashboardApi.createChart(body)
        keyMap[c.key] = created.id
      }
    }
    for (const id of removedChartIds.value) await biDashboardApi.deleteChart(id).catch(() => null)
    const mapIds = ids => ids.map(k => keyMap[k] ?? k)
    const payload = {
      parentId: detail.value.parentId,
      name: detail.value.name,
      description: detail.value.description,
      canvasStyle: {
        themeId: canvasStyle.themeId, theme: resolveTheme(canvasStyle.themeId).chartDark ? 'dark' : 'light', frameId: canvasStyle.frameId, background: canvasStyle.background,
        linkages: canvasStyle.linkages.map(l => ({ sourceChartId: keyMap[l.sourceChartId] ?? l.sourceChartId, targetChartIds: mapIds(l.targetChartIds) })),
      },
      layout: layout.value.map(it => ({
        i: it.i, x: it.x, y: it.y, w: it.w, h: it.h, type: it.type,
        chartId: it.chartKey ? keyMap[it.chartKey] : null,
        widget: it.widget ? { ...it.widget, targetChartIds: mapIds(it.widget.targetChartIds || []) } : null,
        text: it.text,
      })),
    }
    await biDashboardApi.update(props.dashboardId, payload)
    removedChartIds.value = []
    ElMessage.success('保存成功')
    dirty.value = false
    emit('saved')
    await load()
  } catch (error) {
    ElMessage.error(error?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function close() {
  if (editing.value && dirty.value) {
    try {
      await ElMessageBox.confirm('有未保存的修改，退出后将丢失。', '放弃修改', { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' })
    } catch { return }
  }
  emit('close')
}

function toggleFullscreen() {
  if (document.fullscreenElement) document.exitFullscreen()
  else root.value?.requestFullscreen?.()
}
function onFsChange() { isFullscreen.value = Boolean(document.fullscreenElement) }

function clearLinkage() { linkageState.value = [] }
function onLayoutUpdated() { if (editing.value) dirty.value = true }

onMounted(() => {
  document.addEventListener('fullscreenchange', onFsChange)
  load()
})
onBeforeUnmount(() => document.removeEventListener('fullscreenchange', onFsChange))
function getExportElement() {
  return canvasEl.value
}

function getExportSnapshot() {
  if (!detail.value) return null
  return {
    name: detail.value.name,
    layout: layout.value,
    charts,
    filterWidgets: filterWidgets.value,
    linkageState: linkageState.value,
  }
}

defineExpose({ load, getExportElement, getExportSnapshot, refresh: () => { refreshKey.value++ }, toggleFullscreen })
</script>

<template>
  <div ref="root" class="dash-root" :class="`theme-${activeTheme.chartDark ? 'dark' : 'light'}`" :style="themeVars" v-loading="loading">
    <div v-if="!hideToolbar" class="dash-toolbar">
      <div class="tb-left">
        <el-button @click="close">{{ editing ? '退出编辑' : '返回' }}</el-button>
        <strong class="dash-name">{{ detail?.name }}</strong>
        <el-tag v-if="detail" size="small" :type="detail.status === 'PUBLISHED' ? 'success' : 'info'">{{ detail.status === 'PUBLISHED' ? '已发布' : '草稿' }}</el-tag>
      </div>
      <div class="tb-right">
        <template v-if="editing">
          <el-button @click="openDesigner(null)">添加图表</el-button>
          <el-button @click="openFilterDialog" :disabled="!chartList.length">添加过滤组件</el-button>
          <el-button @click="openText(null)">添加文本</el-button>
          <el-button @click="linkageDialog = true" :disabled="chartList.length < 2">联动设置</el-button>
          <el-button @click="styleDrawer = true">主题背景</el-button>
          <el-button type="primary" :loading="saving" @click="save">保存</el-button>
        </template>
        <template v-else>
          <el-button v-if="linkageState.length" @click="clearLinkage">清除联动</el-button>
          <el-button @click="refreshKey++">刷新</el-button>
          <el-button @click="toggleFullscreen">{{ isFullscreen ? '退出全屏' : '全屏' }}</el-button>
          <el-button type="primary" @click="emit('edit')">编辑</el-button>
        </template>
      </div>
    </div>

    <div ref="canvasEl" class="dash-canvas" :style="canvasBackground">
      <el-empty v-if="!layout.length && !loading" description="仪表板为空，点击“添加图表”开始设计" />
      <GridLayout v-model:layout="layout" :col-num="12" :row-height="canvasStyle.rowHeight || 36"
        :margin="[12, 12]" :is-draggable="editing" :is-resizable="editing" vertical-compact use-css-transforms
        @layout-updated="onLayoutUpdated">
        <template #item="{ item }">
          <BiFrame class="widget" :class="{ editing }" :frame-id="frameOf(item)" :title="item.type === 'chart' ? charts[item.chartKey]?.name : ''" :show-title="true">
            <div v-if="editing" class="widget-ops">
              <el-button v-if="item.type === 'chart'" link type="primary" size="small" @click="editChart(item)">编辑</el-button>
              <el-button v-if="item.type === 'text'" link type="primary" size="small" @click="openText(item)">编辑</el-button>
              <el-button link type="danger" size="small" @click="confirmRemove(item)">删除</el-button>
            </div>
            <BiChartRenderer v-if="item.type === 'chart' && chartFor(item)" :chart="chartFor(item)"
              :query-data="effectiveQueryData" :extra-filters="extraFiltersFor(item)" :theme="activeTheme" :refresh-key="refreshKey"
              @select="onChartSelect" @jump="onJump" />
            <BiFilterWidget v-else-if="item.type === 'filter'" :config="{ ...item.widget, id: item.i }"
              :query-values="effectiveQueryFieldValues"
              :model-value="filterValues[item.i] || { operator: 'EQ', values: [] }"
              @update:model-value="filterValues[item.i] = $event" />
            <div v-else-if="item.type === 'text'" class="text-widget">{{ item.text }}</div>
          </BiFrame>
        </template>
      </GridLayout>
    </div>

    <el-dialog v-model="designerVisible" title="图表设计器" width="1280px" top="4vh" destroy-on-close :close-on-click-modal="false">
      <div class="designer-host"><BiChartDesigner :model-value="designerModel" @confirm="onDesignerConfirm" @cancel="designerVisible = false" /></div>
    </el-dialog>

    <el-dialog v-model="filterDialog.visible" title="添加过滤组件" width="520px">
      <el-form label-width="90px">
        <el-form-item label="数据集">
          <el-select v-model="filterDialog.form.datasetId" @change="onFilterDatasetChange">
            <el-option v-for="d in datasetOptions" :key="d.datasetId" :label="d.name" :value="d.datasetId" />
          </el-select>
        </el-form-item>
        <el-form-item label="字段"><el-select v-model="filterDialog.form.field" filterable><el-option v-for="f in filterDialog.fields" :key="f" :label="f" :value="f" /></el-select></el-form-item>
        <el-form-item label="控件类型">
          <el-select v-model="filterDialog.form.kind">
            <el-option label="文本模糊" value="text" /><el-option label="单选下拉" value="select" /><el-option label="多选下拉" value="multi" />
            <el-option label="数值区间" value="number" /><el-option label="日期区间" value="date" />
          </el-select>
        </el-form-item>
        <el-form-item label="显示名称"><el-input v-model="filterDialog.form.label" placeholder="默认使用字段名" /></el-form-item>
        <el-form-item label="作用图表">
          <el-select v-model="filterDialog.form.targetChartIds" multiple>
            <el-option v-for="c in chartList.filter(c => c.datasetId === filterDialog.form.datasetId)" :key="c.key" :label="c.name" :value="c.key" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="filterDialog.visible = false">取消</el-button><el-button type="primary" @click="confirmFilter">确定</el-button></template>
    </el-dialog>

    <el-dialog v-model="textDialog.visible" title="文本组件" width="460px">
      <el-input v-model="textDialog.text" type="textarea" :rows="4" maxlength="500" show-word-limit />
      <template #footer><el-button @click="textDialog.visible = false">取消</el-button><el-button type="primary" @click="confirmText">确定</el-button></template>
    </el-dialog>

    <el-dialog v-model="linkageDialog" title="联动设置" width="560px">
      <p class="hint">点击源图表的数据项时，下列目标图表会按同名字段过滤（源图表需配置钻取层级字段或维度）。</p>
      <el-form label-width="120px">
        <el-form-item v-for="c in chartList" :key="c.key" :label="c.name">
          <el-select :model-value="linkageFor(c.key)?.targetChartIds || []" multiple placeholder="联动目标图表"
            @update:model-value="setLinkageTargets(c.key, $event)">
            <el-option v-for="t in chartList.filter(t => t.key !== c.key)" :key="t.key" :label="t.name" :value="t.key" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer><el-button type="primary" @click="linkageDialog = false">完成</el-button></template>
    </el-dialog>

    <el-drawer v-model="styleDrawer" title="主题与背景" size="360px">
      <BiThemePicker v-model="canvasStyle.themeId" @change="dirty = true" />
      <el-form label-position="top" size="small" class="theme-form">
        <el-form-item label="默认组件外框">
          <el-select v-model="canvasStyle.frameId" @change="dirty = true">
            <el-option v-for="f in FRAMES" :key="f.id" :label="f.label" :value="f.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="画布背景">
          <el-select v-model="canvasStyle.background.mode" @change="dirty = true">
            <el-option v-for="m in BACKGROUND_PRESETS" :key="m.id" :label="m.label" :value="m.id" />
          </el-select>
        </el-form-item>
        <template v-if="['solid', 'linear', 'radial'].includes(canvasStyle.background.mode)">
          <el-form-item label="颜色"><el-color-picker v-model="canvasStyle.background.color" @change="dirty = true" />
            <el-color-picker v-if="canvasStyle.background.mode !== 'solid'" v-model="canvasStyle.background.color2" style="margin-left: 8px" @change="dirty = true" />
          </el-form-item>
        </template>
        <el-form-item v-if="canvasStyle.background.mode === 'image'" label="背景图地址（http/https，≤ 2 MB 本地图见下）">
          <el-input v-model="canvasStyle.background.image" placeholder="https://" @change="onBackgroundImage" />
          <el-upload :show-file-list="false" accept="image/png,image/jpeg,image/webp" :auto-upload="false" :on-change="uploadBackground">
            <el-button size="small" style="margin-top: 6px">上传图片</el-button>
          </el-upload>
        </el-form-item>
        <el-form-item label="纹理">
          <el-select v-model="canvasStyle.background.pattern" clearable placeholder="跟随主题" @change="dirty = true">
            <el-option v-for="p in PATTERNS" :key="p.id" :label="p.label" :value="p.id" />
          </el-select>
        </el-form-item>
      </el-form>
    </el-drawer>  </div>
</template>

<style scoped>
.dash-root { display: flex; flex-direction: column; height: 100%; min-height: 0; background: #fff; }
.dash-toolbar { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; min-height: 52px; padding: 8px 14px; flex: none; border-bottom: 1px solid #e8edf5; background: #fff; }
.dash-toolbar :deep(.el-button) { height: 32px; min-height: 32px; border-radius: 8px; padding: 0 12px; font-size: 12px; }
.tb-left, .tb-right { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.tb-right { margin-left: auto; }
.dash-canvas { flex: 1; min-height: 0; overflow: auto; padding: 4px; }
.widget { position: relative; width: 100%; height: 100%; }
.theme-form { margin-top: 16px; }
.widget.editing { cursor: move; outline: 1px dashed #93c5fd; }
.widget-ops { position: absolute; top: 2px; right: 6px; z-index: 5; background: rgba(255, 255, 255, .85); border-radius: 4px; }
.text-widget { padding: 10px 14px; white-space: pre-wrap; font-size: 14px; }
.designer-host { height: 74vh; }
.hint { color: #6b7280; font-size: 12px; margin: 0 0 12px; }
</style>
