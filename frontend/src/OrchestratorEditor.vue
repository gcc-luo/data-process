<script setup>
import { computed, inject, nextTick, onBeforeUnmount, onMounted, provide, reactive, ref, watch } from 'vue'
import { VueFlow, useVueFlow } from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import { ElMessage, ElMessageBox } from 'element-plus'
import OrchPalette from './OrchPalette.vue'
import OrchNode from './OrchNode.vue'
import OrchFlowEdge from './OrchFlowEdge.vue'
import OrchInspector from './OrchInspector.vue'
import OrchConsole from './OrchConsole.vue'
import OrchScheduleDialog from './OrchScheduleDialog.vue'
import * as api from './orch-api.js'
import { describeExecutionEngine, routeConnections, visibleNodeShift } from './orch-workbench.js'
import { startOrchGuide, guideDismissed } from './orch-guide.js'
import { describeScheduleBadge } from './schedule-cron.js'
import { indexComponents, newNode, normalizeNode, canConnect, edgeKind, newEdgeId, autoLayout, toVueNodes, toVueEdges, applyNodePositionChanges, createHistory, clientValidate, configSummary, downstreamFlow, computeSnapAlignment } from './orch-graph.js'

const props = defineProps({ taskId: [Number, String], sources: Array })
const emit = defineEmits(['back', 'saved'])
const can = inject('canPermission', () => false)
const FLOW_ID = 'orch-editor-' + (props.taskId || 'new')

const components = ref([])
const byType = computed(() => indexComponents(components.value))
const definition = reactive({ schemaVersion: 1, variables: [], nodes: [], edges: [], layout: { zoom: 1, viewport: { x: 0, y: 0 } } })
const name = ref(''), revision = ref(1), publishedVersion = ref(0)
const dirty = ref(false), saving = ref(false), validating = ref(false), publishing = ref(false), loading = ref(true)
const selectedId = ref(null), selectedEdgeId = ref(null)
const issues = ref([])
const showIssues = ref(false)
const consoleTab = ref('logs')
function openConsole(tab = 'logs') { consoleTab.value = tab; consoleOpen.value = true }
const validationResult = ref(null)
const engineInfo = computed(() => describeExecutionEngine(
  validationResult.value?.executionEngine || testResult.value?.executionEngine || null,
  validationResult.value?.executionReason || testResult.value?.executionReason
))
const routeEdges = computed(() => routeConnections(definition))
const history = createHistory(30)
const canvasFullscreen = ref(false)
const consoleOpen = ref(false)
const nodeTypes = { orchNode: OrchNode }
const edgeTypes = { orchEdge: OrchFlowEdge }

const flowClock = reactive({ elapsed: 0 })
provide('orchFlowClock', flowClock)
let flowRafId = null
let flowStartAt = 0

function stopFlowClock() {
  if (flowRafId != null) {
    cancelAnimationFrame(flowRafId)
    flowRafId = null
  }
}

function tickFlowClock(now) {
  flowClock.elapsed = now - flowStartAt
  flowRafId = requestAnimationFrame(tickFlowClock)
}

// ---- runtime state ----
const mode = ref('idle')
const activeRunId = ref(null)
const runDetail = ref(null)
const runLogs = ref([])
const testResult = ref(null)
const runBusy = ref(false)
let pollTimer = null, lastLogId = 0

// ---- dialogs ----
const publishOpen = ref(false), publishComment = ref('')
const runOpen = ref(false), runBusinessDate = ref(new Date().toLocaleDateString('sv-SE')), runVariables = reactive({})
const scheduleOpen = ref(false)
const scheduleInfo = ref(null)
const scheduleBadge = computed(() => describeScheduleBadge(scheduleInfo.value))
const directories = ref([])
const taskDirectoryId = ref(null), taskDescription = ref('')
const infoOpen = ref(false), infoBusy = ref(false), infoForm = reactive({ name: '', directoryId: null, description: '' })
const directoryOptions = computed(() => {
  const walk = (pid, depth) => directories.value.filter(d => d.parentId === pid).sort((a, b) => a.sortOrder - b.sortOrder).flatMap(d => [{ id: d.id, label: '　'.repeat(depth) + d.name }, ...walk(d.id, depth + 1)])
  return walk(null, 0)
})
const issueIds = computed(() => new Set(issues.value.filter(i => i.targetType === 'node').map(i => i.targetId)))

const readonly = computed(() => runDetail.value?.state === 'RUNNING' || mode.value === 'run' && runDetail.value?.state === 'RUNNING')
const canEdit = computed(() => can('workflow.task.update') && !readonly.value)
const nodeStatesMap = computed(() => {
  const map = new Map()
  const states = mode.value === 'test' ? (testResult.value?.nodeStates || []) : (runDetail.value?.nodes || [])
  for (const s of states) map.set(s.nodeKey, s.state)
  return map
})
const consoleNodeStates = computed(() => mode.value === 'test' ? (testResult.value?.nodeStates || []) : (runDetail.value?.nodes || []))
const consoleLogs = computed(() => mode.value === 'test' ? (testResult.value?.logs || []) : runLogs.value)
const consolePreviews = computed(() => mode.value === 'test' ? (testResult.value?.previews || {}) : {})
const selectedNode = computed(() => definition.nodes.find(n => n.id === selectedId.value) || null)
const nodeNameMap = computed(() => Object.fromEntries(definition.nodes.map(n => [n.id, n.name])))
const selectedComponent = computed(() => selectedNode.value ? byType.value.get(selectedNode.value.component) : null)
const sourceFields = ref([]), targetFields = ref([]), tables = ref([]), tablesLoading = ref(false), tablesSourceId = ref(null)

const vueNodes = computed(() => toVueNodes(definition, byType.value, { nodeStates: nodeStatesMap.value, selectedId: selectedId.value, issueIds: issueIds.value, running: readonly.value, canDelete: canEdit.value, onDeleteNode: removeNode }))
const vueEdges = computed(() => toVueEdges(definition, { selectedEdgeId: selectedEdgeId.value, selectedNodeId: selectedId.value }))
const zoomPercent = ref(100)
const viewportTick = ref(0)
const activeGuides = ref([])

const hasDownstreamFlow = computed(() => downstreamFlow(definition.edges, selectedId.value).maxDepth >= 0)
watch(hasDownstreamFlow, active => {
  if (active) {
    flowStartAt = performance.now()
    flowClock.elapsed = 0
    if (flowRafId == null) flowRafId = requestAnimationFrame(tickFlowClock)
  } else {
    stopFlowClock()
  }
}, { immediate: true })
watch(selectedId, () => {
  if (hasDownstreamFlow.value) {
    flowStartAt = performance.now()
    flowClock.elapsed = 0
  }
})
const consoleStatusText = computed(() => {
  if (runDetail.value) {
    const state = runDetail.value.state
    if (state === 'RUNNING' || state === 'PENDING') return '运行中'
    if (state === 'SUCCEEDED') return runDetail.value.finishedAt ? `成功 ${String(runDetail.value.finishedAt).slice(11, 16)}` : '成功'
    if (state === 'FAILED') return '失败'
    if (state === 'INTERRUPTED' || state === 'CANCELED') return '已中断'
    return state
  }
  return mode.value === 'test' ? '试运行' : ''
})
const consoleTooltip = computed(() => {
  const base = '校验结果 / 运行日志 / 节点状态 / 数据预览 / 执行路径'
  if (runDetail.value?.finishedAt) {
    return `${base}（最近执行：${String(runDetail.value.finishedAt).replace('T', ' ').slice(5, 16)}）`
  }
  return base
})
// 控制台入口状态点：弹框关闭时也能感知最近一次运行状态
const consoleDot = computed(() => {
  const s = mode.value === 'test' ? 'TEST' : (runDetail.value?.state || '')
  if (s === 'RUNNING' || s === 'PENDING') return 'running'
  if (s === 'SUCCEEDED') return 'success'
  if (s === 'FAILED' || s === 'INTERRUPTED' || s === 'CANCELED') return 'danger'
  if (s === 'TEST') return 'test'
  return 'idle'
})

