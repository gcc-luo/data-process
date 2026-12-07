<script setup>
import { computed, inject, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import '../directory-panel.css'
import { askdataChatApi } from './askdata-api.js'
import AskDataChartRenderer from './AskDataChartRenderer.vue'

const canPermission = inject('canPermission', () => false)

const ITEM_TYPE_META = Object.freeze({
  TERM: { label: '业务术语', type: 'primary' },
  SQL_EXAMPLE: { label: 'SQL 样例', type: 'success' },
  RULE: { label: '业务规则', type: 'warning' },
  DOCUMENT: { label: '参考文档', type: 'info' },
})

const SAMPLE_QUESTIONS = [
  '最近 30 天各业务维度核心指标趋势如何？',
  '按分类汇总排名前 10 的明细及占比是多少？',
  '本月与上月关键业务指标对比变化情况如何？',
  '统计不同状态的数据分布数量与总金额',
  '查看最新 20 条关键业务明细记录',
]

const sessions = ref([])
const sessionsLoading = ref(false)
const sessionKeyword = ref('')
const selectedSessionId = ref(null)

const targetsLoaded = ref(false)
const targetsCatalog = ref({
  datasets: [],
  dataSources: [],
  chatModels: [],
})

const targetType = ref('BI_DATASET')
const targetId = ref(null)
const selectedTables = ref([])
const selectedModelId = ref(null)
const sourceTables = ref([])
const tablesLoading = ref(false)

const messages = ref([])
const messagesLoading = ref(false)
const draftQuestion = ref('')
const isComposing = ref(false)
const streaming = ref(false)
const exportingMessageId = ref(null)
const feedbackSubmittingId = ref(null)

const messageStreamRef = ref(null)
let activeAbortController = null
let syncingContext = false

const canUseChat = computed(() => canPermission('askdata.chat.use'))
const canExportChat = computed(() => canPermission('askdata.chat.export'))

const datasetOptions = computed(() => {
  const flatNodes = targetsCatalog.value.datasets || []
  const byId = new Map()
  for (const node of flatNodes) {
    byId.set(node.id, node)
  }
  const options = []
  const seen = new Set()
  for (const node of flatNodes) {
    if (node.nodeType !== 'DATASET' || node.datasetId == null || seen.has(node.datasetId)) {
      continue
    }
    seen.add(node.datasetId)
    const pathParts = [node.name]
    const visited = new Set([node.id])
    let curParentId = node.parentId
    while (curParentId != null && !visited.has(curParentId)) {
      visited.add(curParentId)
      const parent = byId.get(curParentId)
      if (!parent) break
      if (parent.name) pathParts.unshift(parent.name)
      curParentId = parent.parentId
    }
    options.push({
      id: node.datasetId,
      name: node.name,
      label: pathParts.join(' / '),
    })
  }
  return options
})

const dataSourceOptions = computed(() => {
  const seen = new Set()
  const options = []
  for (const src of targetsCatalog.value.dataSources || []) {
    if (seen.has(src.id)) continue
    seen.add(src.id)
    options.push({
      id: src.id,
      name: src.name,
      type: src.type,
      database: src.database,
      label: src.database ? `${src.name} (${src.database})` : src.name,
    })
  }
  return options
})

const chatModelOptions = computed(() => targetsCatalog.value.chatModels || [])

const datasetById = computed(() => {
  const map = new Map()
  for (const ds of datasetOptions.value) {
    map.set(ds.id, ds)
  }
  return map
})

const dataSourceById = computed(() => {
  const map = new Map()
  for (const src of dataSourceOptions.value) {
    map.set(src.id, src)
  }
  return map
})

const currentTargetSummary = computed(() => {
  if (!targetId.value) {
    return targetType.value === 'BI_DATASET' ? '尚未选择 BI 数据集' : '尚未选择数据源'
  }
  if (targetType.value === 'BI_DATASET') {
    const ds = datasetById.value.get(targetId.value)
    return ds ? `BI 数据集：${ds.label}` : `BI 数据集 #${targetId.value}`
  }
  const src = dataSourceById.value.get(targetId.value)
  const base = src ? `数据源：${src.label}` : `数据源 #${targetId.value}`
  if (selectedTables.value.length > 0) {
    return `${base} · 已选 ${selectedTables.value.length} 张表`
  }
  return `${base} · 全部表（建议按需限定表范围）`
})

const latestUsageSummary = computed(() => {
  for (let i = messages.value.length - 1; i >= 0; i--) {
    const turn = messages.value[i]
    if (!turn.streaming && (turn.promptTokens || turn.completionTokens || turn.totalMs)) {
      return {
        promptTokens: turn.promptTokens || 0,
        completionTokens: turn.completionTokens || 0,
        totalMs: turn.totalMs || 0,
      }
    }
  }
  return null
})

const canSend = computed(() => (
  canUseChat.value
  && !streaming.value
  && Boolean(draftQuestion.value.trim())
  && targetId.value != null
))

function parseDateTime(value) {
  if (!value) return null
  const normalized = String(value).trim().replace(' ', 'T')
  const dt = new Date(normalized)
  return Number.isNaN(dt.getTime()) ? null : dt
}

function formatSessionTime(value) {
  const dt = parseDateTime(value)
  if (!dt) return ''
  const now = new Date()
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const pad = n => String(n).padStart(2, '0')
  const hhmm = `${pad(dt.getHours())}:${pad(dt.getMinutes())}`
  if (dt.getTime() >= todayStart) {
    return hhmm
  }
  if (dt.getFullYear() === now.getFullYear()) {
    return `${pad(dt.getMonth() + 1)}-${pad(dt.getDate())}`
  }
  return `${dt.getFullYear()}-${pad(dt.getMonth() + 1)}-${pad(dt.getDate())}`
}

function resolveSessionTargetLabel(session) {
  if (!session) return ''
  if (session.targetType === 'BI_DATASET') {
    const ds = datasetById.value.get(session.targetId)
    return ds ? `数据集 · ${ds.name}` : `数据集 #${session.targetId}`
  }
  const src = dataSourceById.value.get(session.targetId)
  const name = src ? src.name : `数据源 #${session.targetId}`
  const tableCount = Array.isArray(session.tables) ? session.tables.length : 0
  return tableCount > 0 ? `数据源 · ${name} (${tableCount}表)` : `数据源 · ${name}`
}

const filteredSessions = computed(() => {
  const kw = sessionKeyword.value.trim().toLowerCase()
  if (!kw) return sessions.value
  return sessions.value.filter(session => {
    const title = (session.title || '').toLowerCase()
    const targetLabel = resolveSessionTargetLabel(session).toLowerCase()
    return title.includes(kw) || targetLabel.includes(kw)
  })
})

const groupedSessions = computed(() => {
  const now = new Date()
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const sevenDaysStart = todayStart - 6 * 24 * 60 * 60 * 1000

  const today = []
  const recent = []
  const earlier = []

  for (const session of filteredSessions.value) {
    const dt = parseDateTime(session.updatedAt || session.createdAt)
    const ms = dt ? dt.getTime() : 0
    if (ms >= todayStart) {
      today.push(session)
    } else if (ms >= sevenDaysStart) {
      recent.push(session)
    } else {
      earlier.push(session)
    }
  }

  const groups = []
  if (today.length) groups.push({ key: 'today', label: '今天', items: today })
  if (recent.length) groups.push({ key: 'recent', label: '近 7 天', items: recent })
  if (earlier.length) groups.push({ key: 'earlier', label: '更早', items: earlier })
  return groups
})

function formatScore(val) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return '-'
  return Number(val).toFixed(3)
}

