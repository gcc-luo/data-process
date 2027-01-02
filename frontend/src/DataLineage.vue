<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import RefreshIcon from './RefreshIcon.vue'
import LineageRail from './components/lineage/LineageRail.vue'
import LineageCanvas from './components/lineage/LineageCanvas.vue'
import LineageDetail from './components/lineage/LineageDetail.vue'
import ImpactAnalysis from './components/lineage/ImpactAnalysis.vue'
import { getFieldLineage, getLineageGraph, getLineageObjects, getTaskLineage } from './lineage-api.js'

const objects = ref([])
const objectsLoading = ref(false)
const keyword = ref('')
const center = ref(null)
const level = ref('field')
const depth = ref('1')
const graph = ref(null)
const graphLoading = ref(false)
const graphError = ref('')
const denied = ref(false)
const selection = ref({ type: 'node' })
const fieldDetail = ref(null)
const taskDetail = ref(null)
const detailLoading = ref(false)
const detailError = ref('')

/**
 * 页面级两个工作视图：画布看形状、影响分析要全量。
 * 用 v-show 而不是 v-if：切回来时保留各自的滚动位置、条件与已加载结果。
 */
const activeView = ref('canvas')
/** 从画布带进影响分析的字段与维度（字段入口才带字段）。 */
const impactField = ref('')
const impactLevel = ref('table')

/** 请求序号：切换中心/视图/范围时旧响应必须丢弃，否则画布会闪回上一次的图。 */
let graphSeq = 0
let objectSeq = 0
let detailSeq = 0
let searchTimer = null

const centerName = computed(() => {
  const node = graph.value?.nodes?.find(item => item.id === graph.value.center)
  return node?.name || ''
})
const hasGraph = computed(() => Boolean(graph.value?.nodes?.length))

/**
 * 三栏在 1440 屏上画布只剩 660px，1180 屏上只剩 440px——三列根本铺不开。
 * 所以 900–1199 改为「画布占满 + 详情浮层抽屉」，完全退出三栏（spec §7 响应式）。
 */
const narrow = ref(false)
const detailVisible = ref(false)
const detailOpen = computed(() => narrow.value)
let mediaQuery = null

function syncNarrow(matches) {
  narrow.value = matches
  if (!matches) detailVisible.value = false
}

/** 抽屉里的选中变化要让它自动弹出，否则点了字段没有任何反馈。 */
function revealDetail() {
  if (narrow.value) detailVisible.value = true
}

/** 左侧清单：默认取第一个已接入血缘的对象作为中心，没有则取第一个对象。 */
function pickDefaultCenter(items) {
  if (!items.length) return null
  const linked = items.find(item => item.linked)
  return (linked || items[0]).objectId
}

async function loadObjects() {
  const seq = ++objectSeq
  objectsLoading.value = true
  try {
    const rows = await getLineageObjects({ keyword: keyword.value.trim(), limit: 300 })
    if (seq !== objectSeq) return
    objects.value = rows || []
    // 搜索只筛左侧清单，不动画布：把当前中心搜掉时清空画布会让人以为血缘丢了，
    // 清空搜索后又因为 center 没变而不重新拉图，画布会一直是空的。
    if (center.value == null) {
      const next = pickDefaultCenter(objects.value)
      if (next != null) center.value = next
      else graph.value = null
    }
  } catch (error) {
    if (seq === objectSeq) {
      if (/权限/.test(error.message)) denied.value = true
      else graphError.value = error.message
    }
  } finally {
    if (seq === objectSeq) objectsLoading.value = false
  }
}

