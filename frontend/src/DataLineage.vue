<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import RefreshIcon from './RefreshIcon.vue'
import LineageRail from './components/lineage/LineageRail.vue'
import LineageCanvas from './components/lineage/LineageCanvas.vue'
import LineageDetail from './components/lineage/LineageDetail.vue'
import { getFieldLineage, getLineageGraph, getLineageObjects, getTaskLineage } from './lineage-api.js'

const can = inject('canPermission', () => true)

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
    if (center.value == null || !objects.value.some(item => item.objectId === center.value)) {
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

watch(center, () => { void loadGraph() })
watch([level, depth], () => { void loadGraph() })

onMounted(() => { void loadObjects() })
onBeforeUnmount(() => { if (searchTimer) clearTimeout(searchTimer) })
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
          </div>
          <p class="lineage-subtitle">
            血缘由已发布处理任务自动解析<template v-if="centerName"> · 当前中心：{{ centerName }}</template>
          </p>
        </div>
        <div class="lineage-controls">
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

      <div class="lineage-body">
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
        </div>

        <LineageDetail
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
  width: 320px;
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
  .lineage-detail { width: 288px; }
}
@media (max-width: 900px) {
  .lineage-body { flex-direction: column; }
  .lineage-detail { width: 100%; max-height: 45%; }
}
</style>