function itemTypeMeta(type) {
  return ITEM_TYPE_META[type] || { label: type || '知识', type: 'info' }
}

function hasTurnResult(turn) {
  const cols = turn?.resultPreview?.columns
  const rows = turn?.resultPreview?.rows
  return (Array.isArray(cols) && cols.length > 0) || (Array.isArray(rows) && rows.length > 0)
}

function mapMessageToTurn(msg) {
  const hasError = msg.status === 'BLOCKED' || msg.status === 'SQL_ERROR' || msg.status === 'LLM_ERROR'
  return {
    localKey: `msg-${msg.id}`,
    id: msg.id,
    question: msg.question || '',
    rewrittenQuestion: msg.rewrittenQuestion || '',
    retrievedChunks: Array.isArray(msg.retrievedChunks) ? msg.retrievedChunks : [],
    vectorDegraded: false,
    rerankDegraded: false,
    degradeReason: '',
    ragMs: msg.ragMs || 0,
    llmMs: msg.llmMs || 0,
    sqlMs: msg.sqlMs || 0,
    totalMs: msg.totalMs || 0,
    rowCount: msg.rowCount ?? 0,
    promptTokens: msg.promptTokens || 0,
    completionTokens: msg.completionTokens || 0,
    generatedSql: msg.generatedSql || '',
    retriedSql: msg.retriedSql || '',
    sqlBlocked: msg.status === 'BLOCKED',
    chartSpec: msg.chartSpec || null,
    resultPreview: msg.resultPreview || null,
    answerSummary: msg.answerSummary || '',
    followupQuestions: Array.isArray(msg.followupQuestions) ? msg.followupQuestions : [],
    status: msg.status || 'SUCCESS',
    errorMessage: msg.errorMessage || '',
    feedback: msg.feedback || null,
    feedbackNote: msg.feedbackNote || '',
    streaming: false,
    stage: '',
    stageLabel: '',
    thinkingExpanded: hasError,
    userToggledThinking: false,
  }
}

function thinkingSummaryText(turn) {
  if (turn.streaming) {
    return turn.stageLabel || '正在分析问题...'
  }
  if (turn.status === 'BLOCKED') {
    return `安全拦截 · 耗时 ${turn.totalMs || turn.ragMs || 0}ms`
  }
  if (turn.status === 'SQL_ERROR' || turn.status === 'LLM_ERROR') {
    return `执行异常 · 耗时 ${turn.totalMs || 0}ms`
  }
  if (turn.status === 'ABORTED') {
    return '已停止生成'
  }
  const chunkCount = Array.isArray(turn.retrievedChunks) ? turn.retrievedChunks.length : 0
  return `召回 ${chunkCount} 条知识 · 耗时 ${turn.totalMs || 0}ms · 返回 ${turn.rowCount ?? 0} 行`
}

function statusAlertType(status) {
  if (status === 'SQL_ERROR') return 'warning'
  if (status === 'ABORTED') return 'info'
  return 'error'
}

function statusAlertTitle(status) {
  if (status === 'BLOCKED') return '安全护栏已拦截不合规 SQL'
  if (status === 'SQL_ERROR') return 'SQL 执行失败'
  if (status === 'ABORTED') return '已停止本次生成'
  return '智能问数处理异常'
}

function scrollToBottom(force = false) {
  const el = messageStreamRef.value
  if (!el) return
  if (force || el.scrollHeight - el.scrollTop - el.clientHeight < 180) {
    el.scrollTop = el.scrollHeight
  }
}

function ensureDefaultTargetSelected() {
  if (targetType.value === 'BI_DATASET') {
    const valid = targetId.value != null && datasetById.value.has(targetId.value)
    if (!valid) {
      if (datasetOptions.value.length > 0) {
        targetId.value = datasetOptions.value[0].id
      } else if (dataSourceOptions.value.length > 0) {
        targetType.value = 'DATA_SOURCE'
        targetId.value = dataSourceOptions.value[0].id
        void loadSourceTables(targetId.value)
      } else {
        targetId.value = null
      }
    }
  } else {
    const valid = targetId.value != null && dataSourceById.value.has(targetId.value)
    if (!valid) {
      if (dataSourceOptions.value.length > 0) {
        targetId.value = dataSourceOptions.value[0].id
        void loadSourceTables(targetId.value)
      } else {
        targetId.value = null
      }
    }
  }
}

async function loadTargets() {
  try {
    const res = await askdataChatApi.targets()
    targetsCatalog.value = {
      datasets: Array.isArray(res?.datasets) ? res.datasets : [],
      dataSources: Array.isArray(res?.dataSources) ? res.dataSources : [],
      chatModels: Array.isArray(res?.chatModels)
        ? res.chatModels
        : (Array.isArray(res?.models) ? res.models : []),
    }
    targetsLoaded.value = true
    if (selectedSessionId.value == null && targetId.value == null) {
      ensureDefaultTargetSelected()
    }
  } catch (e) {
    ElMessage.error(e.message || '加载问数目标与模型列表失败')
  }
}

async function loadSourceTables(sourceId) {
  if (!sourceId) {
    sourceTables.value = []
    return
  }
  tablesLoading.value = true
  try {
    const rows = await askdataChatApi.sourceTables(sourceId)
    if (targetId.value === sourceId && targetType.value === 'DATA_SOURCE') {
      sourceTables.value = Array.isArray(rows) ? rows : []
    }
  } catch (e) {
    sourceTables.value = []
    ElMessage.error(e.message || '读取数据源表结构失败')
  } finally {
    tablesLoading.value = false
  }
}