async function loadGraph() {
  if (center.value == null) return
  const seq = ++graphSeq
  graphLoading.value = true
  graphError.value = ''
  try {
    const view = await getLineageGraph({ objectId: center.value, level: level.value, depth: depth.value })
    if (seq !== graphSeq) return
    graph.value = view
    if (selection.value.type === 'field') {
      const stillThere = view.nodes.some(node => node.objectId === selection.value.objectId)
      if (!stillThere) selection.value = { type: 'node' }
    }
  } catch (error) {
    if (seq !== graphSeq) return
    graph.value = null
    if (/权限/.test(error.message)) denied.value = true
    else graphError.value = error.message
  } finally {
    if (seq === graphSeq) graphLoading.value = false
  }
}

function scheduleSearch(value) {
  keyword.value = value
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = setTimeout(() => { void loadObjects() }, 200)
}

function pickObject(objectId) {
  if (objectId == null || objectId === center.value) return
  center.value = objectId
  selection.value = { type: 'node' }
  fieldDetail.value = null
  taskDetail.value = null
}

async function loadDetail() {
  const current = selection.value
  if (current.type === 'field') {
    const seq = ++detailSeq
    detailLoading.value = true
    detailError.value = ''
    try {
      const detail = await getFieldLineage(current.objectId, current.field, current.depth || '1')
      if (seq === detailSeq) fieldDetail.value = detail
    } catch (error) {
      if (seq === detailSeq) detailError.value = error.message
    } finally {
      if (seq === detailSeq) detailLoading.value = false
    }
    return
  }
  if (current.type === 'task') {
    const seq = ++detailSeq
    detailLoading.value = true
    detailError.value = ''
    try {
      const detail = await getTaskLineage(current.taskId)
      if (seq === detailSeq) taskDetail.value = detail
    } catch (error) {
      if (seq === detailSeq) detailError.value = error.message
    } finally {
      if (seq === detailSeq) detailLoading.value = false
    }
  }
}

function select(payload) {
  selection.value = payload
  if (payload?.type === 'node') {
    fieldDetail.value = null
    taskDetail.value = null
    return
  }
  revealDetail()
  if (payload?.type === 'field') void loadDetail()
  if (payload?.type === 'task') void loadDetail()
}

function refresh() {
  void loadObjects()
  void loadGraph()
  if (selection.value.type !== 'node') void loadDetail()
}

function centerOn(objectId) {
  pickObject(objectId)
}

function setLevel(next) {
  if (level.value === next) return
  level.value = next
  selection.value = { type: 'node' }
}

function setDepth(next) {
  if (depth.value === next) return
  depth.value = next
}

/** 字段详情的「直接/全部」与画布范围互不影响：详情自己按需再取一次。 */
function requestFieldDepth(nextDepth) {
  if (selection.value.type !== 'field') return
  selection.value = { ...selection.value, depth: nextDepth }
  void loadDetail()
}

/** 影响分析左侧条件区展示的分析对象：当前中心对象在清单里的那一行。 */
const centerObject = computed(() => objects.value.find(item => item.objectId === center.value) || null)

/** 画布 → 影响分析：带上对象与（可选的）字段，维度跟着走。 */
function openImpact({ field = '', level: nextLevel = null } = {}) {
  impactField.value = field || ''
  impactLevel.value = nextLevel === 'field' ? 'field' : 'table'
  if (nextLevel) level.value = impactLevel.value
  activeView.value = 'impact'
}

/** 影响分析 → 画布：把该行对象设为中心、范围收成 1 层，方便看清它的直接上下游。 */
function openInCanvas({ objectId, level: rowLevel }) {
  if (objectId == null) return
  center.value = objectId
  depth.value = '1'
  level.value = rowLevel === 'field' ? 'field' : 'table'
  selection.value = { type: 'node' }
  impactField.value = ''
  activeView.value = 'canvas'
}

/** 影响分析要换对象：回到画布视图让用户从左侧清单里挑（左栏只在画布视图可见）。 */
function changeImpactObject() {
  activeView.value = 'canvas'
}

/** 手动切 tab：不继承上一次带过来的字段，避免「字段级」被悄悄重置成别的字段。 */
function setView(next) {
  if (activeView.value === next) return
  if (next === 'impact') impactField.value = ''
  activeView.value = next
}

