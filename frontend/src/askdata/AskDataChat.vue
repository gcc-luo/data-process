<script setup>
import { computed, inject, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import '../directory-panel.css'
import { askdataChatApi } from './askdata-api.js'
import AskDataChartRenderer from './AskDataChartRenderer.vue'
import AskDataMarkdown from './AskDataMarkdown.vue'

const canPermission = inject('canPermission', () => false)

const ITEM_TYPE_META = Object.freeze({
  TERM: { label: '业务术语', type: 'primary' },
  SQL_EXAMPLE: { label: 'SQL 样例', type: 'success' },
  RULE: { label: '业务规则', type: 'warning' },
  DOCUMENT: { label: '参考文档', type: 'info' },
})

const SAMPLE_QUESTIONS = [
  { icon: 'trend', text: '最近 30 天各业务维度核心指标趋势如何？' },
  { icon: 'rank', text: '按分类汇总排名前 10 的明细及占比是多少？' },
  { icon: 'compare', text: '本月与上月关键业务指标变化情况如何？' },
  { icon: 'distribution', text: '统计不同状态的数据分布数量与总金额' },
  { icon: 'table', text: '查看最新 20 条关键业务明细记录' },
]

const TARGET_TYPE_TABS = Object.freeze([
  {
    value: 'BI_DATASET',
    label: 'BI 数据集',
    icon: '<svg viewBox="0 0 16 16"><path d="M2.5 4.2c0-1 2.5-1.7 5.5-1.7s5.5.8 5.5 1.7-2.5 1.7-5.5 1.7S2.5 5.1 2.5 4.2Z"/><path d="M2.5 4.2v7.6c0 1 2.5 1.7 5.5 1.7s5.5-.8 5.5-1.7V4.2"/><path d="M2.5 8c0 1 2.5 1.7 5.5 1.7S13.5 9 13.5 8"/></svg>',
  },
  {
    value: 'DATA_SOURCE',
    label: '数据源直连',
    icon: '<svg viewBox="0 0 16 16"><rect x="2" y="2.6" width="12" height="3.4" rx="1"/><rect x="2" y="7.6" width="12" height="3.4" rx="1"/><path d="M2 13.4h7"/></svg>',
  },
])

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
const selectedModelId = ref(null)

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
      path: pathParts.join(' / '),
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

const modelPlaceholder = computed(() => {
  if (chatModelOptions.value.length === 0) return '暂无可用对话模型'
  return '系统默认模型'
})

function isVisionModel(model) {
  return String(model?.modelType || '').toUpperCase() === 'VISION'
}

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
  return src ? `数据源：${src.label}` : `数据源 #${targetId.value}`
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
      } else {
        targetId.value = null
      }
    }
  } else {
    const valid = targetId.value != null && dataSourceById.value.has(targetId.value)
    if (!valid) {
      targetId.value = dataSourceOptions.value.length > 0 ? dataSourceOptions.value[0].id : null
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
    selectedModelId.value = session.modelId ?? null
  } finally {
    syncingContext = false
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
      tables: [],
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
  targetId.value = nextType === 'BI_DATASET'
    ? (datasetOptions.value[0]?.id ?? null)
    : (dataSourceOptions.value[0]?.id ?? null)
  void syncActiveSessionContext()
}

function handleTargetIdChange(nextId) {
  if (streaming.value) return
  targetId.value = nextId ?? null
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
    tables: [],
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

    <div class="chat-main" :class="{ 'is-empty': !messagesLoading && messages.length === 0 }">
      <header class="chat-context-bar">
        <div class="context-scope">
          <div class="scope-seg" role="tablist" aria-label="分析对象类型">
            <button
              v-for="opt in TARGET_TYPE_TABS"
              :key="opt.value"
              type="button"
              role="tab"
              class="scope-seg-btn"
              :class="{ 'is-active': targetType === opt.value }"
              :aria-selected="targetType === opt.value ? 'true' : 'false'"
              :disabled="streaming"
              @click="handleTargetTypeChange(opt.value)"
            >
              <span v-html="opt.icon" aria-hidden="true" class="scope-seg-icon"></span>
              {{ opt.label }}
            </button>
          </div>

          <el-select
            v-if="targetType === 'BI_DATASET'"
            :model-value="targetId"
            filterable
            placeholder="选择 BI 数据集"
            class="context-target-pill"
            :disabled="streaming"
            @change="handleTargetIdChange"
          >
            <template #prefix>
              <span class="target-kind-badge is-dataset">集</span>
            </template>
            <el-option
              v-for="ds in datasetOptions"
              :key="ds.id"
              :label="ds.label"
              :value="ds.id"
            >
              <div class="target-option-row">
                <span class="target-option-name">{{ ds.name }}</span>
                <span v-if="ds.path && ds.path !== ds.name" class="target-option-path">{{ ds.path }}</span>
              </div>
            </el-option>
          </el-select>

          <el-select
            v-else
            :model-value="targetId"
            filterable
            placeholder="选择数据源"
            class="context-target-pill is-source"
            :disabled="streaming"
            @change="handleTargetIdChange"
          >
            <template #prefix>
              <span class="target-kind-badge is-source">源</span>
            </template>
            <el-option
              v-for="src in dataSourceOptions"
              :key="src.id"
              :label="src.label"
              :value="src.id"
            >
              <div class="target-option-row">
                <span class="target-option-name">{{ src.name }}</span>
                <span v-if="src.type" class="target-option-path">{{ src.type }}</span>
              </div>
            </el-option>
          </el-select>
        </div>

        <div class="context-settings">
          <span class="context-settings-label">生成设置</span>
          <el-select
            :model-value="selectedModelId"
            clearable
            :placeholder="modelPlaceholder"
            class="context-select-model"
            :disabled="streaming"
            @change="handleModelChange"
          >
            <el-option :value="null" :label="modelPlaceholder" />
            <el-option
              v-for="m in chatModelOptions"
              :key="m.id"
              :label="`${m.name} (${m.modelName})`"
              :value="m.id"
            >
              <div class="model-option-row">
                <span class="model-option-name">{{ m.name }} ({{ m.modelName }})</span>
                <el-tag v-if="m.isDefault" size="small" type="success" effect="plain">默认</el-tag>
                <el-tag v-if="isVisionModel(m)" size="small" type="warning" effect="plain">多模态</el-tag>
              </div>
            </el-option>
            <template #empty>
              <div class="model-empty-tip">
                暂无可用对话模型<br>
                <span>请到「智能问数 → 模型管理」新增对话(CHAT)或多模态(VISION)类型的模型并启用</span>
              </div>
            </template>
          </el-select>
          <el-tag size="small" type="success" effect="plain">只读安全护栏</el-tag>
          <el-tag size="small" type="info" effect="plain">企业级 RAG</el-tag>
        </div>
      </header>

      <div ref="messageStreamRef" v-loading="messagesLoading" class="message-stream">
        <div v-if="!messagesLoading && messages.length === 0" class="chat-empty-state">
          <div class="empty-hero-icon" aria-hidden="true">
            <svg viewBox="0 0 48 48" class="hero-bot-svg">
              <defs>
                <linearGradient id="askdata-hero-grad" x1="0%" y1="0%" x2="100%" y2="100%">
                  <stop offset="0%" stop-color="#1677ff" />
                  <stop offset="55%" stop-color="#1677ff" />
                  <stop offset="100%" stop-color="#1677ff" />
                </linearGradient>
              </defs>
              <rect x="4" y="6" width="38" height="38" rx="12" fill="url(#askdata-hero-grad)" />
              <rect x="13" y="16" width="20" height="16" rx="6" fill="#ffffff" fill-opacity="0.22" />
              <rect x="17.5" y="21" width="3.2" height="6" rx="1.6" fill="#ffffff" />
              <rect x="25.3" y="21" width="3.2" height="6" rx="1.6" fill="#ffffff" />
            </svg>
          </div>

          <h2 class="empty-hero-title">用自然语言探索业务数据</h2>
          <p class="empty-sub-desc">用自然语言提问，快速获取数据洞察与可视化结果</p>
          <div class="empty-target-pill">
            <span>当前分析范围：</span><strong>{{ currentTargetSummary }}</strong>
          </div>

          <div class="sample-section">
            <div class="sample-section-title">
              <span class="sample-accent-bar" aria-hidden="true"></span>
              <span>试试这样提问</span>
            </div>
            <div class="sample-grid">
              <button
                v-for="sample in SAMPLE_QUESTIONS"
                :key="sample.text"
                type="button"
                class="sample-card"
                @click="handleSampleClick(sample.text)"
              >
                <span class="sample-card-icon" aria-hidden="true">
                  <svg v-if="sample.icon === 'trend'" viewBox="0 0 20 20"><path d="M3 14.5 7.5 10l3.2 3L17 6.5M13.5 6.5H17V10" /></svg>
                  <svg v-else-if="sample.icon === 'rank'" viewBox="0 0 20 20"><path d="M4 5.5h12M4 10h8.5M4 14.5h10.5" /></svg>
                  <svg v-else-if="sample.icon === 'compare'" viewBox="0 0 20 20"><rect x="3.5" y="4.5" width="13" height="12" rx="2" /><path d="M7 3v3M13 3v3M3.5 8.5h13" /></svg>
                  <svg v-else-if="sample.icon === 'distribution'" viewBox="0 0 20 20"><circle cx="10" cy="10" r="6.5" /><path d="M10 3.5V10h6.5" /></svg>
                  <svg v-else viewBox="0 0 20 20"><rect x="3.5" y="4.5" width="13" height="11" rx="2" /><path d="M3.5 8.5h13M8.5 8.5v7" /></svg>
                </span>
                <span class="sample-card-text">{{ sample.text }}</span>
                <span class="sample-card-arrow" aria-hidden="true">→</span>
              </button>
            </div>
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
                  <AskDataMarkdown
                    :content="turn.answerSummary"
                    :streaming="Boolean(turn.streaming && turn.stage === 'summarizing')"
                  />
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

      <div class="chat-composer-shell" :class="{ 'is-empty': !messagesLoading && messages.length === 0 }">
        <footer class="chat-composer">
          <textarea
            v-model="draftQuestion"
            class="composer-textarea"
            rows="2"
            maxlength="2000"
            :disabled="!canUseChat || streaming"
            :placeholder="canUseChat ? '输入你的业务数据问题...' : '当前账号没有智能问数提问权限'"
            @keydown="handleComposerKeydown"
            @compositionstart="isComposing = true"
            @compositionend="isComposing = false"
          ></textarea>

          <div class="composer-footer">
            <div class="composer-hints">
              <span class="composer-guard-hint">
                <svg class="composer-shield-icon" viewBox="0 0 16 16" aria-hidden="true">
                  <path d="M8 1.5 13 3.6v3.8c0 3.1-2.1 5.7-5 7.1-2.9-1.4-5-4-5-7.1V3.6L8 1.5Z" />
                  <path d="m5.8 7.8 1.5 1.5 3-3" />
                </svg>
                <span>仅用于企业数据分析，严格遵守数据安全与权限管理规范</span>
              </span>
              <span class="composer-divider" aria-hidden="true">|</span>
              <span>Enter 发送，Shift + Enter 换行</span>
              <span v-if="latestUsageSummary" class="composer-usage">
                · {{ latestUsageSummary.promptTokens }}/{{ latestUsageSummary.completionTokens }} tokens · {{ latestUsageSummary.totalMs }}ms
              </span>
            </div>

            <div class="composer-buttons">
              <el-button
                v-if="streaming"
                type="danger"
                plain
                class="composer-action-btn"
                @click="stopStreaming"
              >
                停止生成
              </el-button>
              <el-button
                v-else-if="canUseChat"
                type="primary"
                class="composer-action-btn"
                :disabled="!canSend"
                @click="handleSend"
              >
                <svg class="send-btn-icon" viewBox="0 0 16 16" aria-hidden="true">
                  <path d="M14.2 2.2 7.1 9.3M14.2 2.2l-4.2 12-2.9-4.9L2.2 6.4l12-4.2Z" />
                </svg>
                <span>发送提问</span>
              </el-button>
            </div>
          </div>
        </footer>
      </div>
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
  background: #f5f7fa;
}

.session-item.is-current {
  background: var(--color-sidebar-active);
  color: var(--color-primary);
  box-shadow: inset 3px 0 var(--color-primary);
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
  font-weight: 600;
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
  background: var(--color-bg-page);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  overflow: hidden;
}

.chat-main.is-empty {
  background: #f7f9fc;
}

.chat-context-bar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 16px;
  border-bottom: 1px solid var(--color-border, #ebeef5);
  background: #ffffff;
}

.context-scope {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  gap: 8px;
  flex: 1;
  min-width: 0;
}

/* 模式切换：浅灰底分段胶囊，选中白底浮起 */
.scope-seg {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border-radius: 8px;
  background: #f2f5fa;
  border: 1px solid #e9edf4;
  flex: none;
}

.scope-seg-btn {
  height: 26px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 10px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--ui-text-secondary, #526071);
  font-size: 12.5px;
  font-family: inherit;
  line-height: 1;
  cursor: pointer;
  white-space: nowrap;
  transition: color 0.16s ease, background 0.16s ease, box-shadow 0.16s ease;
}

.scope-seg-btn:hover:not(.is-active):not(:disabled) {
  color: var(--color-primary, #1677ff);
}

.scope-seg-btn.is-active {
  background: #ffffff;
  color: var(--color-primary, #1677ff);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(31, 56, 97, 0.1), 0 0 0 0.5px rgba(22, 119, 255, 0.14);
}

.scope-seg-btn:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}

.scope-seg-icon {
  display: inline-flex;
  flex: none;
}

.scope-seg-icon svg {
  width: 13px;
  height: 13px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.5;
  stroke-linecap: round;
  stroke-linejoin: round;
}

/* 分析对象：带类型徽标的胶囊 */
.context-target-pill {
  width: min(232px, 100%);
  flex: 0 1 232px;
  min-width: 140px;
}

.context-target-pill :deep(.el-select__prefix) {
  display: inline-flex;
  align-items: center;
  margin-right: 6px;
}

.target-kind-badge {
  width: 17px;
  height: 17px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 5px;
  font-size: 10.5px;
  font-weight: 600;
  line-height: 1;
  flex: none;
}

.target-kind-badge.is-dataset {
  background: #e8f3ff;
  color: #1677ff;
}

.target-kind-badge.is-source {
  background: #eaf7f2;
  color: #0e9f9a;
}

.target-option-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.target-option-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.target-option-path {
  font-size: 11px;
  color: #8b99a8;
  flex: none;
}

/* 生成设置：模型 + 护栏徽标合并成一组 */
.context-settings {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: none;
  padding-left: 10px;
  border-left: 1px solid #f0f3f8;
}

.context-settings-label {
  font-size: 11.5px;
  color: var(--ui-text-muted, #6b7787);
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.context-select-model {
  width: 196px;
  flex: none;
}

.table-option-row,
.model-option-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.model-option-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.model-option-row .el-tag {
  flex: none;
}

.model-empty-tip {
  padding: 14px 12px;
  text-align: center;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--ui-text-body, #4e5969);
}

.model-empty-tip span {
  font-size: 11.5px;
  color: var(--ui-text-muted, #6b7787);
}

.table-option-type {
  font-size: 11px;
  color: #8b99a8;
}

.message-stream {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
}

.chat-empty-state {
  width: 100%;
  max-width: 780px;
  margin: auto;
  padding: 16px 8px 8px;
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.empty-hero-icon {
  width: 58px;
  height: 58px;
  margin-bottom: 16px;
  filter: drop-shadow(0 12px 24px rgba(37, 99, 235, 0.24));
}

.hero-bot-svg {
  width: 100%;
  height: 100%;
  display: block;
}

.empty-hero-title {
  margin: 0 0 8px;
  font-size: 28px;
  font-weight: 700;
  letter-spacing: 0.01em;
  color: #14233b;
}

.empty-sub-desc {
  margin: 0 0 14px;
  font-size: 13.5px;
  color: #64748b;
}

.empty-target-pill {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 6px 16px;
  border-radius: 999px;
  background: #e5f0ff;
  color: #1677ff;
  font-size: 13px;
  margin-bottom: 28px;
}

.empty-target-pill strong {
  color: #1677ff;
  font-weight: 600;
}

.sample-section {
  width: 100%;
  text-align: left;
}

.sample-section-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  font-size: 14px;
  font-weight: 600;
  color: #1e293b;
}

.sample-accent-bar {
  width: 3px;
  height: 14px;
  border-radius: 2px;
  background: #1677ff;
}

.sample-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.sample-card {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 13px 16px;
  border: 1px solid #e4ecf7;
  border-radius: 10px;
  background: #ffffff;
  color: #24344b;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  box-shadow: 0 2px 6px rgba(15, 35, 70, 0.03);
  transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease;
}

.sample-card:hover {
  border-color: #93c5fd;
  box-shadow: 0 6px 18px rgba(37, 99, 235, 0.08);
  transform: translateY(-1px);
}

.sample-card-icon {
  flex: 0 0 20px;
  width: 20px;
  height: 20px;
  display: grid;
  place-items: center;
  color: #1677ff;
}

.sample-card-icon svg {
  width: 18px;
  height: 18px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.sample-card-text {
  flex: 1;
  min-width: 0;
  line-height: 1.45;
  color: #2c3e55;
}

.sample-card-arrow {
  flex: 0 0 auto;
  font-size: 14px;
  color: #94a3b8;
  transition: transform 0.16s ease, color 0.16s ease;
}

.sample-card:hover .sample-card-arrow {
  color: #1677ff;
  transform: translateX(3px);
}

.turns-container {
  width: 100%;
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
  background: var(--color-primary);
  color: #ffffff;
  font-size: 14px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
  box-shadow: 0 2px 6px rgba(22, 104, 220, 0.2);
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
  background: #1677ff;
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
  border-top-color: #1677ff;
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
  word-break: break-word;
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
  color: #1677ff;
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

.chat-composer-shell {
  flex: 0 0 auto;
  width: 100%;
  padding: 10px 24px 16px;
}

.chat-composer-shell.is-empty {
  padding: 6px 24px 36px;
}

.chat-composer {
  width: 100%;
  max-width: 1080px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px 18px 12px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  background: var(--color-surface);
  box-shadow: 0 6px 20px rgba(15, 23, 42, 0.05);
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.chat-composer-shell.is-empty .chat-composer {
  max-width: 780px;
}

.chat-composer:focus-within {
  border-color: var(--color-primary);
  box-shadow: 0 8px 24px rgba(22, 104, 220, 0.1);
}

.composer-textarea {
  width: 100%;
  resize: none;
  padding: 2px 0 6px;
  border: 0;
  border-radius: 0;
  background: transparent;
  color: #1e293b;
  font-family: inherit;
  font-size: 13.5px;
  line-height: 1.55;
  outline: none;
}

.composer-textarea::placeholder {
  color: #94a3b8;
}

.composer-textarea:disabled {
  color: #94a3b8;
  cursor: not-allowed;
}

.composer-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding-top: 8px;
  border-top: 1px solid #f1f5f9;
}

.composer-hints {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
  color: #8b99a8;
}

.composer-guard-hint {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.composer-shield-icon {
  width: 13px;
  height: 13px;
  flex: none;
  fill: none;
  stroke: #64748b;
  stroke-width: 1.45;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.composer-divider {
  color: #cbd5e1;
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

.composer-action-btn {
  border-radius: var(--radius-md);
  padding: 0 16px;
  font-weight: 550;
}

.send-btn-icon {
  width: 14px;
  height: 14px;
  margin-right: 5px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.65;
  stroke-linecap: round;
  stroke-linejoin: round;
}

@media (max-width: 1040px) {
  .context-settings-label {
    display: none;
  }

  .context-select-model {
    flex: 0 1 196px;
    min-width: 132px;
  }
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

  .sample-grid {
    grid-template-columns: 1fr;
  }

  .chat-composer-shell,
  .chat-composer-shell.is-empty {
    padding: 10px 12px 16px;
  }

  .user-bubble {
    max-width: 92%;
  }

  .context-select-model {
    width: 100%;
  }

  .context-scope {
    width: 100%;
    flex-wrap: wrap;
  }

  .context-settings {
    width: 100%;
    flex-wrap: wrap;
  }

  .context-target-pill {
    width: 100%;
    flex: 1 1 100%;
  }
}
</style>