async function loadSessions(silent = false) {
  if (!silent) sessionsLoading.value = true
  try {
    const rows = await askdataChatApi.listSessions()
    sessions.value = Array.isArray(rows) ? rows : []
  } catch (e) {
    if (!silent) {
      ElMessage.error(e.message || '加载历史会话失败')
    }
  } finally {
    if (!silent) sessionsLoading.value = false
  }
}

async function selectSession(session) {
  if (!session || session.id === selectedSessionId.value) return
  if (streaming.value) {
    ElMessage.warning('当前正在生成回答，请先停止生成后再切换会话')
    return
  }
  selectedSessionId.value = session.id
  syncingContext = true
  try {
    targetType.value = session.targetType || 'BI_DATASET'
    targetId.value = session.targetId ?? null
    selectedTables.value = Array.isArray(session.tables) ? [...session.tables] : []
    selectedModelId.value = session.modelId ?? null
  } finally {
    syncingContext = false
  }

  if (targetType.value === 'DATA_SOURCE' && targetId.value != null) {
    void loadSourceTables(targetId.value)
  } else {
    sourceTables.value = []
  }

  messagesLoading.value = true
  try {
    const rows = await askdataChatApi.listMessages(session.id)
    messages.value = Array.isArray(rows) ? rows.map(mapMessageToTurn) : []
    await nextTick()
    scrollToBottom(true)
  } catch (e) {
    messages.value = []
    ElMessage.error(e.message || '加载会话记录失败')
  } finally {
    messagesLoading.value = false
  }
}

function startNewSession() {
  if (streaming.value) {
    ElMessage.warning('当前正在生成回答，请先停止生成')
    return
  }
  selectedSessionId.value = null
  messages.value = []
  if (targetId.value == null) {
    ensureDefaultTargetSelected()
  }
}

async function syncActiveSessionContext() {
  if (syncingContext || selectedSessionId.value == null || targetId.value == null || !canUseChat.value) {
    return
  }
  try {
    const updated = await askdataChatApi.updateSession(selectedSessionId.value, {
      targetType: targetType.value,
      targetId: targetId.value,
      tables: targetType.value === 'DATA_SOURCE' ? selectedTables.value : [],
      modelId: selectedModelId.value,
    })
    if (updated?.id) {
      const idx = sessions.value.findIndex(s => s.id === updated.id)
      if (idx >= 0) {
        sessions.value.splice(idx, 1, updated)
      }
    }
  } catch {
    // Non-blocking context sync; next stream request carries explicit context.
  }
}

function handleTargetTypeChange(nextType) {
  if (streaming.value) return
  targetType.value = nextType
  selectedTables.value = []
  sourceTables.value = []
  if (nextType === 'BI_DATASET') {
    targetId.value = datasetOptions.value[0]?.id ?? null
  } else {
    targetId.value = dataSourceOptions.value[0]?.id ?? null
    if (targetId.value != null) {
      void loadSourceTables(targetId.value)
    }
  }
  void syncActiveSessionContext()
}

function handleTargetIdChange(nextId) {
  if (streaming.value) return
  targetId.value = nextId ?? null
  selectedTables.value = []
  if (targetType.value === 'DATA_SOURCE') {
    void loadSourceTables(targetId.value)
  } else {
    sourceTables.value = []
  }
  void syncActiveSessionContext()
}

function handleTablesChange() {
  void syncActiveSessionContext()
}

function handleModelChange(nextModelId) {
  selectedModelId.value = nextModelId ?? null
  void syncActiveSessionContext()
}

async function handleRenameSession(session) {
  if (!canUseChat.value) return
  if (streaming.value) {
    ElMessage.warning('正在生成回答，请先停止生成后再操作会话')
    return
  }
  let result
  try {
    result = await ElMessageBox.prompt('请输入新的会话名称', '重命名会话', {
      inputValue: session.title || '',
      inputPlaceholder: '请输入会话名称',
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      inputValidator: val => {
        if (!val || !val.trim()) return '会话名称不能为空'
        if (val.trim().length > 120) return '会话名称不能超过 120 个字符'
        return true
      },
    })
  } catch {
    return
  }
  const title = result?.value?.trim()
  if (!title) return
  try {
    const updated = await askdataChatApi.updateSession(session.id, {
      title,
      modelId: session.modelId ?? null,
    })
    const idx = sessions.value.findIndex(s => s.id === session.id)
    if (idx >= 0 && updated) {
      sessions.value.splice(idx, 1, updated)
    }
    ElMessage.success('会话名称已更新')
  } catch (e) {
    ElMessage.error(e.message || '重命名会话失败')
  }
}