watch(center, () => { void loadGraph() })
watch([level, depth], () => { void loadGraph() })

onMounted(() => {
  void loadObjects()
  mediaQuery = window.matchMedia('(max-width: 1199px)')
  syncNarrow(mediaQuery.matches)
  mediaQuery.addEventListener('change', event => syncNarrow(event.matches))
})
onBeforeUnmount(() => {
  if (searchTimer) clearTimeout(searchTimer)
  if (mediaQuery) mediaQuery.removeEventListener('change', syncNarrow)
})
</script>

<template>
  <section class="lineage-page">
    <div v-if="denied" class="lineage-denied">
      <h2>没有查看数据血缘的权限</h2>
      <p>当前账号未被授予「查看数据血缘」权限，请联系管理员在角色权限中开通后再访问。</p>
    </div>

    <template v-else>
      <header class="lineage-head">
        <div class="lineage-heading">
          <div class="lineage-heading-title">
            <h2>数据血缘</h2>
            <span class="lineage-readonly">只读</span>
            <div class="lineage-views" role="tablist" aria-label="血缘工作视图">
              <button
                type="button"
                role="tab"
                class="lineage-view"
                :class="{ 'is-active': activeView === 'canvas' }"
                :aria-selected="activeView === 'canvas'"
                @click="setView('canvas')"
              >血缘画布</button>
              <button
                type="button"
                role="tab"
                class="lineage-view"
                :class="{ 'is-active': activeView === 'impact' }"
                :aria-selected="activeView === 'impact'"
                @click="setView('impact')"
              >影响分析</button>
            </div>
          </div>
          <p class="lineage-subtitle">
            血缘由已发布处理任务自动解析<template v-if="centerName"> · 当前中心：{{ centerName }}</template>
          </p>
        </div>
        <div v-if="activeView === 'canvas'" class="lineage-controls">
          <div class="lineage-control">
            <span class="lineage-control-label">视图</span>
            <el-radio-group :model-value="level" size="small" @update:model-value="setLevel">
              <el-radio-button value="table">表级</el-radio-button>
              <el-radio-button value="field">字段级</el-radio-button>
            </el-radio-group>
          </div>
          <div class="lineage-control">
            <span class="lineage-control-label">范围</span>
            <el-radio-group :model-value="depth" size="small" @update:model-value="setDepth">
              <el-radio-button value="1">上下游</el-radio-button>
              <el-radio-button value="2">两跳</el-radio-button>
              <el-radio-button value="all">全部</el-radio-button>
            </el-radio-group>
          </div>
          <el-button class="refresh-button" title="刷新血缘" aria-label="刷新血缘" @click="refresh"><RefreshIcon/></el-button>
        </div>
      </header>

      <div v-show="activeView === 'canvas'" class="lineage-body">
        <LineageRail
          :items="objects"
          :center="center"
          :keyword="keyword"
          :loading="objectsLoading"
          @pick="pickObject"
          @search="scheduleSearch"
        />

        <div class="lineage-main">
          <el-alert v-if="graphError" :title="graphError" type="error" show-icon :closable="false" class="lineage-alert">
            <template #default>
              <el-button link type="primary" @click="loadGraph">重试</el-button>
            </template>
          </el-alert>
          <div v-else-if="graphLoading && !hasGraph" class="lineage-skeleton" aria-busy="true">
            <span class="skeleton-line w40"></span>
            <span class="skeleton-block"></span>
            <span class="skeleton-line w60"></span>
          </div>
          <LineageCanvas
            v-else
            :graph="graph"
            :center-id="graph?.center || null"
            :level="level"
            :selection="selection"
            :loading="graphLoading"
            @select="select"
            @center="centerOn"
            @refresh="refresh"
          />

          <!-- 900–1199：右栏改为浮层抽屉，画布不吃掉三分之一宽度 -->
          <button
            v-if="detailOpen"
            type="button"
            class="lineage-detail-toggle"
            :aria-expanded="detailVisible"
            @click="detailVisible = !detailVisible"
          >
            {{ detailVisible ? '收起详情' : '查看详情' }}
          </button>
          <Transition name="lineage-drawer">
            <div v-if="detailVisible" class="lineage-drawer">
              <LineageDetail
                :selection="selection"
                :graph="graph"
                :center-id="graph?.center || null"
                :field-detail="fieldDetail"
                :task-detail="taskDetail"
                :loading="detailLoading"
                :error="detailError"
                @back="select({ type: 'node' })"
                @center="centerOn"
                @select-task="payload => select({ type: 'task', taskId: payload })"
                @request-field-depth="requestFieldDepth"
                @analyze-impact="openImpact"
              />
            </div>
          </Transition>
        </div>

        <LineageDetail
          v-if="!detailOpen"
          class="lineage-detail"
          :selection="selection"
          :graph="graph"
          :center-id="graph?.center || null"
          :field-detail="fieldDetail"
          :task-detail="taskDetail"
          :loading="detailLoading"
          :error="detailError"
          @back="select({ type: 'node' })"
          @center="centerOn"
          @select-task="payload => select({ type: 'task', taskId: payload })"
          @request-field-depth="requestFieldDepth"
          @analyze-impact="openImpact"
        />
      </div>

      <div v-show="activeView === 'impact'" class="lineage-impact">
        <ImpactAnalysis
          :center-object="centerObject"
          :preset-field="impactField"
          :preset-level="impactLevel"
          :preset-direction="'down'"
          @open-in-canvas="openInCanvas"
          @change-object="changeImpactObject"
        />
      </div>
    </template>
  </section>