const { onConnect, onNodeClick, onNodeDrag, onNodeDragStop, onEdgeClick, onPaneClick, onNodesChange, onEdgesChange, onViewportChange, screenToFlowCoordinate, findNode, fitView, zoomIn, zoomOut, getViewport, setViewport } = useVueFlow(FLOW_ID)

function snapshot() { return JSON.parse(JSON.stringify({ nodes: definition.nodes, edges: definition.edges, variables: definition.variables })) }
function restore(snap) { definition.nodes = snap.nodes; definition.edges = snap.edges; definition.variables = snap.variables }
function markDirty() { if (!readonly.value) dirty.value = true }
function pushHistory() { history.push(snapshot()) }

// ---- load ----
let guideStarted = false
async function load() {
  loading.value = true
  try {
    components.value = await api.fetchComponents()
    const draft = await api.fetchDraft(props.taskId)
    name.value = draft.name
    revision.value = draft.revision
    publishedVersion.value = draft.publishedVersion
    taskDirectoryId.value = draft.directoryId ?? null
    taskDescription.value = draft.description ?? ''
    api.fetchTaskDirectories().then(d => { directories.value = d }).catch(() => {})
    refreshSchedule()
    const def = draft.definition
    definition.schemaVersion = 1
    definition.variables = def.variables || []
    definition.nodes = (def.nodes || []).map(normalizeNode)
    definition.edges = def.edges || []
    definition.layout = def.layout || { zoom: 1, viewport: { x: 0, y: 0 } }
    selectedId.value = null
    validationResult.value = null
    dirty.value = false
    // 默认 100% 展示：仅在有节点时适应画布，且放大不超过 100%
    if (definition.nodes.length) setTimeout(() => fitView({ padding: 0.2, maxZoom: 1, duration: 200 }), 80)
  } catch (e) { ElMessage.error(e.message) } finally {
    loading.value = false
    if (!guideStarted && !guideDismissed()) { guideStarted = true; nextTick(() => setTimeout(() => startOrchGuide(), 500)) }
  }
}

// ---- canvas interactions ----
onConnect(params => {
  if (!canEdit.value) return
  const err = canConnect(definition, byType.value, params)
  if (err) { ElMessage.warning(err); return }
  pushHistory()
  const targetNode = definition.nodes.find(n => n.id === params.target)
  const kind = edgeKind(byType.value.get(targetNode.component), params.targetHandle)
  definition.edges.push({ id: newEdgeId(definition.edges), from: params.source, fromPort: params.sourceHandle || 'out', to: params.target, toPort: params.targetHandle || 'in', kind })
  markDirty()
})
onNodesChange(changes => {
  if (applyNodePositionChanges(definition, changes, id => findNode(id)?.position)) markDirty()
  for (const c of changes) if (c.type === 'remove') removeNode(c.id, false)
})
onEdgesChange(changes => {
  for (const c of changes) if (c.type === 'remove') { pushHistory(); definition.edges = definition.edges.filter(e => e.id !== c.id); markDirty() }
})
onNodeClick(({ node }) => {
  selectedId.value = node.id; selectedEdgeId.value = null
  nextTick(() => requestAnimationFrame(() => ensureSelectedVisible(node.id)))
})
function ensureSelectedVisible(id) {
  if (selectedId.value !== id || !canvasEl.value) return
  const el = [...canvasEl.value.querySelectorAll('.vue-flow__node[data-id]')].find(item => item.getAttribute('data-id') === id)
  if (!el) return
  const shift = visibleNodeShift(canvasEl.value.getBoundingClientRect(), el.getBoundingClientRect())
  if (!shift.x && !shift.y) return
  const viewport = getViewport()
  setViewport({ ...viewport, x: viewport.x + shift.x, y: viewport.y + shift.y }, { duration: 150 })
}
onEdgeClick(({ edge }) => { selectedEdgeId.value = edge.id; selectedId.value = null })
onPaneClick(() => { selectedId.value = null; selectedEdgeId.value = null; activeGuides.value = [] })
onViewportChange(({ zoom }) => { zoomPercent.value = Math.round(zoom * 100); viewportTick.value++ })

onNodeDrag(({ node }) => {
  if (!canEdit.value || !node) return
  const liveNodes = definition.nodes.map(n => ({
    id: n.id,
    position: findNode(n.id)?.position || n.position
  }))
  const aligned = computeSnapAlignment(liveNodes, node.id, node.position, {
    getSize: id => {
      const fn = findNode(id)
      return {
        width: fn?.dimensions?.width || 212,
        height: fn?.dimensions?.height || 78
      }
    }
  })
  node.position.x = aligned.x
  node.position.y = aligned.y
  activeGuides.value = aligned.guides
})

onNodeDragStop(() => { activeGuides.value = [] })

const screenGuides = computed(() => {
  void viewportTick.value
  const list = activeGuides.value
  if (!list.length) return []
  const vp = getViewport()
  const zoom = vp?.zoom || 1
  const vx = vp?.x || 0
  const vy = vp?.y || 0
  return list.map(g => {
    const labelW = Math.max(46, g.label.length * 7.6 + 14)
    if (g.axis === 'x') {
      const sx = g.pos * zoom + vx
      const sy1 = g.start * zoom + vy
      const sy2 = g.end * zoom + vy
      const gs1 = g.gapStart != null ? g.gapStart * zoom + vy : null
      const gs2 = g.gapEnd != null ? g.gapEnd * zoom + vy : null
      const badgeX = sx + 8
      const badgeY = g.badgePos * zoom + vy
      return { axis: 'x', sx1: sx, sy1, sx2: sx, sy2, gs1, gs2, label: g.label, labelW, badgeX, badgeY }
    }
    const sy = g.pos * zoom + vy
    const sx1 = g.start * zoom + vx
    const sx2 = g.end * zoom + vx
    const gs1 = g.gapStart != null ? g.gapStart * zoom + vx : null
    const gs2 = g.gapEnd != null ? g.gapEnd * zoom + vx : null
    const badgeX = g.badgePos * zoom + vx
    const badgeY = sy - 16
    return { axis: 'y', sx1, sy1: sy, sx2, sy2: sy, gs1, gs2, label: g.label, labelW, badgeX, badgeY }
  })
})

function addNodeAt(type, position) {
  if (!canEdit.value) return
  const comp = byType.value.get(type)
  if (!comp?.enabled) { ElMessage.warning('该组件即将支持'); return }
  pushHistory()
  const node = newNode(type, byType.value, definition.nodes, position)
  definition.nodes.push(node)
  selectedId.value = node.id
  markDirty()
}
function onPaletteAdd(type) {
  const rect = canvasEl.value?.getBoundingClientRect()
  const center = rect ? screenToFlowCoordinate({ x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 }) : { x: 120, y: 120 }
  addNodeAt(type, { x: center.x - 100, y: center.y - 40 })
}
const canvasEl = ref(null)
function onDrop(event) {
  const type = event.dataTransfer.getData('application/orch-component')
  if (!type) return
  event.preventDefault()
  const position = screenToFlowCoordinate({ x: event.clientX, y: event.clientY })
  addNodeAt(type, { x: position.x - 100, y: position.y - 30 })
}
function removeNode(id, withHistory = true) {
  if (!canEdit.value) return
  if (withHistory) pushHistory()
  definition.nodes = definition.nodes.filter(n => n.id !== id)
  definition.edges = definition.edges.filter(e => e.from !== id && e.to !== id)
  if (selectedId.value === id) selectedId.value = null
  markDirty()
}
function removeSelected() {
  if (selectedId.value) removeNode(selectedId.value)
  else if (selectedEdgeId.value) { pushHistory(); definition.edges = definition.edges.filter(e => e.id !== selectedEdgeId.value); selectedEdgeId.value = null; markDirty() }
}
function doUndo() { const snap = history.undo(snapshot()); if (snap) { restore(snap); markDirty() } }
function doRedo() { const snap = history.redo(snapshot()); if (snap) { restore(snap); markDirty() } }
function doAutoLayout() { pushHistory(); autoLayout(definition); markDirty(); setTimeout(() => fitView({ padding: 0.2, maxZoom: 1, duration: 300 }), 60) }
function locateNode(id) {
  selectedId.value = id
  fitView({ nodes: [id], maxZoom: 1.2, padding: 0.4, duration: 300 })
}
// 控制台里点节点定位：先关弹框回到画布，避免遮住定位结果
function onConsoleLocate(id) { consoleOpen.value = false; locateNode(id) }