async function handleDeleteSession(session) {
  if (!canUseChat.value) return
  if (streaming.value) {
    ElMessage.warning('正在生成回答，请先停止生成后再操作会话')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定删除会话「${session.title}」吗？删除后该会话下的历史问答记录也将一并清除。`,
      '删除会话',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  try {
    await askdataChatApi.deleteSession(session.id)
    sessions.value = sessions.value.filter(s => s.id !== session.id)
    if (selectedSessionId.value === session.id) {
      selectedSessionId.value = null
      messages.value = []
    }
    ElMessage.success('会话已删除')
  } catch (e) {
    ElMessage.error(e.message || '删除会话失败')
  }
}

function toggleThinking(turn) {
  turn.thinkingExpanded = !turn.thinkingExpanded
  turn.userToggledThinking = true
}

function applySseEvent(turn, eventName, data) {
  if (eventName === 'session' && data && typeof data === 'object') {
    selectedSessionId.value = data.id
    const idx = sessions.value.findIndex(s => s.id === data.id)
    if (idx >= 0) {
      sessions.value.splice(idx, 1, data)
    } else {
      sessions.value.unshift(data)
    }
    return
  }
  if (eventName === 'stage' && data && typeof data === 'object') {
    turn.stage = data.stage || ''
    turn.stageLabel = data.label || ''
    return
  }
  if (eventName === 'retrieval' && data && typeof data === 'object') {
    turn.retrievedChunks = Array.isArray(data.chunks) ? data.chunks : []
    turn.vectorDegraded = Boolean(data.vectorDegraded)
    turn.rerankDegraded = Boolean(data.rerankDegraded)
    turn.degradeReason = data.degradeReason || ''
    turn.ragMs = Number(data.latencyMs || 0)
    return
  }
  if (eventName === 'sql' && data && typeof data === 'object') {
    if (data.retried) {
      turn.retriedSql = data.sql || ''
    } else {
      turn.generatedSql = data.sql || ''
    }
    turn.sqlBlocked = Boolean(data.blocked)
    return
  }
  if (eventName === 'result' && data && typeof data === 'object') {
    turn.resultPreview = {
      columns: Array.isArray(data.columns) ? data.columns : [],
      rows: Array.isArray(data.rows) ? data.rows : [],
    }
    turn.rowCount = Number(data.rowCount ?? data.rows?.length ?? 0)
    turn.sqlMs = Number(data.executionMs ?? data.sqlMs ?? 0)
    turn.chartSpec = data.chartSpec || null
    void nextTick(() => scrollToBottom())
    return
  }
  if (eventName === 'delta' && data && typeof data === 'object') {
    turn.answerSummary += data.text || ''
    void nextTick(() => scrollToBottom())
    return
  }
  if (eventName === 'error' && data && typeof data === 'object') {
    if (data.code) turn.status = data.code
    turn.errorMessage = data.message || '请求处理失败'
    return
  }
  if (eventName === 'done' && data && typeof data === 'object') {
    const mapped = mapMessageToTurn(data)
    const userToggled = turn.userToggledThinking
    const currentExpanded = turn.thinkingExpanded
    const preservedDegraded = {
      vectorDegraded: turn.vectorDegraded,
      rerankDegraded: turn.rerankDegraded,
      degradeReason: turn.degradeReason,
    }
    Object.assign(turn, mapped, preservedDegraded)
    if (userToggled) {
      turn.thinkingExpanded = currentExpanded
      turn.userToggledThinking = true
    }
    turn.streaming = false
  }
}

async function askQuestion(questionText) {
  const question = String(questionText || '').trim()
  if (!question) return
  if (!canUseChat.value) {
    ElMessage.warning('当前账号没有智能问数使用权限')
    return
  }
  if (streaming.value) {
    ElMessage.warning('当前正在生成回答，请等待完成或先停止生成')
    return
  }
  if (targetId.value == null) {
    ElMessage.warning(
      targetType.value === 'BI_DATASET' ? '请先选择一个 BI 数据集' : '请先选择一个数据源',
    )
    return
  }

  const turn = ref({
    localKey: `live-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
    id: null,
    question,
    rewrittenQuestion: '',
    retrievedChunks: [],
    vectorDegraded: false,
    rerankDegraded: false,
    degradeReason: '',
    ragMs: 0,
    llmMs: 0,
    sqlMs: 0,
    totalMs: 0,
    rowCount: 0,
    promptTokens: 0,
    completionTokens: 0,
    generatedSql: '',
    retriedSql: '',
    sqlBlocked: false,
    chartSpec: null,
    resultPreview: null,
    answerSummary: '',
    followupQuestions: [],
    status: '',
    errorMessage: '',
    feedback: null,
    feedbackNote: '',
    streaming: true,
    stage: 'rewriting',
    stageLabel: '正在连接分析引擎...',
    thinkingExpanded: true,
    userToggledThinking: false,
  })

  messages.value.push(turn.value)
  const reactiveTurn = messages.value[messages.value.length - 1]
  draftQuestion.value = ''
  streaming.value = true

  await nextTick()
  scrollToBottom(true)

  const controller = new AbortController()
  activeAbortController = controller

  const payload = {
    sessionId: selectedSessionId.value,
    question,
    targetType: targetType.value,
    targetId: targetId.value,
    tables: targetType.value === 'DATA_SOURCE' ? selectedTables.value : [],
    modelId: selectedModelId.value,
  }

  try {
    await askdataChatApi.stream(payload, {
      signal: controller.signal,
      onEvent: (eventName, data) => {
        applySseEvent(reactiveTurn, eventName, data)
      },
    })
    if (reactiveTurn.streaming) {
      reactiveTurn.streaming = false
      reactiveTurn.stage = ''
      if (!reactiveTurn.status) {
        reactiveTurn.status = reactiveTurn.errorMessage ? 'LLM_ERROR' : 'SUCCESS'
      }
    }
    void loadSessions(true)
  } catch (err) {
    reactiveTurn.streaming = false
    reactiveTurn.stage = ''
    if (err?.name === 'AbortError') {
      reactiveTurn.stageLabel = '已停止生成'
      if (!reactiveTurn.status) {
        reactiveTurn.status = 'ABORTED'
      }
      if (!reactiveTurn.errorMessage && !reactiveTurn.answerSummary) {
        reactiveTurn.errorMessage = '已手动停止生成'
      }
    } else {
      reactiveTurn.status = reactiveTurn.status || 'LLM_ERROR'
      reactiveTurn.errorMessage = err?.message || '流式提问请求失败'
    }
  } finally {
    if (activeAbortController === controller) {
      activeAbortController = null
    }
    streaming.value = false
    await nextTick()
    scrollToBottom()
  }
}

function handleSend() {
  if (!canSend.value) return
  void askQuestion(draftQuestion.value)
}

function handleSampleClick(sample) {
  if (streaming.value) return
  if (canUseChat.value && targetId.value != null) {
    void askQuestion(sample)
  } else {
    draftQuestion.value = sample
    if (targetId.value == null) {
      ElMessage.info('请先在上方选择查询目标，再点击发送提问')
    }
  }
}

function handleFollowupClick(question) {
  if (!canUseChat.value || streaming.value) return
  void askQuestion(question)
}

function stopStreaming() {
  if (activeAbortController) {
    activeAbortController.abort()
  }
}

function handleComposerKeydown(event) {
  if (event.key !== 'Enter' || event.shiftKey) return
  if (isComposing.value || event.isComposing || event.keyCode === 229) return
  event.preventDefault()
  handleSend()
}

async function copySql(sql) {
  const text = String(sql || '').trim()
  if (!text) return
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const textarea = document.createElement('textarea')
      textarea.value = text
      textarea.style.position = 'fixed'
      textarea.style.opacity = '0'
      document.body.appendChild(textarea)
      textarea.select()
      document.execCommand('copy')
      textarea.remove()
    }
    ElMessage.success('SQL 已复制到剪贴板')
  } catch {
    ElMessage.error('复制 SQL 失败，请手动复制')
  }
}

async function handleFeedback(turn, feedbackType) {
  if (!turn?.id || feedbackSubmittingId.value === turn.id) return
  let note = ''
  if (feedbackType === 'DOWN') {
    try {
      const res = await ElMessageBox.prompt('请简要说明不准确的原因（可选）', '反馈不准确', {
        inputValue: turn.feedbackNote || '',
        inputPlaceholder: '例如：指标口径不对、筛选条件遗漏或关联表错误',
        confirmButtonText: '提交反馈',
        cancelButtonText: '取消',
      })
      note = (res?.value || '').trim()
    } catch {
      return
    }
  }

  feedbackSubmittingId.value = turn.id
  try {
    const updated = await askdataChatApi.submitFeedback(turn.id, {
      feedback: feedbackType,
      note,
    })
    turn.feedback = updated?.feedback || feedbackType
    turn.feedbackNote = updated?.feedbackNote ?? note
    ElMessage.success(feedbackType === 'UP' ? '感谢你的正向反馈' : '已记录反馈，将用于持续优化知识库')
  } catch (e) {
    ElMessage.error(e.message || '提交反馈失败')
  } finally {
    feedbackSubmittingId.value = null
  }
}