</template>

<style scoped>
.lineage-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  gap: 10px;
}
.lineage-denied {
  margin: 48px auto;
  max-width: 460px;
  text-align: center;
  color: var(--ui-text-body);
}
.lineage-denied h2 {
  margin: 0 0 8px;
  font-size: 15px;
  color: var(--ui-text-primary);
}
.lineage-denied p {
  margin: 0;
  font-size: var(--ui-common-size);
  line-height: 1.7;
}
.lineage-head {
  flex: none;
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.lineage-heading-title {
  display: flex;
  align-items: center;
  gap: 8px;
}
.lineage-heading-title h2 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--ui-text-primary);
}
.lineage-readonly {
  font-size: 11px;
  line-height: 17px;
  padding: 0 6px;
  border-radius: var(--radius-sm);
  color: var(--ui-text-secondary);
  background: var(--color-surface-subtle);
  border: 1px solid var(--color-border);
}
.lineage-subtitle {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--ui-text-muted);
}
.lineage-controls {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.lineage-control {
  display: flex;
  align-items: center;
  gap: 6px;
}
.lineage-control-label {
  font-size: 12px;
  color: var(--ui-text-muted);
}
.lineage-body {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 10px;
}
/* 页面级 tab：与标题同一行，用下划线指示当前视图，不抢「视图/范围」控件的视觉重量 */
.lineage-views {
  display: flex;
  align-items: center;
  gap: 2px;
  margin-left: 6px;
  padding-left: 10px;
  border-left: 1px solid var(--color-border);
}
.lineage-view {
  padding: 3px 9px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  font-size: 12.5px;
  line-height: 20px;
  color: var(--ui-text-body);
  cursor: pointer;
  transition: color .15s ease, background .15s ease;
}
.lineage-view:hover {
  color: var(--color-primary);
  background: var(--color-primary-soft);
}
.lineage-view.is-active {
  color: var(--color-primary);
  font-weight: 600;
  background: var(--color-primary-soft);
}
.lineage-view:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 1px;
}
/* 影响分析是整页工作区（条件区 + 清单），与画布视图共用同一块高度 */
.lineage-impact {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
}
.lineage-main {
  flex: 1;
  min-width: 0;
  min-height: 0;
  position: relative;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  background: var(--lineage-canvas-bg);
  overflow: hidden;
}
.lineage-detail {
  flex: none;
  width: 288px;
  min-height: 0;
}
.lineage-alert {
  margin: 10px;
}
.lineage-skeleton {
  flex: 1;
  padding: 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.skeleton-line,
.skeleton-block {
  display: block;
  border-radius: var(--radius-md);
  background: linear-gradient(90deg, var(--color-surface-subtle), var(--color-border), var(--color-surface-subtle));
  background-size: 200% 100%;
  animation: lineage-skeleton 1.4s ease-in-out infinite;
}
.skeleton-line { height: 12px; }
.skeleton-block { height: 240px; }
.w40 { width: 40%; }
.w60 { width: 60%; }
@keyframes lineage-skeleton {
  0% { background-position: 100% 0; }
  100% { background-position: -100% 0; }
}
@media (max-width: 1180px) {
  .lineage-detail { width: 264px; }
}/* 900–1199：三栏退出，详情改浮层抽屉，画布吃满宽度 */
@media (max-width: 1199px) {
  /* 只隐藏三栏里那个（直接子级），抽屉内的同名组件不能被牵连 */
  .lineage-body > .lineage-detail { display: none; }
  .lineage-drawer {
    position: absolute;
    top: 0;
    right: 0;
    bottom: 0;
    z-index: 8;
    width: 320px;
    max-width: 82%;
    display: flex;
    flex-direction: column;
    border-left: 1px solid var(--color-border);
    border-radius: 0;
    background: var(--color-surface);
    box-shadow: -8px 0 20px rgb(15 23 42 / 12%);
    overflow: hidden;
  }
  /* 详情根元素是 height:100% 的 flex 列，抽屉必须显式给高度，否则内部塌陷成空面板 */
  .lineage-drawer > .lineage-detail {
    flex: 1;
    height: auto;
    min-height: 0;
    border: 0;
    border-radius: 0;
  }
  .lineage-detail-toggle {
    position: absolute;
    top: 8px;
    right: 8px;
    z-index: 9;
    padding: 3px 9px;
    border-radius: var(--radius-sm);
    border: 1px solid var(--color-border);
    background: color-mix(in srgb, #fff 94%, transparent);
    color: var(--ui-text-body);
    font-size: 11.5px;
    line-height: 18px;
    cursor: pointer;
    box-shadow: var(--shadow-card);
  }
  .lineage-detail-toggle:hover {
    border-color: var(--color-primary);
    color: var(--color-primary);
  }
  .lineage-detail-toggle:focus-visible {
    outline: 2px solid var(--color-primary);
    outline-offset: 1px;
  }
}
.lineage-drawer-enter-active,
.lineage-drawer-leave-active { transition: transform .18s ease, opacity .18s ease; }
.lineage-drawer-enter-from,
.lineage-drawer-leave-to { transform: translateX(12px); opacity: 0; }
/* <900：左右转上下，目录与画布各有界高度，整页纵向滚动，画布不被挤没 */
@media (max-width: 900px) {
  .lineage-body {
    flex-direction: column;
    overflow-y: auto;
    gap: 8px;
  }
  .lineage-main {
    flex: none;
    height: 460px;
    min-height: 380px;
  }
  .lineage-drawer {
    position: fixed;
    top: 54%;
    bottom: 0;
    left: 0;
    right: 0;
    width: 100%;
    max-width: none;
    border-left: 0;
    border-top: 1px solid var(--color-border);
  }
}
@media (prefers-reduced-motion: reduce) {
  .lineage-drawer-enter-active,
  .lineage-drawer-leave-active { transition: none; }
  .skeleton-line,
  .skeleton-block { animation: none; }
}
</style>