// ---- persistence ----
async function save() {
  if (saving.value || !canEdit.value) return
  saving.value = true
  try {
    const res = await api.saveDraft(props.taskId, revision.value, definition)
    revision.value = res.revision
    dirty.value = false
    ElMessage.success(`草稿已保存（revision ${res.revision}）`)
    emit('saved')
  } catch (e) {
    if (e.status === 409) {
      try {
        await ElMessageBox.confirm(`草稿已被他人修改（当前 revision ${e.payload?.currentRevision}）。刷新将丢弃本地未保存修改。`, '版本冲突', { confirmButtonText: '刷新', cancelButtonText: '继续编辑', type: 'warning' })
        await load()
      } catch { /* keep editing */ }
    } else ElMessage.error(e.message)
  } finally { saving.value = false }
}
async function validate() {
  validating.value = true
  try {
    const current = JSON.stringify(definition)
    const res = await api.validateDefinition(JSON.parse(current))
    if (current !== JSON.stringify(definition)) { ElMessage.warning('画布已变化，请重新校验'); return }
    validationResult.value = res
    issues.value = [...(res.errors || []), ...(res.warnings || [])]
    showIssues.value = issues.value.length > 0
    openConsole('validation')
    if (res.valid) ElMessage.success('校验通过' + (res.warnings?.length ? `（${res.warnings.length} 条警告）` : ''))
    else ElMessage.error(`校验未通过：${res.errors.length} 个错误`)
  } catch (e) { ElMessage.error(e.message) } finally { validating.value = false }
}
async function doPublish() {
  publishing.value = true
  try {
    const res = await api.publishTask(props.taskId, revision.value, publishComment.value)
    publishedVersion.value = res.version
    publishOpen.value = false
    publishComment.value = ''
    ElMessage.success(`已发布版本 v${res.version}`)
    emit('saved')
  } catch (e) {
    if (e.status === 422) { issues.value = e.payload?.validation?.errors || []; showIssues.value = true; openConsole('validation'); ElMessage.error('校验未通过，不能发布') }
    else if (e.status === 409) { ElMessage.error('草稿已被他人修改，请刷新'); await load() }
    else ElMessage.error(e.message)
  } finally { publishing.value = false }
}