async function handleExportExcel(turn) {
  if (!turn?.id || !canExportChat.value || exportingMessageId.value === turn.id) return
  exportingMessageId.value = turn.id
  try {
    await askdataChatApi.exportExcel(turn.id, `askdata-export-${turn.id}.xlsx`)
    ElMessage.success('Excel 导出已开始')
  } catch (e) {
    ElMessage.error(e.message || '导出 Excel 失败')
  } finally {
    exportingMessageId.value = null
  }
}

onMounted(async () => {
  await Promise.all([loadTargets(), loadSessions()])
})

onBeforeUnmount(() => {
  if (activeAbortController) {
    activeAbortController.abort()
    activeAbortController = null
  }
})
</script>

<template>
  <section class="askdata-chat-page">
    <aside class="directory-pane catalog-panel">
      <div class="catalog-header">
        <div>
          <div class="catalog-title">历史会话</div>
          <div class="catalog-subtitle">按会话浏览</div>
        </div>
        <el-button
          type="primary"
          size="small"
          :disabled="streaming"
          @click="startNewSession"
        >
          + 新建
        </el-button>
      </div>

      <div class="catalog-search">
        <el-input
          v-model="sessionKeyword"
          placeholder="搜索会话"
          aria-label="搜索会话"
          clearable
        >
          <template #prefix>
            <svg class="catalog-search-icon" viewBox="0 0 16 16" aria-hidden="true">
              <circle cx="7" cy="7" r="4.5" />
              <path d="m10.5 10.5 3 3" />
            </svg>
          </template>
        </el-input>
      </div>

      <div v-loading="sessionsLoading" class="session-list-scroll">
        <div v-if="!sessionsLoading && groupedSessions.length === 0" class="session-empty">
          {{ sessionKeyword.trim() ? '未找到匹配的历史会话' : '暂无历史会话，提问后自动创建' }}
        </div>

        <div
          v-for="group in groupedSessions"
          :key="group.key"
          class="session-group"
        >
          <div class="session-group-label">{{ group.label }}</div>
          <div
            v-for="session in group.items"
            :key="session.id"
            class="session-item"
            :class="{ 'is-current': selectedSessionId === session.id }"
            role="button"
            tabindex="0"
            @click="selectSession(session)"
            @keydown.enter.prevent="selectSession(session)"
          >
            <div class="session-item-top">
              <span class="session-item-title" :title="session.title">{{ session.title }}</span>
              <span class="session-item-time">{{ formatSessionTime(session.updatedAt || session.createdAt) }}</span>
            </div>
            <div class="session-item-bottom">
              <span class="session-item-target" :title="resolveSessionTargetLabel(session)">
                {{ resolveSessionTargetLabel(session) }}
              </span>
              <div v-if="canUseChat" class="session-item-actions" @click.stop>
                <button
                  type="button"
                  class="session-action-btn"
                  title="重命名"
                  aria-label="重命名会话"
                  :disabled="streaming"
                  @click="handleRenameSession(session)"
                >
                  <svg viewBox="0 0 16 16" aria-hidden="true">
                    <path d="m3 10.9-.7 2.8 2.8-.7 7.3-7.3a1.5 1.5 0 0 0-2.1-2.1Z" />
                    <path d="m9.4 4.5 2.1 2.1" />
                  </svg>
                </button>
                <button
                  type="button"
                  class="session-action-btn danger"
                  title="删除"
                  aria-label="删除会话"
                  :disabled="streaming"
                  @click="handleDeleteSession(session)"
                >
                  <svg viewBox="0 0 16 16" aria-hidden="true">
                    <path d="M2.5 4.2h11M6 4.2V2.7h4v1.5M4.3 4.7l.6 8.1h6.2l.6-8.1M6.4 6.5v4.5M9.6 6.5v4.5" />
                  </svg>
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </aside>

    <div class="chat-main">
      <header class="chat-context-bar">
        <div class="context-controls">
          <el-radio-group
            :model-value="targetType"
            size="small"
            :disabled="streaming"
            @change="handleTargetTypeChange"
          >
            <el-radio-button value="BI_DATASET">BI 数据集</el-radio-button>
            <el-radio-button value="DATA_SOURCE">数据源直连</el-radio-button>
          </el-radio-group>

          <el-select
            v-if="targetType === 'BI_DATASET'"
            :model-value="targetId"
            filterable
            placeholder="选择 BI 数据集"
            class="context-select-target"
            :disabled="streaming"
            @change="handleTargetIdChange"
          >
            <el-option
              v-for="ds in datasetOptions"
              :key="ds.id"
              :label="ds.label"
              :value="ds.id"
            />
          </el-select>

          <template v-else>
            <el-select
              :model-value="targetId"
              filterable
              placeholder="选择数据源"
              class="context-select-source"
              :disabled="streaming"
              @change="handleTargetIdChange"
            >
              <el-option
                v-for="src in dataSourceOptions"
                :key="src.id"
                :label="src.label"
                :value="src.id"
              />
            </el-select>

            <el-select
              v-model="selectedTables"
              multiple
              collapse-tags
              collapse-tags-tooltip
              filterable
              :multiple-limit="10"
              :loading="tablesLoading"
              :disabled="streaming || !targetId"
              placeholder="限定数据表（最多 10 张）"
              class="context-select-tables"
              @change="handleTablesChange"
            >
              <el-option
                v-for="tbl in sourceTables"
                :key="tbl.fullName || tbl.name"
                :label="tbl.fullName || tbl.name"
                :value="tbl.fullName || tbl.name"
              >
                <div class="table-option-row">
                  <span>{{ tbl.fullName || tbl.name }}</span>
                  <span v-if="tbl.type" class="table-option-type">{{ tbl.type }}</span>
                </div>
              </el-option>
            </el-select>
          </template>

          <el-select
            :model-value="selectedModelId"
            clearable
            placeholder="系统默认对话模型"
            class="context-select-model"
            :disabled="streaming"
            @change="handleModelChange"
          >
            <el-option :value="null" label="系统默认对话模型" />
            <el-option
              v-for="m in chatModelOptions"
              :key="m.id"
              :label="`${m.name} (${m.modelName})`"
              :value="m.id"
            >
              <div class="model-option-row">
                <span>{{ m.name }} ({{ m.modelName }})</span>
                <el-tag v-if="m.isDefault" size="small" type="success" effect="plain">默认</el-tag>
              </div>
            </el-option>
          </el-select>
        </div>

        <div class="context-badges">
          <el-tag size="small" type="success" effect="light">只读安全护栏</el-tag>
          <el-tag size="small" type="primary" effect="light">企业级 RAG</el-tag>
        </div>
      </header>

      <div ref="messageStreamRef" v-loading="messagesLoading" class="message-stream">
        <div v-if="!messagesLoading && messages.length === 0" class="chat-empty-state">
          <div class="empty-hero-badge">AI 智能问数工作台</div>
          <h2>用自然语言探索业务数据</h2>
          <p class="empty-target-desc">
            当前分析范围：<strong>{{ currentTargetSummary }}</strong>
          </p>
          <p class="empty-sub-desc">
            支持自动检索业务术语、口径规则与 SQL 样例，生成并执行只读 SQL，自动推荐可视化图表。
          </p>

          <div class="sample-questions">
            <button
              v-for="sample in SAMPLE_QUESTIONS"
              :key="sample"
              type="button"
              class="sample-pill"
              @click="handleSampleClick(sample)"
            >
              <span>{{ sample }}</span>
            </button>
          </div>
        </div>

        <div v-else class="turns-container">
          <article
            v-for="turn in messages"
            :key="turn.localKey"
            class="chat-turn"
          >
            <div class="turn-user-row">
              <div class="user-bubble">{{ turn.question }}</div>
            </div>

            <div class="turn-ai-row">
              <div class="ai-avatar" aria-hidden="true">AI</div>
              <div class="ai-bubble">
                <!-- Collapsible thinking & execution process -->
                <div class="thinking-box" :class="{ 'is-streaming': turn.streaming }">
                  <button
                    type="button"
                    class="thinking-header"
                    @click="toggleThinking(turn)"
                  >
                    <span class="thinking-header-left">
                      <span v-if="turn.streaming" class="stage-spinner" aria-hidden="true"></span>
                      <span v-else class="stage-dot" :class="turn.status.toLowerCase()" aria-hidden="true"></span>
                      <span class="thinking-title">思考与执行过程</span>
                      <span class="thinking-summary">{{ thinkingSummaryText(turn) }}</span>
                    </span>
                    <span class="thinking-chevron" :class="{ expanded: turn.thinkingExpanded }">▾</span>
                  </button>

                  <div v-if="turn.thinkingExpanded" class="thinking-body">
                    <div v-if="turn.rewrittenQuestion" class="thinking-section">
                      <div class="thinking-section-label">意图理解与改写</div>
                      <div class="rewritten-text">{{ turn.rewrittenQuestion }}</div>
                    </div>

                    <div
                      v-if="turn.vectorDegraded || turn.rerankDegraded"
                      class="thinking-section"
                    >
                      <el-alert
                        type="warning"
                        :closable="false"
                        show-icon
                        :title="turn.degradeReason || '部分向量/精排能力降级，已自动切换至混合词法兜底检索'"
                      />
                    </div>

                    <div v-if="turn.retrievedChunks && turn.retrievedChunks.length > 0" class="thinking-section">
                      <div class="thinking-section-label">
                        RAG 召回知识（{{ turn.retrievedChunks.length }} 条 · {{ turn.ragMs || 0 }}ms）
                      </div>
                      <div class="chunks-list">
                        <div
                          v-for="(chunk, idx) in turn.retrievedChunks"
                          :key="chunk.chunkId || `${turn.localKey}-chunk-${idx}`"
                          class="chunk-card"
                        >
                          <div class="chunk-card-head">
                            <div class="chunk-card-title-wrap">
                              <el-tag size="small" :type="itemTypeMeta(chunk.itemType).type" effect="light">
                                {{ itemTypeMeta(chunk.itemType).label }}
                              </el-tag>
                              <strong class="chunk-card-title">{{ chunk.title }}</strong>
                            </div>
                            <div class="chunk-scores">
                              <span v-if="chunk.rerankScore != null">Rerank {{ formatScore(chunk.rerankScore) }}</span>
                              <span>RRF {{ formatScore(chunk.rrfScore) }}</span>
                              <span>BM25 {{ formatScore(chunk.bm25Score) }}</span>
                              <span>Vec {{ formatScore(chunk.vectorScore) }}</span>
                            </div>
                          </div>
                          <div v-if="chunk.chunkText" class="chunk-card-text">{{ chunk.chunkText }}</div>
                        </div>
                      </div>
                    </div>

                    <div v-if="turn.generatedSql" class="thinking-section">
                      <div class="sql-block-header">
                        <div class="sql-block-title">
                          <span>生成 SQL</span>
                          <el-tag v-if="turn.sqlBlocked && !turn.retriedSql" size="small" type="danger" effect="plain">
                            安全拦截
                          </el-tag>
                        </div>
                        <el-button size="small" text type="primary" @click="copySql(turn.generatedSql)">
                          复制 SQL
                        </el-button>
                      </div>
                      <pre class="sql-code-block"><code>{{ turn.generatedSql }}</code></pre>
                    </div>

                    <div v-if="turn.retriedSql" class="thinking-section">
                      <div class="sql-block-header">
                        <div class="sql-block-title">
                          <span>自动纠错重试 SQL</span>
                          <el-tag size="small" :type="turn.sqlBlocked ? 'danger' : 'warning'" effect="plain">
                            {{ turn.sqlBlocked ? '安全拦截' : '已自动修正' }}
                          </el-tag>
                        </div>
                        <el-button size="small" text type="primary" @click="copySql(turn.retriedSql)">
                          复制 SQL
                        </el-button>
                      </div>
                      <pre class="sql-code-block"><code>{{ turn.retriedSql }}</code></pre>
                    </div>

                    <div
                      v-if="!turn.rewrittenQuestion && !(turn.retrievedChunks && turn.retrievedChunks.length) && !turn.generatedSql && turn.streaming"
                      class="thinking-placeholder"
                    >
                      正在调度检索与 SQL 生成管线...
                    </div>
                  </div>
                </div>

                <!-- Error / Blocked Alert -->
                <el-alert
                  v-if="turn.status === 'BLOCKED' || turn.status === 'SQL_ERROR' || turn.status === 'LLM_ERROR' || turn.status === 'ABORTED'"
                  :type="statusAlertType(turn.status)"
                  :title="statusAlertTitle(turn.status)"
                  :description="turn.errorMessage || '未能完成本次查询，请尝试调整表述或补充知识库'"
                  show-icon
                  :closable="false"
                  class="turn-error-alert"
                />

                <!-- Visualization Card -->
                <AskDataChartRenderer
                  v-if="hasTurnResult(turn)"
                  :columns="turn.resultPreview?.columns || []"
                  :rows="turn.resultPreview?.rows || []"
                  :chart-spec="turn.chartSpec"
                  :title="turn.chartSpec?.title || '查询结果'"
                />

                <!-- Natural-language summary -->
                <div
                  v-if="turn.answerSummary || (turn.streaming && turn.stage === 'summarizing')"
                  class="answer-summary"
                >
                  <span>{{ turn.answerSummary }}</span>
                  <span v-if="turn.streaming && turn.stage === 'summarizing'" class="streaming-cursor"></span>
                </div>

                <!-- Action Bar -->
                <div
                  v-if="turn.id && turn.status === 'SUCCESS' && !turn.streaming"
                  class="turn-footer"
                >
                  <div v-if="turn.followupQuestions && turn.followupQuestions.length > 0" class="followup-row">
                    <span class="followup-label">猜你想问：</span>
                    <button
                      v-for="fq in turn.followupQuestions"
                      :key="fq"
                      type="button"
                      class="followup-pill"
                      :disabled="streaming || !canUseChat"
                      @click="handleFollowupClick(fq)"
                    >
                      {{ fq }}
                    </button>
                  </div>

                  <div class="turn-actions-row">
                    <div class="feedback-group">
                      <el-button
                        size="small"
                        :type="turn.feedback === 'UP' ? 'primary' : 'default'"
                        :plain="turn.feedback !== 'UP'"
                        :loading="feedbackSubmittingId === turn.id"
                        @click="handleFeedback(turn, 'UP')"
                      >
                        有帮助
                      </el-button>
                      <el-button
                        size="small"
                        :type="turn.feedback === 'DOWN' ? 'danger' : 'default'"
                        :plain="turn.feedback !== 'DOWN'"
                        :loading="feedbackSubmittingId === turn.id"
                        @click="handleFeedback(turn, 'DOWN')"
                      >
                        不准确
                      </el-button>
                      <span v-if="turn.feedbackNote" class="feedback-note-tag" :title="turn.feedbackNote">
                        已备注：{{ turn.feedbackNote }}
                      </span>
                    </div>

                    <div class="turn-meta-actions">
                      <span v-if="turn.totalMs" class="turn-metrics">
                        总耗时 {{ turn.totalMs }}ms · SQL {{ turn.sqlMs || 0 }}ms
                      </span>
                      <el-button
                        v-if="canExportChat"
                        size="small"
                        type="primary"
                        plain
                        :loading="exportingMessageId === turn.id"
                        @click="handleExportExcel(turn)"
                      >
                        导出 Excel
                      </el-button>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </article>
        </div>
      </div>

      <footer class="chat-composer">
        <textarea
          v-model="draftQuestion"
          class="composer-textarea"
          rows="3"
          maxlength="2000"
          :disabled="!canUseChat || streaming"
          :placeholder="canUseChat ? '输入你的业务数据问题（Enter 发送，Shift+Enter 换行）' : '当前账号没有智能问数提问权限'"
          @keydown="handleComposerKeydown"
          @compositionstart="isComposing = true"
          @compositionend="isComposing = false"
        ></textarea>

        <div class="composer-footer">
          <div class="composer-hints">
            <span>仅执行只读 SELECT / WITH 查询 · 自动限制最大返回行数</span>
            <span v-if="latestUsageSummary" class="composer-usage">
              最近一次：输入 {{ latestUsageSummary.promptTokens }} / 输出 {{ latestUsageSummary.completionTokens }} tokens · {{ latestUsageSummary.totalMs }}ms
            </span>
          </div>

          <div class="composer-buttons">
            <el-button
              v-if="streaming"
              type="danger"
              plain
              @click="stopStreaming"
            >
              停止生成
            </el-button>
            <el-button
              v-else-if="canUseChat"
              type="primary"
              :disabled="!canSend"
              @click="handleSend"
            >
              发送提问
            </el-button>
          </div>
        </div>
      </footer>
    </div>
  </section>
</template>

<style scoped>
.askdata-chat-page {
  height: 100%;
  display: flex;
  gap: 10px;
  min-height: 0;
}

.directory-pane {
  flex: 0 0 clamp(220px, 18%, 270px);
}

.session-list-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 10px 8px;
}

.session-empty {
  padding: 28px 12px;
  text-align: center;
  font-size: 12px;
  color: var(--ui-text-muted);
}

.session-group {
  margin-bottom: 12px;
}

.session-group-label {
  padding: 4px 8px 6px;
  font-size: 11px;
  font-weight: 600;
  color: #8a9bad;
}

.session-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 10px;
  margin-bottom: 3px;
  border-radius: 4px;
  cursor: pointer;
  color: #364c64;
  transition: background 0.15s ease, color 0.15s ease;
}

.session-item:hover {
  background: #f0f6fc;
}

.session-item.is-current {
  background: #eaf3fc;
  color: #246cae;
  box-shadow: inset 3px 0 #438fd6;
}

.session-item-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  min-width: 0;
}

.session-item-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--ui-common-size);
  font-weight: 550;
}

.session-item.is-current .session-item-title {
  font-weight: 650;
}

.session-item-time {
  flex: 0 0 auto;
  font-size: 11px;
  color: #8b99a8;
}

.session-item-bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  min-width: 0;
  min-height: 20px;
}