// ---- runs ----
function openRun() {
  if (publishedVersion.value < 1) { ElMessage.warning('任务尚未发布，请先发布；或点击“运行”下拉使用“试运行”预览'); return }
  for (const v of definition.variables) if (v.valueSource !== 'WATERMARK') runVariables[v.name] = v.defaultValue ?? ''
  runOpen.value = true
}
async function confirmRun() {
  runBusy.value = true
  try {
    const variables = {}
    for (const v of definition.variables) if (v.valueSource !== 'WATERMARK') variables[v.name] = runVariables[v.name]
    const res = await api.startRun(props.taskId, { version: publishedVersion.value, businessDate: runBusinessDate.value, variables })
    runOpen.value = false
    activeRunId.value = res.id
    mode.value = 'run'
    openConsole('logs')
    runLogs.value = []; lastLogId = 0
    await refreshRun()
    startPolling()
    emit('saved')
  } catch (e) { ElMessage.error(e.message) } finally { runBusy.value = false }
}
async function runTest() {
  runBusy.value = true
  try {
    const variables = {}
    for (const v of definition.variables) if (v.valueSource !== 'WATERMARK') variables[v.name] = v.defaultValue ?? ''
    testResult.value = await api.testRun({ definition, businessDate: runBusinessDate.value, variables })
    mode.value = 'test'
    openConsole('logs')
    ElMessage.success('运行测试完成（未写入目标）')
  } catch (e) {
    if (e.status === 422) { issues.value = e.payload?.validation?.errors || []; showIssues.value = true; openConsole('validation'); ElMessage.error('校验未通过') }
    else ElMessage.error(e.message)
  } finally { runBusy.value = false }
}
async function refreshRun() {
  if (!activeRunId.value) return
  runBusy.value = true
  try {
    runDetail.value = await api.fetchRunDetail(activeRunId.value)
    const logs = await api.fetchRunLogs(activeRunId.value, { afterId: lastLogId })
    if (logs.length) { runLogs.value.push(...logs); lastLogId = logs[logs.length - 1].id }
  } catch (e) { /* transient */ } finally { runBusy.value = false }
}
function startPolling() {
  stopPolling()
  pollTimer = setInterval(async () => {
    await refreshRun()
    if (runDetail.value && !['PENDING', 'RUNNING'].includes(runDetail.value.state)) { stopPolling(); emit('saved') }
  }, 2000)
}
function stopPolling() { if (pollTimer) { clearInterval(pollTimer); pollTimer = null } }
async function stopRun() {
  try { await ElMessageBox.confirm('终止会中断运行，可能已写入部分数据。确定终止？', '终止执行', { type: 'warning', confirmButtonText: '终止', cancelButtonText: '取消' }) } catch { return }
  try { await api.stopTask(props.taskId); await refreshRun() } catch (e) { ElMessage.error(e.message) }
}
async function retryRun() {
  try { await ElMessageBox.confirm('重试可能重复写入，确认已检查幂等策略？', '重试', { type: 'warning', confirmButtonText: '重试', cancelButtonText: '取消' }) } catch { return }
  try { await api.retryRun(props.taskId, activeRunId.value); runLogs.value = []; lastLogId = 0; await refreshRun(); startPolling() } catch (e) { ElMessage.error(e.message) }
}
function downloadLogs(text) {
  const blob = new Blob([text], { type: 'text/plain;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url; a.download = `run-${activeRunId.value || 'test'}-logs.txt`; a.click()
  URL.revokeObjectURL(url)
}

// ---- inspector helpers ----
async function testConnection(sourceId) {
  try {
    const { authorizedRequest } = await import('./auth.js')
    const res = await authorizedRequest(`/api/data-sources/${sourceId}/test`, { method: 'POST' })
    if (res.ok) ElMessage.success('连接成功')
    else { const p = await res.json().catch(() => null); ElMessage.error(p?.error || '连接失败') }
  } catch (e) { ElMessage.error(e.message) }
}
async function loadTables(sourceId) {
  if (!sourceId || tablesLoading.value) return
  tablesLoading.value = true
  // 切换数据源后先清掉旧表列表，避免下拉短暂展示别的库的表
  if (tablesSourceId.value !== sourceId) tables.value = []
  try {
    const rows = await api.fetchTables(sourceId)
    tables.value = rows.map(t => t.name || t.tableName || t).filter(Boolean)
    tablesSourceId.value = sourceId
  } catch (e) { tables.value = []; tablesSourceId.value = null; ElMessage.error(e.message) }
  finally { tablesLoading.value = false }
}
function varValues() {
  const values = { business_date: new Date().toLocaleDateString('sv-SE') }
  for (const v of definition.variables || []) values[v.name] = v.defaultValue ?? ''
  return values
}
function varTypes() {
  const types = { business_date: 'DATE' }
  for (const v of definition.variables || []) types[v.name] = v.type
  return types
}
const upstreamOf = id => { const e = definition.edges.find(e => e.to === id && e.kind === 'DATA'); return e ? definition.nodes.find(n => n.id === e.from) : null }
const downstreamOf = id => { const e = definition.edges.find(e => e.from === id); return e ? definition.nodes.find(n => n.id === e.to) : null }
async function resolveSourceSchema(node, depth = 0) {
  if (!node || depth > 6) return []
  const c = node.config || {}
  if (node.component.startsWith('source.') && c.sourceId) {
    const sql = c.readMode === 'SQL' ? c.sql : (c.table ? `SELECT * FROM ${c.table}` : '')
    if (!sql) return []
    return await api.fetchSchema({ sourceId: c.sourceId, sql, values: varValues(), types: varTypes() })
  }
  return resolveSourceSchema(upstreamOf(node.id), depth + 1)
}
async function resolveTargetSchema(node, depth = 0) {
  if (!node || depth > 6) return []
  const c = node.config || {}
  if (node.component.startsWith('sink.') && c.sourceId && c.table) {
    return await api.fetchSchema({ sourceId: c.sourceId, sql: `SELECT * FROM ${c.table}` })
  }
  return resolveTargetSchema(downstreamOf(node.id), depth + 1)
}
async function loadFields(feedback = true) {
  const node = selectedNode.value
  if (!node) return
  sourceFields.value = []; targetFields.value = []
  const errors = []
  try { sourceFields.value = await resolveSourceSchema(upstreamOf(node.id)) } catch (e) { errors.push(`来源字段：${e.message}`) }
  try { targetFields.value = await resolveTargetSchema(downstreamOf(node.id)) } catch (e) { errors.push(`目标字段：${e.message}`) }
  if (!feedback) return
  if (errors.length) ElMessage.error(errors.join('；'))
  else if (!sourceFields.value.length && !targetFields.value.length) ElMessage.warning('未能从上下游加载字段，请检查来源/目标配置')
  else ElMessage.success(`已加载来源字段 ${sourceFields.value.length} 个、目标字段 ${targetFields.value.length} 个`)
}
// 选中映射节点时静默预加载，避免每次点节点都弹提示；手动「加载字段」才给反馈
watch(selectedNode, n => { if (n && n.component === 'transform.field-map') loadFields(false) })

// ---- schedule ----
function openInfo() { infoForm.name = name.value; infoForm.directoryId = taskDirectoryId.value; infoForm.description = taskDescription.value; infoOpen.value = true }
async function saveInfo() {
  if (!infoForm.name.trim()) { ElMessage.warning('请填写任务名称'); return }
  infoBusy.value = true
  try {
    await api.updateTaskMeta(props.taskId, { name: infoForm.name.trim(), directoryId: infoForm.directoryId, description: infoForm.description })
    name.value = infoForm.name.trim(); taskDirectoryId.value = infoForm.directoryId; taskDescription.value = infoForm.description
    infoOpen.value = false; ElMessage.success('任务信息已保存'); emit('saved')
  } catch (e) { ElMessage.error(e.message) } finally { infoBusy.value = false }
}
// ---- version history ----
const versionsOpen = ref(false), versions = ref([]), versionsLoading = ref(false)
const previewOpen = ref(false), previewDef = ref(null), previewMeta = ref(null), previewLoading = ref(false)
const previewNodes = computed(() => previewDef.value ? toVueNodes(previewDef.value, byType.value, {}) : [])
const previewEdges = computed(() => previewDef.value ? toVueEdges(previewDef.value, {}) : [])
const previewNodeSummary = computed(() => (previewDef.value?.nodes || []).map(n => ({ name: n.name, type: byType.value.get(n.component)?.name || n.component, summary: configSummary(byType.value.get(n.component), n.config) })))
const previewSelectedId = ref(null)
const previewSelectedNode = computed(() => (previewDef.value?.nodes || []).find(n => n.id === previewSelectedId.value) || null)
const previewSelectedComponent = computed(() => previewSelectedNode.value ? byType.value.get(previewSelectedNode.value.component) : null)
const { onNodeClick: onPreviewNodeClick } = useVueFlow('orch-version-preview')
onPreviewNodeClick(({ node }) => { previewSelectedId.value = node.id })
async function openVersions() {
  versionsOpen.value = true; versionsLoading.value = true
  try { versions.value = await api.fetchVersions(props.taskId) } catch (e) { ElMessage.error(e.message) } finally { versionsLoading.value = false }
}
async function viewVersion(row) {
  previewOpen.value = true; previewLoading.value = true; previewDef.value = null; previewSelectedId.value = null
  try {
    const v = await api.fetchVersion(props.taskId, row.version)
    previewDef.value = v.definition
    previewMeta.value = { version: v.version, comment: v.comment, publishedBy: v.publishedBy, publishedAt: v.publishedAt }
  } catch (e) { ElMessage.error(e.message) } finally { previewLoading.value = false }
}
async function restoreVersion(row) {
  try { await ElMessageBox.confirm(`将 v${row.version} 的配置载入当前草稿？载入后需保存并发布才会生效。`, '载入历史版本', { confirmButtonText: '载入草稿', cancelButtonText: '取消', type: 'warning' }) } catch { return }
  try {
    const v = await api.fetchVersion(props.taskId, row.version)
    pushHistory()
    definition.nodes = (v.definition.nodes || []).map(normalizeNode)
    definition.edges = v.definition.edges || []
    definition.variables = v.definition.variables || []
    dirty.value = true
    versionsOpen.value = false
    ElMessage.success(`已载入 v${row.version} 为草稿，保存并发布后生效`)
    setTimeout(() => fitView({ padding: 0.2, maxZoom: 1, duration: 200 }), 80)
  } catch (e) { ElMessage.error(e.message) }
}
async function refreshSchedule() {
  try { scheduleInfo.value = await api.fetchSchedule(props.taskId) } catch { scheduleInfo.value = null }
}
function openSchedule() { scheduleOpen.value = true }
function onScheduleSaved() { refreshSchedule(); emit('saved') }
function onRunCommand(cmd) {
  if (cmd === 'run') openRun()
  else if (cmd === 'test') runTest()
}
function onMoreCommand(cmd) {
  if (cmd === 'versions') openVersions()
  else if (cmd === 'guide') startOrchGuide()
}

// ---- navigation / shortcuts ----
async function back() {
  if (dirty.value) {
    try { await ElMessageBox.confirm('有未保存的修改，离开后将丢失。', '确认离开', { confirmButtonText: '离开', cancelButtonText: '继续编辑', type: 'warning' }) } catch { return }
  }
  emit('back')
}
function isEditingTarget(event) {
  const el = event.target
  return el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.isContentEditable || el.closest?.('.monaco-editor'))
}
function onKeydown(event) {
  const mod = event.ctrlKey || event.metaKey
  if (mod && event.key.toLowerCase() === 's') { event.preventDefault(); save(); return }
  if (isEditingTarget(event)) return
  if (mod && event.key.toLowerCase() === 'z') { event.preventDefault(); event.shiftKey ? doRedo() : doUndo(); return }
  if (event.key === 'Delete' || event.key === 'Backspace') { event.preventDefault(); removeSelected(); return }
  if (event.key === 'Escape') { selectedId.value = null; selectedEdgeId.value = null }
}
function onBeforeUnload(event) { if (dirty.value) { event.preventDefault(); event.returnValue = '' } }

watch(definition, () => {
  if (loading.value) return
  validationResult.value = null
  issues.value = []
  showIssues.value = false
  if (!readonly.value) dirty.value = true
}, { deep: true, flush: 'sync' })
watch(showIssues, value => { if (value) openConsole('validation') })
defineExpose({ hasUnsaved: () => dirty.value })

onMounted(() => {
  load()
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('beforeunload', onBeforeUnload)
})
onBeforeUnmount(() => {
  stopFlowClock()
  stopPolling()
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('beforeunload', onBeforeUnload)
})
</script>

<template>
  <section class="orch-editor" :class="{ fullscreen: canvasFullscreen }" v-loading="loading">
    <!-- header -->
    <div class="editor-header">
      <div class="header-left">
        <button type="button" class="icon-btn back-btn" title="返回任务列表" aria-label="返回任务列表" @click="back">
          <svg viewBox="0 0 24 24" class="h-icon"><path d="M15 18l-6-6 6-6" /></svg>
        </button>
        <span class="h-sep" aria-hidden="true"></span>
        <div class="title-group">
          <strong class="task-name" :title="name">{{ name }}</strong>
          <button v-if="can('workflow.task.update')" type="button" class="info-edit-btn" title="编辑任务信息（名称/目录/描述）" aria-label="编辑任务信息" @click="openInfo">✎</button>
        </div>
        <span class="status-pill" :class="publishedVersion > 0 ? 'published' : 'draft'">
          {{ publishedVersion > 0 ? `已发布 v${publishedVersion}` : '草稿' }}
        </span>
        <span v-if="dirty" class="dirty-pill"><span class="dirty-dot" aria-hidden="true"></span>未保存</span>
      </div>

      <div class="header-actions">
        <!-- Tier 1: 无框轻量编排操作 -->
        <div class="action-group authoring">
          <button type="button" class="quiet-btn" :disabled="!canEdit || saving" title="保存草稿 (Ctrl+S)" @click="save">
            <svg v-if="saving" viewBox="0 0 24 24" class="h-icon spin"><circle cx="12" cy="12" r="9" stroke-dasharray="40 20" /></svg>
            <svg v-else viewBox="0 0 24 24" class="h-icon"><path d="M19 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v11a2 2 0 0 1-2 2z" /><path d="M17 21v-8H7v8M7 3v5h8" /></svg>
            <span>保存</span>
            <span v-if="dirty && !saving" class="save-dirty-dot" aria-hidden="true"></span>
          </button>
          <button type="button" class="quiet-btn" :disabled="validating" title="校验当前画布配置" @click="validate">
            <svg v-if="validating" viewBox="0 0 24 24" class="h-icon spin"><circle cx="12" cy="12" r="9" stroke-dasharray="40 20" /></svg>
            <svg v-else viewBox="0 0 24 24" class="h-icon"><path d="M9 11l3 3L22 4" /><path d="M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11" /></svg>
            <span>校验</span>
          </button>
          <button type="button" class="quiet-btn" :disabled="!can('workflow.task.publish') || readonly" title="发布当前草稿为不可变版本" @click="publishOpen = true">
            <svg viewBox="0 0 24 24" class="h-icon"><path d="M12 19V5M5 12l7-7 7 7" /><path d="M4 21h16" /></svg>
            <span>发布</span>
          </button>
        </div>

        <span class="h-sep" aria-hidden="true"></span>

        <!-- Tier 2: 核心执行与定时调度 -->
        <div class="action-group execution">
          <div class="run-split">
            <button type="button" class="run-main" :disabled="!can('workflow.task.execute') || readonly || runBusy" title="运行已发布版本" @click="openRun">
              <svg v-if="runBusy" viewBox="0 0 24 24" class="h-icon spin"><circle cx="12" cy="12" r="9" stroke-dasharray="40 20" /></svg>
              <svg v-else viewBox="0 0 24 24" class="h-icon play-fill"><polygon points="6 4 20 12 6 20 6 4" /></svg>
              <span>运行</span>
            </button>
            <el-dropdown trigger="click" placement="bottom-end" :disabled="!can('workflow.task.execute') || runBusy" @command="onRunCommand">
              <button type="button" class="run-caret" :disabled="!can('workflow.task.execute') || runBusy" aria-label="更多运行方式" title="选择运行方式">
                <svg viewBox="0 0 24 24" class="h-icon"><path d="m6 9 6 6 6-6" /></svg>
              </button>
              <template #dropdown>
                <el-dropdown-menu class="orch-header-dropdown">
                  <el-dropdown-item command="run" :disabled="readonly">
                    <div class="run-menu-item">
                      <svg viewBox="0 0 24 24" class="menu-icon primary"><polygon points="6 4 20 12 6 20 6 4" /></svg>
                      <div class="run-menu-text">
                        <span class="run-menu-title">运行已发布版本</span>
                        <span class="run-menu-desc">写入目标数据源并记录运行实例</span>
                      </div>
                    </div>
                  </el-dropdown-item>
                  <el-dropdown-item command="test">
                    <div class="run-menu-item">
                      <svg viewBox="0 0 24 24" class="menu-icon"><path d="M9 3h6M10 3v5l-5 9a2 2 0 0 0 1.7 3h10.6a2 2 0 0 0 1.7-3l-5-9V3" /></svg>
                      <div class="run-menu-text">
                        <span class="run-menu-title">试运行（不写目标）</span>
                        <span class="run-menu-desc">基于当前草稿抽样验证并预览数据</span>
                      </div>
                    </div>
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>

          <button type="button" class="schedule-btn" :class="'is-' + scheduleBadge.status" :disabled="!can('workflow.task.update')" :title="scheduleBadge.tooltip" @click="openSchedule">
            <svg viewBox="0 0 24 24" class="h-icon"><circle cx="12" cy="13" r="8" /><path d="M12 9v4l2.5 1.5M5 3L2 6M22 6l-3-3" /></svg>
            <span v-if="scheduleBadge.status !== 'none'" class="schedule-dot" aria-hidden="true"></span>
            <span>{{ scheduleBadge.label }}</span>
          </button>
        </div>

        <span class="h-sep" aria-hidden="true"></span>

        <!-- Tier 3: 诊断控制台与更多操作 -->
        <div class="action-group tools">
          <button type="button" class="console-btn" :title="consoleTooltip" @click="openConsole('logs')">
            <span class="console-dot" :class="consoleDot" aria-hidden="true"></span>
            <span>控制台</span>
            <span v-if="consoleStatusText" class="console-state">{{ consoleStatusText }}</span>
          </button>

          <el-dropdown trigger="click" placement="bottom-end" @command="onMoreCommand">
            <button type="button" class="icon-btn more-btn" title="更多操作（版本历史 / 操作引导）" aria-label="更多操作">
              <svg viewBox="0 0 24 24" class="h-icon"><circle cx="5" cy="12" r="1.5" fill="currentColor" stroke="none" /><circle cx="12" cy="12" r="1.5" fill="currentColor" stroke="none" /><circle cx="19" cy="12" r="1.5" fill="currentColor" stroke="none" /></svg>
            </button>
            <template #dropdown>
              <el-dropdown-menu class="orch-header-dropdown">
                <el-dropdown-item command="versions" :disabled="!can('workflow.task.read')">
                  <div class="more-menu-item">
                    <svg viewBox="0 0 24 24" class="menu-icon"><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></svg>
                    <span>版本历史</span>
                  </div>
                </el-dropdown-item>
                <el-dropdown-item command="guide">
                  <div class="more-menu-item">
                    <svg viewBox="0 0 24 24" class="menu-icon"><circle cx="12" cy="12" r="9" /><path d="M9.5 9.5a2.5 2.5 0 0 1 5 .5c0 1.5-2.5 2-2.5 3.5" /><circle cx="12" cy="17" r=".7" fill="currentColor" stroke="none" /></svg>
                    <span>操作引导</span>
                  </div>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </div>

    <!-- body -->
    <div class="editor-body">
      <OrchPalette :components="components" :disabled="!canEdit" @add="onPaletteAdd" />
      <div class="canvas-wrap" :class="{ 'canvas-full': canvasFullscreen }">
        <div class="canvas-toolbar">
          <div class="canvas-meta">
            <span class="canvas-title">任务画布</span>
            <span class="canvas-sep" aria-hidden="true"></span>
            <span class="canvas-counts">{{ definition.nodes.length }} 节点 · {{ definition.edges.length }} 连线</span>
            <button type="button" class="engine-chip" :class="engineInfo.kind" :title="engineInfo.detail" @click="openConsole('validation')">
              {{ engineInfo.label === '尚未校验' ? '未校验' : engineInfo.label }}
            </button>
          </div>
          <div class="tb-group">
            <button type="button" title="适应画布" @click="fitView({ padding: 0.2, maxZoom: 1, duration: 200 })">⤢ 适应</button>
            <button type="button" title="放大" @click="zoomIn()">＋</button>
            <span class="zoom">{{ zoomPercent }}%</span>
            <button type="button" title="缩小" @click="zoomOut()">－</button>
          </div>
          <div class="tb-group">
            <button type="button" title="撤销 (Ctrl+Z)" :disabled="!history.canUndo()" @click="doUndo">↶</button>
            <button type="button" title="重做 (Ctrl+Shift+Z)" :disabled="!history.canRedo()" @click="doRedo">↷</button>
          </div>
          <div class="tb-group">
            <button type="button" title="自动布局" @click="doAutoLayout">自动布局</button>
            <button type="button" :class="{ active: canvasFullscreen }" title="全屏" @click="canvasFullscreen = !canvasFullscreen">全屏</button>
            <button type="button" title="查看执行路径" @click="openConsole('route')">执行路径</button>
          </div>
        </div>
        <div ref="canvasEl" class="canvas" @drop="onDrop" @dragover.prevent>
          <!-- 不使用 fit-view-on-init：它会在首个节点落入画布时自动 fitView 改变缩放；默认视口即 100% -->
          <VueFlow :id="FLOW_ID" :nodes="vueNodes" :edges="vueEdges" :node-types="nodeTypes" :edge-types="edgeTypes" :default-viewport="{ zoom: 1 }"
                   :min-zoom="0.4" :max-zoom="1.5" :nodes-draggable="canEdit" :nodes-connectable="canEdit" :edges-updatable="canEdit"
                   :delete-key-code="null">
            <Background :gap="20" :size="1" pattern-color="#d6e0ea" />
            <div v-if="!vueNodes.length" class="canvas-empty">从左侧组件库拖拽或点击组件开始编排</div>
          </VueFlow>
          <svg v-if="screenGuides.length" class="orch-guides-overlay" aria-hidden="true">
            <g v-for="(g, idx) in screenGuides" :key="idx">
              <line class="guide-line" :x1="g.sx1" :y1="g.sy1" :x2="g.sx2" :y2="g.sy2" />
              <line v-if="g.gs1 != null && g.axis === 'x'" class="guide-span-line" :x1="g.sx1" :y1="g.gs1" :x2="g.sx1" :y2="g.gs2" />
              <line v-if="g.gs1 != null && g.axis === 'y'" class="guide-span-line" :x1="g.gs1" :y1="g.sy1" :x2="g.gs2" :y2="g.sy1" />
              <rect
                class="guide-badge-rect"
                :x="g.axis === 'x' ? g.badgeX : g.badgeX - g.labelW / 2"
                :y="g.badgeY - 9"
                :width="g.labelW"
                height="18"
                rx="3"
              />
              <text
                class="guide-badge-text"
                :x="g.axis === 'x' ? g.badgeX + g.labelW / 2 : g.badgeX"
                :y="g.badgeY"
                text-anchor="middle"
                dominant-baseline="central"
              >{{ g.label }}</text>
            </g>
          </svg>
        </div>
      </div>
      <aside v-if="selectedNode" class="inspector-panel">
        <OrchInspector :node="selectedNode" :component="selectedComponent" :sources="sources" :variables="definition.variables"
                       :readonly="!canEdit" :source-fields="sourceFields" :target-fields="targetFields" :tables="tables" :tables-loading="tablesLoading"
                       @close="selectedId = null" @test-connection="testConnection" @new-datasource="ElMessage.info('请在数据资产模块新建数据源')" @load-tables="loadTables" @load-fields="loadFields" />
      </aside>
    </div>

    <!-- 运行控制台：按需弹框，不再常驻底部挤压画布 -->
    <el-dialog v-model="consoleOpen" title="运行控制台" width="min(1080px,92vw)"
               class="orch-console-dialog" append-to-body :close-on-click-modal="false">
      <OrchConsole :initial-tab="consoleTab" :show-route="true" :route-edges="routeEdges" :show-validation="true" :issues="issues" :validation-result="validationResult" :engine-label="engineInfo.label" :engine-detail="engineInfo.detail" :mode="mode" :run="runDetail" :logs="consoleLogs" :node-states="consoleNodeStates"
                   :previews="consolePreviews" :run-id="activeRunId" :node-names="nodeNameMap" :busy="runBusy" :can-execute="can('workflow.task.execute')" :can-retry="can('workflow.task.retry')"
                   @stop="stopRun" @refresh="refreshRun" @retry="retryRun" @locate="onConsoleLocate" @download="downloadLogs" />
    </el-dialog>

    <!-- publish dialog -->
    <el-dialog v-model="publishOpen" title="发布版本" width="min(480px,95vw)">
      <el-alert type="info" :closable="false" show-icon title="发布将冻结当前草稿为不可变版本；运行固定使用已发布版本。" />
      <el-form label-position="top" style="margin-top:12px"><el-form-item label="发布说明"><el-input v-model="publishComment" type="textarea" :rows="3" maxlength="500" placeholder="选填" /></el-form-item></el-form>
      <template #footer><el-button @click="publishOpen = false">取消</el-button><el-button type="primary" :loading="publishing" @click="doPublish">发布</el-button></template>
    </el-dialog>

    <!-- run dialog -->
    <el-dialog v-model="runOpen" title="运行已发布版本" width="min(520px,95vw)">
      <el-alert type="warning" :closable="false" show-icon title="真实运行会写入目标数据源，请确认写入幂等性与业务日期。" />
      <el-form label-position="top" style="margin-top:12px">
        <el-form-item label="业务日期"><el-date-picker v-model="runBusinessDate" type="date" value-format="YYYY-MM-DD" :clearable="false" /></el-form-item>
        <el-form-item v-for="v in definition.variables.filter(x => x.valueSource !== 'WATERMARK')" :key="v.name" :label="`${v.name}（${v.type}）`">
          <el-input v-model="runVariables[v.name]" :placeholder="v.description || '运行变量值'" />
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="runOpen = false">取消</el-button><el-button type="primary" :loading="runBusy" @click="confirmRun">运行</el-button></template>
    </el-dialog>

    <!-- version history dialog -->
    <el-dialog v-model="versionsOpen" title="版本历史" width="min(780px,96vw)">
      <el-alert type="info" :closable="false" show-icon title="每次发布生成一个不可变版本；运行固定使用已发布版本。可将历史版本载入草稿重新编辑发布。" style="margin-bottom:12px" />
      <el-table :data="versions" v-loading="versionsLoading" size="small" empty-text="暂无已发布版本" max-height="360">
        <el-table-column label="版本" width="70"><template #default="{ row }">v{{ row.version }}</template></el-table-column>
        <el-table-column label="发布说明" min-width="180" show-overflow-tooltip><template #default="{ row }">{{ row.comment || '—' }}</template></el-table-column>
        <el-table-column prop="publishedBy" label="发布人" width="110" />
        <el-table-column label="发布时间" min-width="160"><template #default="{ row }">{{ row.publishedAt ? String(row.publishedAt).replace('T', ' ').slice(0, 19) : '—' }}</template></el-table-column>
        <el-table-column label="操作" width="150"><template #default="{ row }">
          <el-button link type="primary" size="small" @click="viewVersion(row)">查看</el-button>
          <el-button v-if="can('workflow.task.update')" link type="warning" size="small" @click="restoreVersion(row)">载入草稿</el-button>
        </template></el-table-column>
      </el-table>
    </el-dialog>

    <!-- version preview dialog (read-only) -->
    <el-dialog v-model="previewOpen" :title="`版本 v${previewMeta?.version || ''} 配置（只读）`" width="min(1000px,96vw)" top="6vh">
      <div v-loading="previewLoading">
        <div v-if="previewMeta" class="version-meta">
          <span>发布人 {{ previewMeta.publishedBy || '—' }}</span>
          <span>时间 {{ previewMeta.publishedAt ? String(previewMeta.publishedAt).replace('T', ' ').slice(0, 19) : '—' }}</span>
          <span>说明 {{ previewMeta.comment || '—' }}</span>
          <span class="version-hint">点击画布节点查看配置</span>
        </div>
        <div class="version-preview-body">
          <div class="version-canvas">
            <VueFlow id="orch-version-preview" :nodes="previewNodes" :edges="previewEdges" :node-types="nodeTypes" :edge-types="edgeTypes"
                     :nodes-draggable="false" :nodes-connectable="false" :edges-updatable="false" :delete-key-code="null"
                     :zoom-on-scroll="false" fit-view-on-init :default-viewport="{ zoom: 0.8 }">
              <Background :gap="20" :size="1" pattern-color="#d6e0ea" />
            </VueFlow>
          </div>
          <div v-if="previewSelectedNode" class="version-inspector">
            <OrchInspector :node="previewSelectedNode" :component="previewSelectedComponent" :sources="sources"
                           :variables="previewDef?.variables || []" :readonly="true"
                           :source-fields="[]" :target-fields="[]" :tables="[]" @close="previewSelectedId = null" />
          </div>
        </div>
        <el-table :data="previewNodeSummary" size="small" max-height="200" empty-text="无节点" style="margin-top:12px">
          <el-table-column prop="name" label="节点" min-width="140" />
          <el-table-column prop="type" label="组件" width="140" />
          <el-table-column prop="summary" label="配置摘要" min-width="240" show-overflow-tooltip />
        </el-table>
      </div>
    </el-dialog>

    <!-- task info dialog -->
    <el-dialog v-model="infoOpen" title="任务信息" width="min(480px,95vw)">
      <el-form label-position="top">
        <el-form-item label="任务名称" required><el-input v-model="infoForm.name" maxlength="160" placeholder="任务名称" /></el-form-item>
        <el-form-item label="所属目录"><el-select v-model="infoForm.directoryId" clearable placeholder="未分类"><el-option v-for="o in directoryOptions" :key="o.id" :label="o.label" :value="o.id" /></el-select></el-form-item>
        <el-form-item label="描述"><el-input v-model="infoForm.description" type="textarea" :rows="3" maxlength="500" placeholder="选填" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="infoOpen = false">取消</el-button><el-button type="primary" :loading="infoBusy" @click="saveInfo">保存</el-button></template>
    </el-dialog>

    <OrchScheduleDialog v-model="scheduleOpen" :task-id="props.taskId" @saved="onScheduleSaved" />
  </section>
</template>

<style scoped>
.orch-editor{display:flex;flex-direction:column;gap:10px;height:calc(100vh - 180px);min-height:560px}
.editor-header{min-height:48px;padding:6px 12px;background:#fff;border:1px solid #e5ecf3;border-radius:8px;display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.header-left{display:flex;align-items:center;gap:8px;min-width:0;flex-wrap:wrap}
.title-group{display:flex;align-items:center;gap:2px;min-width:0}
.task-name{font-size:15px;font-weight:600;color:#24344d;max-width:280px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.info-edit-btn{width:24px;height:24px;display:grid;place-items:center;border:0;background:transparent;color:#9aa4b2;font-size:14px;cursor:pointer;border-radius:5px;line-height:1;opacity:.65;transition:background .15s,color .15s,opacity .15s}
.title-group:hover .info-edit-btn,.info-edit-btn:focus-visible{opacity:1}
.info-edit-btn:hover{background:#eff6ff;color:#2575e6}
.h-sep{width:1px;height:16px;background:#e5ecf3;flex:none}
.status-pill{display:inline-flex;align-items:center;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:500;line-height:18px;border:1px solid transparent}
.status-pill.draft{background:#f3f5f8;color:#64748b;border-color:#e4e9f0}
.status-pill.published{background:#ebf8f0;color:#2c876a;border-color:#cbead7}
.dirty-pill{display:inline-flex;align-items:center;gap:5px;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:500;line-height:18px;background:#fef6e8;color:#b86e00;border:1px solid #f5dfb4}
.dirty-dot{width:6px;height:6px;border-radius:50%;background:#d98a2b;flex:none}
.header-actions{display:flex;align-items:center;gap:6px;flex-wrap:wrap}
.action-group{display:flex;align-items:center;gap:4px}
.action-group.authoring{gap:2px}
.action-group.execution{gap:6px}
.action-group.tools{gap:6px}
.h-icon{width:14px;height:14px;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round;flex:none}
.h-icon.play-fill{fill:currentColor;stroke:none;width:12px;height:12px}
.h-icon.spin{animation:btn-spin .9s linear infinite}
.icon-btn{width:28px;height:28px;display:grid;place-items:center;border:1px solid transparent;border-radius:6px;background:transparent;color:#5a6b82;cursor:pointer;transition:background .15s,border-color .15s,color .15s}
.icon-btn:hover:not(:disabled){background:#f1f5f9;color:#24344d}
.more-btn{width:32px;height:32px}
.more-btn:hover:not(:disabled){border-color:#dce4ed}
.quiet-btn{height:32px;padding:0 10px;border:0;border-radius:6px;background:transparent;color:#475569;font-size:13px;font-weight:500;display:inline-flex;align-items:center;gap:6px;cursor:pointer;transition:background .15s,color .15s}
.quiet-btn:hover:not(:disabled){background:#f1f5f9;color:#24344d}
.quiet-btn:disabled{opacity:.4;cursor:not-allowed}
.save-dirty-dot{width:6px;height:6px;border-radius:50%;background:#d98a2b;flex:none}
.run-split{display:inline-flex;align-items:stretch}
.run-main{height:32px;padding:0 10px 0 12px;border:0;border-radius:6px 0 0 6px;background:#2575e6;color:#fff;font-size:13px;font-weight:600;display:inline-flex;align-items:center;gap:6px;cursor:pointer;transition:background .15s}
.run-main:hover:not(:disabled){background:#1e66cc}
.run-main:disabled{opacity:.45;cursor:not-allowed}
.run-caret{height:32px;padding:0 6px;border:0;border-left:1px solid rgba(255,255,255,.26);border-radius:0 6px 6px 0;background:#2575e6;color:#fff;display:inline-flex;align-items:center;cursor:pointer;transition:background .15s}
.run-caret:hover:not(:disabled){background:#1e66cc}
.run-caret:disabled{opacity:.45;cursor:not-allowed}
.schedule-btn{height:32px;padding:0 10px;border:1px solid #d2dfee;border-radius:6px;background:#f6f9fd;color:#24344d;font-size:13px;font-weight:500;display:inline-flex;align-items:center;gap:6px;cursor:pointer;transition:background .15s,border-color .15s,color .15s}
.schedule-btn:hover:not(:disabled){border-color:#2575e6;color:#2575e6}
.schedule-btn.is-enabled{background:#ecf8f2;border-color:#bde5d0;color:#1f7a53}
.schedule-btn.is-enabled:hover:not(:disabled){background:#e1f4ea;border-color:#9dd7b9;color:#166542}
.schedule-btn.is-paused{background:#f8f9fb;border-color:#dce4ed;color:#64748b}
.schedule-btn.is-paused:hover:not(:disabled){border-color:#b8c4d4;color:#33415c}
.schedule-btn:disabled{opacity:.45;cursor:not-allowed}
.schedule-dot{width:6px;height:6px;border-radius:50%;flex:none;background:#2f9e57}
.schedule-btn.is-paused .schedule-dot{background:#d98a2b}
.console-btn{height:32px;padding:0 10px;border:1px solid #dce4ed;border-radius:6px;background:#fff;color:#33415c;font-size:13px;font-weight:500;display:inline-flex;align-items:center;gap:6px;cursor:pointer;transition:border-color .15s,background .15s,color .15s}
.console-btn:hover{border-color:#b3d4fc;background:#f5f9ff;color:#2575e6}
.console-state{font-size:11px;font-weight:400;color:#76899e;padding-left:6px;border-left:1px solid #e5ecf3}
.icon-btn:focus-visible,.info-edit-btn:focus-visible,.quiet-btn:focus-visible,.run-main:focus-visible,.run-caret:focus-visible,.schedule-btn:focus-visible,.console-btn:focus-visible,.engine-chip:focus-visible{outline:2px solid #2575e6;outline-offset:1px}
.version-meta{display:flex;gap:18px;flex-wrap:wrap;font-size:12px;color:#5a6b82;margin-bottom:10px}
.version-hint{color:#9aa4b2}
.version-preview-body{display:flex;gap:12px;align-items:stretch}
.version-canvas{flex:1;min-width:0;height:420px;border:1px solid var(--el-border-color-lighter);border-radius:8px;background:#f8fafc;overflow:hidden}
.version-inspector{flex:0 0 340px;height:420px;border:1px solid var(--el-border-color-lighter);border-radius:8px;overflow:hidden}
.editor-body{flex:1;display:flex;gap:12px;min-height:0}
.canvas-wrap{flex:1;display:flex;flex-direction:column;min-width:0;min-height:0;background:#fff;border:1px solid var(--el-border-color-lighter);border-radius:8px;overflow:hidden}
/* 低于 Element Plus 弹层基准(2000+)，保证全屏画布上仍能打开控制台弹框/确认框 */
.canvas-wrap.canvas-full{position:fixed;inset:16px;z-index:1900;box-shadow:0 12px 48px rgba(0,0,0,.25)}
.canvas-toolbar{display:flex;align-items:center;gap:8px;padding:5px 10px;border-bottom:1px solid var(--el-border-color-lighter);flex-wrap:wrap}
.canvas-meta{display:flex;align-items:center;gap:8px;margin-right:auto;min-width:0;flex-wrap:wrap}
.canvas-title{font-size:12px;font-weight:600;color:#344b66}
.canvas-sep{width:1px;height:13px;background:#e5ecf3;flex:none}
.canvas-counts{font-size:12px;color:#76899e}
.engine-chip{border:0;border-radius:999px;padding:2px 8px;font-size:11px;font-weight:500;line-height:16px;cursor:pointer;transition:opacity .15s}
.engine-chip:hover{opacity:.85}
.engine-chip.camel{color:#2c876a;background:#ebf8f0}
.engine-chip.unknown{color:#64748b;background:#eff3f7}
.tb-group{display:flex;align-items:center;gap:4px}
.tb-group button{border:1px solid var(--el-border-color-lighter);background:#fff;border-radius:5px;padding:3px 9px;font-size:12px;color:#5a6b82;cursor:pointer}
.tb-group button:hover:not(:disabled){color:var(--el-color-primary);border-color:var(--el-color-primary)}
.tb-group button.active{color:var(--el-color-primary);border-color:var(--el-color-primary);background:#ecf5ff}
.tb-group button:disabled{opacity:.45;cursor:not-allowed}
.zoom{font-size:12px;color:#8a94a6;min-width:42px;text-align:center}
.canvas{flex:1;min-height:0;position:relative;background:#f8fafc}
.orch-guides-overlay{position:absolute;inset:0;width:100%;height:100%;pointer-events:none;z-index:12;overflow:hidden}
.guide-line{fill:none;stroke:#2575e6;stroke-width:1.25;stroke-dasharray:4 3}
.guide-span-line{fill:none;stroke:#2575e6;stroke-width:1;opacity:.72}
.guide-badge-rect{fill:#2575e6}
.guide-badge-text{font-size:10.5px;font-weight:600;fill:#fff}
.canvas-empty{position:absolute;top:45%;left:0;right:0;text-align:center;color:#9aa4b2;pointer-events:none;font-size:13px}
.console-dot{width:7px;height:7px;border-radius:50%;flex:none;background:#c3c9d1}
.console-dot.running{background:#2f7fd1;animation:console-pulse 1.2s ease-in-out infinite}
.console-dot.success{background:#2f9e57}
.console-dot.danger{background:#e05656}
.console-dot.test{background:#8250df}
@keyframes console-pulse{0%,100%{opacity:1}50%{opacity:.35}}
@keyframes btn-spin{to{transform:rotate(360deg)}}
@media (prefers-reduced-motion: reduce){.console-dot.running,.h-icon.spin{animation:none}}
.inspector-panel{flex:0 0 350px;min-width:0;min-height:0;background:#fff;border:1px solid var(--el-border-color-lighter);border-radius:8px;overflow:hidden}
@media(max-width:1400px){.canvas-toolbar{gap:6px}.tb-group button{padding:3px 7px}}
@media(max-width:1300px){.inspector-panel{flex-basis:310px}}
@media(max-width:1100px){.header-actions{margin-left:auto}}
@media(max-width:900px){.editor-body{flex-direction:column;overflow:auto}.canvas-wrap{flex:none;min-height:580px}.inspector-panel{flex:none;min-height:320px;max-height:460px}}
</style>

<style>
/* 顶栏下拉菜单（挂载到 body，需非 scoped 样式） */
.orch-header-dropdown .el-dropdown-menu__item{padding:7px 12px;line-height:1.35}
.run-menu-item{display:flex;align-items:flex-start;gap:10px;padding:2px 0;min-width:196px}
.run-menu-text{display:flex;flex-direction:column;gap:2px}
.run-menu-title{font-size:12px;font-weight:600;color:#24344d}
.run-menu-desc{font-size:11px;color:#8a94a6}
.more-menu-item{display:flex;align-items:center;gap:8px;font-size:12px;color:#24344d;min-width:128px}
.orch-header-dropdown .menu-icon{width:14px;height:14px;flex:none;fill:none;stroke:#5a6b82;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round;margin-top:1px}
.orch-header-dropdown .menu-icon.primary{fill:#2575e6;stroke:none;width:12px;height:12px;margin-top:2px}
.more-menu-item .menu-icon{margin-top:0}
/* 步骤引导（driver.js 挂载到 body，需全局样式） */
.orch-guide-popover{font-family:"PingFang SC","Microsoft YaHei",sans-serif;border-radius:10px;box-shadow:0 12px 40px rgba(20,40,70,.22);max-width:340px}
.orch-guide-popover .driver-popover-title{font-size:15px;font-weight:600;color:#24344d}
.orch-guide-popover .driver-popover-description{font-size:13px;color:#5a6b82;line-height:1.7;margin-top:6px}
.orch-guide-popover .driver-popover-footer{display:flex;align-items:center;gap:10px;margin-top:14px}
.orch-guide-popover .driver-popover-progress-text{font-size:12px;color:#9aa4b2}
.orch-guide-popover .driver-popover-navigation-btns{gap:6px}
.orch-guide-popover .driver-popover-navigation-btns button{border-radius:6px;font-size:13px;padding:5px 12px;text-shadow:none}
.orch-guide-popover .driver-popover-prev-btn{background:#fff;border:1px solid #dce4ed;color:#5a6b82}
.orch-guide-popover .driver-popover-next-btn{background:#2f7fd1;border:1px solid #2f7fd1;color:#fff}
.orch-guide-popover .driver-popover-close-btn{color:#9aa4b2}
.orch-guide-optout{display:flex;align-items:center;gap:5px;font-size:12px;color:#8a94a6;cursor:pointer;margin-right:auto;user-select:none;white-space:nowrap}
.orch-guide-optout input{accent-color:#2f7fd1;cursor:pointer;margin:0}
</style>