.session-item-target {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11px;
  color: #7b8d9f;
}

.session-item-actions {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  opacity: 0;
  transition: opacity 0.12s ease;
}

.session-item:hover .session-item-actions,
.session-item:focus-within .session-item-actions,
.session-item.is-current .session-item-actions {
  opacity: 1;
}

.session-action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #6b7f95;
  cursor: pointer;
}

.session-action-btn svg {
  width: 13px;
  height: 13px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.5;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.session-action-btn:hover:not(:disabled) {
  background: #e1ecf8;
  color: #246cae;
}

.session-action-btn.danger:hover:not(:disabled) {
  background: #fdecec;
  color: #c75454;
}

.session-action-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.chat-main {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: #ffffff;
  border: 1px solid #e0e8f1;
  border-radius: 5px;
  overflow: hidden;
}

.chat-context-bar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  border-bottom: 1px solid #edf1f6;
  background: #fafcff;
}

.context-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  flex: 1;
  min-width: 0;
}

.context-select-target {
  width: min(260px, 100%);
}

.context-select-source {
  width: min(210px, 100%);
}

.context-select-tables {
  width: min(250px, 100%);
}

.context-select-model {
  width: min(210px, 100%);
}

.table-option-row,
.model-option-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.table-option-type {
  font-size: 11px;
  color: #8b99a8;
}

.context-badges {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.message-stream {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 18px 20px;
  background: #f8fafd;
}

.chat-empty-state {
  max-width: 720px;
  margin: 40px auto 0;
  padding: 28px 24px;
  text-align: center;
  background: #ffffff;
  border: 1px solid #e3ebf3;
  border-radius: 10px;
}

.empty-hero-badge {
  display: inline-block;
  padding: 4px 10px;
  border-radius: 999px;
  background: #ebf4ff;
  color: #2563eb;
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 10px;
}

.chat-empty-state h2 {
  margin: 0 0 8px;
  font-size: 20px;
  color: #1e293b;
}

.empty-target-desc {
  margin: 0 0 6px;
  font-size: 13px;
  color: #475569;
}

.empty-sub-desc {
  margin: 0 0 18px;
  font-size: 12px;
  color: #64748b;
}

.sample-questions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
}

.sample-pill {
  padding: 7px 13px;
  border: 1px solid #d5e3f3;
  border-radius: 999px;
  background: #f5f9ff;
  color: #2563eb;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.sample-pill:hover {
  background: #e6f0ff;
  border-color: #93c5fd;
}

.turns-container {
  display: flex;
  flex-direction: column;
  gap: 18px;
  max-width: 1080px;
  margin: 0 auto;
}

.chat-turn {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.turn-user-row {
  display: flex;
  justify-content: flex-end;
}

.user-bubble {
  max-width: min(76%, 720px);
  padding: 10px 14px;
  border-radius: 12px 12px 2px 12px;
  background: #409eff;
  color: #ffffff;
  font-size: 14px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
  box-shadow: 0 2px 6px rgba(64, 158, 255, 0.22);
}

.turn-ai-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.ai-avatar {
  flex: 0 0 30px;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  background: #1d4ed8;
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
}

.ai-bubble {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border: 1px solid #e2e8f0;
  border-radius: 2px 12px 12px 12px;
  background: #ffffff;
}

.thinking-box {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  overflow: hidden;
}

.thinking-box.is-streaming {
  border-color: #bfdbfe;
  background: #f0f7ff;
}

.thinking-header {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border: 0;
  background: transparent;
  cursor: pointer;
  text-align: left;
  color: #334155;
}

.thinking-header-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex-wrap: wrap;
}

.stage-spinner {
  width: 12px;
  height: 12px;
  border: 2px solid #93c5fd;
  border-top-color: #2563eb;
  border-radius: 50%;
  animation: askdata-spin 0.8s linear infinite;
}

@keyframes askdata-spin {
  to {
    transform: rotate(360deg);
  }
}

.stage-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #10b981;
}

.stage-dot.blocked,
.stage-dot.llm_error {
  background: #ef4444;
}

.stage-dot.sql_error {
  background: #f59e0b;
}

.stage-dot.aborted {
  background: #94a3b8;
}

.thinking-title {
  font-size: 12px;
  font-weight: 600;
  color: #1e293b;
}

.thinking-summary {
  font-size: 12px;
  color: #64748b;
}

.thinking-chevron {
  font-size: 12px;
  color: #64748b;
  transition: transform 0.15s ease;
}

.thinking-chevron.expanded {
  transform: rotate(180deg);
}

.thinking-body {
  padding: 10px 12px 12px;
  border-top: 1px solid #e2e8f0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.thinking-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.thinking-section-label {
  font-size: 12px;
  font-weight: 600;
  color: #475569;
}

.rewritten-text {
  padding: 6px 10px;
  border-radius: 6px;
  background: #ffffff;
  border: 1px solid #e2e8f0;
  font-size: 12px;
  color: #334155;
}

.chunks-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.chunk-card {
  padding: 8px 10px;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #ffffff;
}

.chunk-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.chunk-card-title-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.chunk-card-title {
  font-size: 12px;
  color: #1e293b;
}

.chunk-scores {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 11px;
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
}

.chunk-card-text {
  margin-top: 5px;
  font-size: 12px;
  line-height: 1.45;
  color: #475569;
  white-space: pre-wrap;
  word-break: break-word;
}

.sql-block-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.sql-block-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: #475569;
}

.sql-code-block {
  margin: 0;
  padding: 10px 12px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 12px;
  line-height: 1.5;
  overflow-x: auto;
  white-space: pre-wrap;
  word-break: break-word;
}

.thinking-placeholder {
  font-size: 12px;
  color: #64748b;
}

.turn-error-alert {
  margin: 0;
}

.answer-summary {
  font-size: 14px;
  line-height: 1.7;
  color: #1e293b;
  white-space: pre-wrap;
  word-break: break-word;
}

.streaming-cursor {
  display: inline-block;
  width: 7px;
  height: 15px;
  margin-left: 3px;
  vertical-align: text-bottom;
  background: #2563eb;
  animation: askdata-blink 0.9s steps(1) infinite;
}

@keyframes askdata-blink {
  50% {
    opacity: 0;
  }
}

.turn-footer {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 8px;
  border-top: 1px dashed #e2e8f0;
}

.followup-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.followup-label {
  font-size: 12px;
  color: #64748b;
}

.followup-pill {
  padding: 4px 10px;
  border: 1px solid #dbe7f5;
  border-radius: 999px;
  background: #f4f8ff;
  color: #2563eb;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.followup-pill:hover:not(:disabled) {
  background: #e5effd;
  border-color: #93c5fd;
}

.followup-pill:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.turn-actions-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.feedback-group {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.feedback-note-tag {
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11px;
  color: #64748b;
}

.turn-meta-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
}

.turn-metrics {
  font-size: 11px;
  color: #94a3b8;
}

.chat-composer {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 14px 12px;
  border-top: 1px solid #e6edf5;
  background: #ffffff;
}

.composer-textarea {
  width: 100%;
  resize: none;
  padding: 10px 12px;
  border: 1px solid #d5e0ec;
  border-radius: 8px;
  background: #fafcff;
  color: #1e293b;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.5;
  outline: none;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.composer-textarea:focus {
  border-color: #409eff;
  background: #ffffff;
}

.composer-textarea:disabled {
  background: #f5f7fa;
  color: #94a3b8;
  cursor: not-allowed;
}

.composer-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}

.composer-hints {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  font-size: 11px;
  color: #8b99a8;
}

.composer-usage {
  color: #64748b;
}

.composer-buttons {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

@media (max-width: 820px) {
  .askdata-chat-page {
    flex-direction: column;
    height: auto;
  }

  .directory-pane {
    flex: none;
    width: 100%;
    max-height: 240px;
  }

  .user-bubble {
    max-width: 92%;
  }

  .context-select-target,
  .context-select-source,
  .context-select-tables,
  .context-select-model {
    width: 100%;
  }
}
</style>
