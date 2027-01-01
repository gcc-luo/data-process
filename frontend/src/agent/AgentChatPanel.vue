<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { renderSafeMarkdown } from './agent-markdown.js'
import { formatMessageFullTime, formatMessageTime } from './agent-time.js'
import {
  formatStepDuration,
  splitAnswerSegments,
  stripAnswerUi,
} from './agent-rich.js'
import AgentRichBlocks from './AgentRichBlocks.vue'
import { ElMessage } from 'element-plus'
import {
  cancelRun,
  fetchAttachmentBlob,
  getAttachment,
  getCapabilities,
  listMessages,
  streamChat,
  streamDecision,
  uploadAttachment,
} from './agent-api.js'
import { emitUiAction, getPageContext, usePageContext } from './agent-bridge.js'
import {
  MAX_IMAGES_PER_MESSAGE,
  attachmentKind,
  canSendComposer,
  countImageAttachments,
  describeImageDimensions,
  fileExtension,
  fileKind,
  isImageAttachment,
  screenshotFileName,
  validateAttachmentFile,
} from './agent-vision.js'

const QUICK_PROMPTS = [
  '查看当前数据源',
  '导入 Excel 到字典',
  '检查当前大屏',
  '查看审计日志',
]

const PAGE_LABELS = {
  dictionary: '数据字典',
  datasources: '数据源管理',
  'data-sources': '数据源管理',
  sources: '数据源管理',
  drivers: '驱动管理',
  objects: '数据对象',
  'master-data': '主数据',
  'bi-screens': 'BI 大屏',
  'bi-dashboards': 'BI 仪表板',
  'bi-datasets': 'BI 数据集',
  processing: '数据处理',
  services: '数据服务',
  departments: '组织机构',
  users: '用户管理',
  roles: '角色管理',
  audit: '审计日志',
}

const TOOL_LABELS = {
  'bi.dashboard.create_draft': '创建仪表板草稿',
  'bi.dashboard.delete': '删除仪表板',
  'bi.dashboard.get': '查看仪表板详情',
  'bi.dashboard.list': '查询仪表板列表',
  'bi.dashboard.publish': '发布仪表板',
  'bi.dashboard.upsert_chart': '保存仪表板图表',
  'bi.dataset.create': '创建数据集',
  'bi.dataset.get': '查看数据集详情',
  'bi.dataset.list': '查询数据集列表',
  'bi.screen.create_draft': '创建大屏草稿',
  'bi.screen.delete': '删除大屏',
  'bi.screen.get': '查看大屏详情',
  'bi.screen.list': '查询大屏列表',
  'bi.screen.publish': '发布大屏',
  'bi.screen.set_theme': '设置大屏主题',
  'bi.screen.upsert_widget': '保存大屏组件',
  'datasource.list': '查询数据源列表',
  'datasource.test': '测试数据源连通性',
  'dict.batch_import': '批量导入数据字典',
  'dict.create': '新增字典',
  'dict.delete': '删除字典',
  'dict.list': '查询字典列表',
  'dict.list_dirs': '查询字典目录',
  'dict.search': '搜索数据字典',
  'dict.update': '更新字典',
  'file.inspect_excel': '解析 Excel 附件',
  'file.read_rows': '读取附件数据行',
  'masterdata.create': '新增主数据',
  'masterdata.query': '查询主数据',
  'masterdata.update': '更新主数据',
  'object.list': '查询数据对象',
  'object.preview': '预览数据对象',
  'object.register': '注册数据对象',
  'system.audit.search': '查询审计日志',
  'system.dept.list': '查询组织机构',
  'system.role.list': '查询角色列表',
  'system.user.create': '新增用户',
  'system.user.delete': '删除用户',
  'system.user.disable': '停用用户',
  'system.user.list': '查询用户列表',
  'system.user.update': '更新用户',
  'ui.navigate': '页面跳转',
  'ui.refresh': '刷新当前页面',
}

const props = defineProps({
  sessionId: { type: [Number, String], default: null },
  sessionTitle: { type: String, default: '' },
  ensureSession: { type: Function, default: null },
})

const emit = defineEmits(['session-updated', 'pending-change'])

const pageContext = usePageContext()
const messages = ref([])
const loadingHistory = ref(false)
const draft = ref('')
const attachments = ref([])
const uploading = ref(false)
const dragActive = ref(false)
const visionEnabled = ref(false)
const visionModelName = ref('')
const visionLoaded = ref(false)
const screenshotCapturing = ref(false)
const previewImage = ref(null)
const streaming = ref(false)
const activeRunId = ref(null)
const messageListRef = ref(null)
const fileInputRef = ref(null)
const textareaRef = ref(null)

const objectUrls = new Set()
const historyAttachmentCache = new Map()

const canSend = computed(() => canSendComposer(draft.value, attachments.value))
const pendingImageCount = computed(() => countImageAttachments(attachments.value))
const imageToolsDisabled = computed(() => uploading.value || streaming.value || screenshotCapturing.value)
const imageToolsBlockedReason = computed(() => {
  if (!visionLoaded.value) return '正在检查多模态模型配置…'
  if (!visionEnabled.value) return '尚未配置多模态模型，请前往「智能问数 → 模型管理」添加并启用 VISION 多模态模型'
  return ''
})

let activeAbortController = null
let localSeq = 1
let historyRequestSeq = 0
let userPinnedBottom = true
let sendingLock = false
let skipNextHistoryLoadForId = null
let dragDepth = 0

const contextLabel = computed(() => {
  const ctx = pageContext.value
  if (!ctx || typeof ctx !== 'object') return ''
  const name = ctx.label || PAGE_LABELS[ctx.page] || ctx.page || ''
  if (!name) return ''
  return `当前：${name}`
})

function nextKey(prefix = 'msg') {
  localSeq += 1
  return `${prefix}-${Date.now()}-${localSeq}`
}


function safeJsonParse(raw, fallback = null) {
  if (!raw) return fallback
  if (typeof raw === 'object') return raw
  try {
    return JSON.parse(raw)
  } catch {
    return fallback
  }
}

function formatJson(value) {
  if (value === undefined || value === null) return ''
  if (typeof value === 'string') return value
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

function formatBytes(bytes) {
  const num = Number(bytes)
  if (!Number.isFinite(num) || num <= 0) return ''
  if (num < 1024) return `${num} B`
  if (num < 1024 * 1024) return `${(num / 1024).toFixed(1)} KB`
  return `${(num / (1024 * 1024)).toFixed(2)} MB`
}

function summarizeSheetMeta(meta) {
  if (!meta || typeof meta !== 'object') return ''
  const sheets = Array.isArray(meta.sheets) ? meta.sheets : []
  if (!sheets.length) return ''
  const first = sheets[0]
  const rowCount = first?.totalRows ?? first?.rowCount
  const label = sheets.length > 1 ? `${sheets.length} 个工作表` : (first?.name || '1 个工作表')
  return rowCount !== undefined ? `${label} · ${rowCount} 行` : label
}

function extractPreviewTable(data, fallbackTitle = '数据预览') {
  if (!data || typeof data !== 'object') return null
  if (Array.isArray(data.columns) && Array.isArray(data.rows)) {
    return {
      title: data.title || fallbackTitle,
      summary: data.summary || '',
      columns: data.columns,
      rows: data.rows,
      warnings: Array.isArray(data.warnings) ? data.warnings : [],
    }
  }
  if (data.preview && typeof data.preview === 'object') {
    return extractPreviewTable(data.preview, data.title || fallbackTitle)
  }
  return null
}

function formatCellValue(value) {
  if (value === null || value === undefined) return '—'
  if (typeof value === 'object') return JSON.stringify(value)
  return String(value)
}

function readRowCell(row, col) {
  if (!row || typeof row !== 'object') return ''
  if (typeof col === 'string') return row[col]
  if (col && typeof col === 'object') return row[col.key ?? col.prop ?? col.name ?? col.label]
  return ''
}

function columnLabel(col) {
  if (typeof col === 'string') return col
  if (col && typeof col === 'object') return col.label || col.title || col.name || col.key || ''
  return ''
}

function statusBadgeMeta(status) {
  const s = String(status || '').toUpperCase()
  switch (s) {
    case 'APPROVED':
      return { text: '已确认', cls: 'is-approved' }
    case 'EXECUTED':
      return { text: '已执行', cls: 'is-executed' }
    case 'REJECTED':
      return { text: '已取消', cls: 'is-rejected' }
    case 'EXPIRED':
      return { text: '已过期', cls: 'is-expired' }
    default:
      return { text: '待确认', cls: 'is-pending' }
  }
}

function riskLabel(riskLevel) {
  const r = String(riskLevel || '').toUpperCase()
  if (r === 'HIGH_RISK') return '高风险'
  if (r === 'WRITE') return '写操作'
  return '只读'
}

function formatNavigateLabel(action) {
  if (action?.label) return action.label
  const key = action?.target || action?.page || ''
  return PAGE_LABELS[key] || key || '目标页面'
}

function createAssistantMessage(overrides = {}) {
  return {
    key: nextKey('assistant'),
    role: 'ASSISTANT',
    content: '',
    thinking: '',
    thinkingExpanded: false,
    processExpanded: false,
    toolSteps: [],
    previews: [],
    confirmCards: [],
    uiActions: [],
    attachments: [],
    error: '',
    streaming: false,
    createdAt: new Date().toISOString(),
    ...overrides,
  }
}

function normalizeHistoryMessages(rows) {
  if (!Array.isArray(rows) || !rows.length) return []
  const result = []
  const pendingToolsByRun = new Map()

  const attachToolToTarget = (target, row) => {
    const tc = safeJsonParse(row.toolCallsJson, null)
    if (tc && typeof tc === 'object') {
      target.toolSteps.push({
        id: nextKey('tool'),
        toolName: tc.toolName || 'tool',
        riskLevel: tc.riskLevel || 'READ',
        args: tc.args ?? null,
        status: tc.ok === false ? 'error' : 'success',
        summary: tc.summary || row.content || '',
        durationMs: tc.durationMs ?? null,
        expanded: false,
      })
    }
    const cards = safeJsonParse(row.cardsJson, [])
    if (Array.isArray(cards)) {
      for (const card of cards) {
        if (!card || typeof card !== 'object') continue
        if (card.type === 'navigate') {
          target.uiActions.push(card)
        } else if (card.type === 'confirm_card') {
          target.confirmCards.push({
            ...card,
            submitting: false,
          })
        }
      }
    }
  }

  for (const row of rows) {
    if (row.role === 'USER') {
      const parsedAtts = safeJsonParse(row.attachmentsJson, [])
      const atts = Array.isArray(parsedAtts)
        ? parsedAtts.map(item =>
            typeof item === 'object' && item !== null
              ? item
              : { id: item, fileName: `附件 #${item}`, fileSize: 0, sheetSummary: '' },
          )
        : []
      result.push({
        key: `hist-${row.id}`,
        role: 'USER',
        runId: row.runId,
        content: row.content || '',
        createdAt: row.createdAt || '',
        attachments: atts,
        toolSteps: [],
        previews: [],
        confirmCards: [],
        uiActions: [],
        error: '',
        streaming: false,
      })
      continue
    }

    if (row.role === 'TOOL') {
      const runKey = row.runId ?? '__none__'
      if (!pendingToolsByRun.has(runKey)) pendingToolsByRun.set(runKey, [])
      pendingToolsByRun.get(runKey).push(row)
      continue
    }

    // ASSISTANT
    const msg = createAssistantMessage({
      key: `hist-${row.id}`,
      runId: row.runId,
      content: row.content || '',
      createdAt: row.createdAt || '',
    })

    const runKey = row.runId ?? '__none__'
    const toolRows = pendingToolsByRun.get(runKey)
    if (toolRows?.length) {
      for (const tr of toolRows) attachToolToTarget(msg, tr)
      pendingToolsByRun.delete(runKey)
    }

    const cards = safeJsonParse(row.cardsJson, [])
    if (Array.isArray(cards)) {
      for (const card of cards) {
        if (!card || typeof card !== 'object') continue
        if (card.type === 'confirm_card') {
          msg.confirmCards.push({
            actionId: card.actionId,
            toolName: card.toolName,
            riskLevel: card.riskLevel || 'HIGH_RISK',
            preview: card.preview || null,
            expiresAt: card.expiresAt || null,
            status: card.status || 'PENDING',
            submitting: false,
          })
        } else if (card.type === 'navigate') {
          msg.uiActions.push(card)
        }
      }
    }

    result.push(msg)
  }

  // Render any orphaned tool records without a trailing assistant message
  for (const [, toolRows] of pendingToolsByRun) {
    if (!toolRows.length) continue
    const orphan = createAssistantMessage({
      key: `hist-tools-${toolRows[0].id}`,
      runId: toolRows[0].runId,
      createdAt: toolRows[0].createdAt || '',
    })
    for (const tr of toolRows) attachToolToTarget(orphan, tr)
    result.push(orphan)
  }

  return result
}

function scrollToBottom(force = false) {
  if (!force && !userPinnedBottom) return
  nextTick(() => {
    const el = messageListRef.value
    if (el) {
      el.scrollTop = el.scrollHeight
    }
  })
}

function onScrollList() {
  const el = messageListRef.value
  if (!el) return
  const distance = el.scrollHeight - el.scrollTop - el.clientHeight
  userPinnedBottom = distance < 80
}

async function hydrateHistoryAttachments(seq) {
  const targetIds = new Set()
  for (const message of messages.value) {
    if (message.role !== 'USER' || !Array.isArray(message.attachments)) continue
    for (const att of message.attachments) {
      if (!att || typeof att !== 'object' || att.metaLoaded) continue
      const id = Number(att.id)
      if (!Number.isFinite(id) || id <= 0) continue
      if (!historyAttachmentCache.has(id)) targetIds.add(id)
    }
  }
  for (const id of targetIds) {
    if (seq !== historyRequestSeq) return
    try {
      const meta = await getAttachment(id)
      const kind = attachmentKind(meta)
      let previewUrl = ''
      if (kind === 'image') {
        try {
          const blob = await fetchAttachmentBlob(id)
          previewUrl = createObjectUrl(blob)
        } catch {
          previewUrl = ''
        }
      }
      historyAttachmentCache.set(id, { ...meta, id, kind, previewUrl, metaLoaded: true })
    } catch {
      historyAttachmentCache.set(id, {
        id,
        fileName: `附件 #${id}`,
        kind: 'file',
        metaLoaded: true,
        loadFailed: true,
      })
    }
  }
  if (seq !== historyRequestSeq) return
  for (const message of messages.value) {
    if (message.role !== 'USER' || !Array.isArray(message.attachments)) continue
    message.attachments = message.attachments.map(att => {
      const id = Number(att?.id)
      const cached = Number.isFinite(id) ? historyAttachmentCache.get(id) : null
      if (!cached) return { ...att, metaLoaded: true }
      return { ...att, ...cached, metaLoaded: true }
    })
  }
}

async function loadHistory(sessionId) {
  const seq = ++historyRequestSeq
  if (!sessionId) {
    messages.value = []
    return
  }
  loadingHistory.value = true
  try {
    const rows = await listMessages(sessionId, { limit: 100 })
    if (seq !== historyRequestSeq) return
    messages.value = normalizeHistoryMessages(rows)
    userPinnedBottom = true
    scrollToBottom(true)
    void hydrateHistoryAttachments(seq)
  } catch (err) {
    if (seq !== historyRequestSeq) return
    messages.value = []
    ElMessage.error(err?.message || '加载历史消息失败')
  } finally {
    if (seq === historyRequestSeq) loadingHistory.value = false
  }
}

watch(
  () => props.sessionId,
  (nextId, prevId) => {
    if (String(nextId ?? '') === String(prevId ?? '')) return
    if (skipNextHistoryLoadForId !== null && String(nextId) === String(skipNextHistoryLoadForId)) {
      skipNextHistoryLoadForId = null
      return
    }
    if (streaming.value) stopActiveStream(false)
    if (previewImage.value) previewImage.value = null
    attachments.value = []
    releaseAllAttachmentUrls()
    messages.value = []
    void loadHistory(nextId)
  },
  { immediate: true },
)

function buildSseHandlers(assistantMsg) {
  return {
    run_started(data) {
      if (data?.runId) activeRunId.value = data.runId
      streaming.value = true
      assistantMsg.streaming = true
      scrollToBottom()
    },
    thinking_delta(data) {
      const delta = data?.delta ?? data?.text ?? ''
      if (delta) {
        assistantMsg.thinking += delta
        scrollToBottom()
      }
    },
    tool_start(data) {
      assistantMsg.toolSteps.push({
        id: nextKey('tool'),
        toolCallId: data?.toolCallId || '',
        toolName: data?.toolName || 'tool',
        riskLevel: data?.riskLevel || 'READ',
        args: data?.args ?? null,
        status: 'running',
        summary: '',
        data: null,
        startedAt: Date.now(),
        durationMs: null,
        expanded: false,
      })
      scrollToBottom()
    },
    tool_result(data) {
      const toolName = data?.toolName || 'tool'
      const callId = data?.toolCallId || ''
      let step = null
      for (let i = assistantMsg.toolSteps.length - 1; i >= 0; i -= 1) {
        const candidate = assistantMsg.toolSteps[i]
        const idMatches = callId ? candidate.toolCallId === callId : true
        if (idMatches && candidate.status === 'running' && candidate.toolName === toolName) {
          step = candidate
          break
        }
      }
      if (step) {
        step.status = data?.ok === false ? 'error' : 'success'
        step.summary = data?.summary || ''
        step.data = data?.data ?? null
        step.durationMs = step.startedAt ? Math.max(0, Date.now() - step.startedAt) : null
      } else {
        assistantMsg.toolSteps.push({
          id: nextKey('tool'),
          toolName,
          riskLevel: 'READ',
          args: null,
          status: data?.ok === false ? 'error' : 'success',
          summary: data?.summary || '',
          data: data?.data ?? null,
          durationMs: null,
          expanded: false,
        })
      }
      const preview = extractPreviewTable(data?.data, data?.summary || toolName)
      if (preview) {
        assistantMsg.previews.push(preview)
      }
      scrollToBottom()
    },
    confirm_required(data) {
      assistantMsg.confirmCards.push({
        actionId: data?.actionId,
        toolName: data?.toolName || 'unknown',
        riskLevel: data?.riskLevel || 'HIGH_RISK',
        preview: data?.preview || null,
        expiresAt: data?.expiresAt || null,
        status: data?.status || 'PENDING',
        submitting: false,
      })
      assistantMsg.streaming = false
      emit('pending-change')
      scrollToBottom(true)
    },
    content_delta(data) {
      const delta = data?.delta ?? ''
      if (delta) {
        assistantMsg.content += delta
        scrollToBottom()
      }
    },
    ui_action(data) {
      if (data && typeof data === 'object') {
        assistantMsg.uiActions.push(data)
        emitUiAction(data)
        scrollToBottom()
      }
    },
    run_completed(data) {
      if (!assistantMsg.content && data?.content) {
        assistantMsg.content = data.content
      }
      assistantMsg.streaming = false
      streaming.value = false
      activeRunId.value = null
      emit('session-updated')
      scrollToBottom()
    },
    run_error(data) {
      assistantMsg.error = data?.message || '执行失败'
      assistantMsg.streaming = false
      streaming.value = false
      activeRunId.value = null
      emit('session-updated')
      scrollToBottom(true)
    },
  }
}

async function resolveSessionId() {
  if (props.sessionId) return props.sessionId
  if (typeof props.ensureSession === 'function') {
    let createdId = null
    try {
      const id = await props.ensureSession(idFromHost => {
        createdId = idFromHost
        skipNextHistoryLoadForId = idFromHost
      })
      if (id) {
        if (createdId === null) skipNextHistoryLoadForId = id
      } else if (createdId !== null && String(skipNextHistoryLoadForId) === String(createdId)) {
        skipNextHistoryLoadForId = null
      }
      return id || null
    } catch (err) {
      if (createdId !== null && String(skipNextHistoryLoadForId) === String(createdId)) {
        skipNextHistoryLoadForId = null
      }
      throw err
    }
  }
  return null
}

async function sendMessage(presetText, options = {}) {
  if (streaming.value || sendingLock) return
  const reuseUserTurn = options?.reuseUserTurn === true
  const text = (typeof presetText === 'string' ? presetText : draft.value).trim()
  const reuseAttachments = reuseUserTurn && Array.isArray(options?.regenerateAttachments)
    ? options.regenerateAttachments
    : []
  const sendingAttachments = reuseUserTurn ? [...reuseAttachments] : [...attachments.value]
  if (!text && countImageAttachments(sendingAttachments) === 0) return

  sendingLock = true
  let targetSessionId = props.sessionId
  let controller = null
  let assistantMsg = null
  try {
    try {
      targetSessionId = await resolveSessionId()
    } catch (err) {
      ElMessage.error(err?.message || '创建会话失败')
      return
    }
    if (!targetSessionId) {
      ElMessage.warning('请先新建或选择一个会话')
      return
    }

    if (!reuseUserTurn) {
      if (typeof presetText !== 'string') draft.value = ''
      attachments.value = []
      resetTextareaHeight()
    }

    const userMsg = {
      key: nextKey('user'),
      role: 'USER',
      content: text,
      createdAt: new Date().toISOString(),
      attachments: sendingAttachments,
      toolSteps: [],
      previews: [],
      confirmCards: [],
      uiActions: [],
      error: '',
      streaming: false,
    }
    assistantMsg = createAssistantMessage({ streaming: true })

    if (reuseUserTurn) {
      messages.value.push(assistantMsg)
      assistantMsg = messages.value[messages.value.length - 1]
    } else {
      messages.value.push(userMsg, assistantMsg)
    }
    // 必须改用响应式代理，否则对原始对象的修改不会触发视图更新（表现为一次性输出）
    assistantMsg = messages.value[messages.value.length - 1]
    userPinnedBottom = true
    scrollToBottom(true)

    controller = new AbortController()
    activeAbortController = controller
    streaming.value = true

    await streamChat(
      targetSessionId,
      {
        message: text,
        pageContext: getPageContext() || undefined,
        attachmentIds: sendingAttachments.map(item => item.id),
      },
      buildSseHandlers(assistantMsg),
      controller.signal,
    )
  } catch (err) {
    if (!assistantMsg) return
    if (err?.name === 'AbortError') {
      if (!assistantMsg.content && !assistantMsg.error) {
        assistantMsg.content = '已停止生成。'
      }
    } else {
      assistantMsg.error = err?.message || '发送失败，请稍后重试'
    }
  } finally {
    sendingLock = false
    if (assistantMsg) {
      assistantMsg.streaming = false
      assistantMsg.createdAt = new Date().toISOString()
    }
    if (controller && activeAbortController === controller) {
      activeAbortController = null
      streaming.value = false
      activeRunId.value = null
    }
    emit('session-updated')
    scrollToBottom()
  }
}

function stopActiveStream(notifyBackend = true) {
  const runId = activeRunId.value
  const controller = activeAbortController
  activeAbortController = null
  if (controller) controller.abort()
  if (notifyBackend && runId) {
    void cancelRun(runId).catch(() => {})
  }
  streaming.value = false
  activeRunId.value = null
  for (let i = messages.value.length - 1; i >= 0; i -= 1) {
    if (messages.value[i].streaming) {
      messages.value[i].streaming = false
    }
  }
}

async function handleDecision(card, decision) {
  if (!card || card.submitting || card.status !== 'PENDING' || streaming.value) return
  card.submitting = true

  let assistantMsg = createAssistantMessage({ streaming: true })
  messages.value.push(assistantMsg)
  assistantMsg = messages.value[messages.value.length - 1]
  userPinnedBottom = true
  scrollToBottom(true)

  const controller = new AbortController()
  activeAbortController = controller
  streaming.value = true

  const handlers = buildSseHandlers(assistantMsg)
  const baseToolResult = handlers.tool_result
  const baseRunError = handlers.run_error
  let sawError = false
  let shouldReloadHistory = false
  try {
    await streamDecision(card.actionId, decision, {
      ...handlers,
      tool_result(data) {
        baseToolResult(data)
        if (data?.ok === false) {
          sawError = true
        } else if (decision === 'APPROVE' && data?.ok) {
          card.status = 'EXECUTED'
        }
      },
      run_error(data) {
        sawError = true
        baseRunError(data)
      },
    }, controller.signal)
    if (card.status === 'PENDING' && !sawError) {
      card.status = decision === 'APPROVE' ? 'APPROVED' : 'REJECTED'
    }
  } catch (err) {
    if (err?.name === 'AbortError') {
      if (!assistantMsg.content) assistantMsg.content = '已停止执行。'
    } else {
      const msg = err?.message || '操作提交失败'
      assistantMsg.error = msg
      if (err?.status === 409) {
        if (msg.includes('过期')) {
          card.status = 'EXPIRED'
        } else {
          ElMessage.warning(msg || '该操作状态已变更（已处理或已过期）')
          shouldReloadHistory = true
        }
      } else if (msg.includes('过期')) {
        card.status = 'EXPIRED'
      }
    }
  } finally {
    card.submitting = false
    assistantMsg.streaming = false
    assistantMsg.createdAt = new Date().toISOString()
    if (activeAbortController === controller) {
      activeAbortController = null
      streaming.value = false
      activeRunId.value = null
    }
    emit('pending-change')
    if (shouldReloadHistory && props.sessionId) {
      void loadHistory(props.sessionId)
    }
    scrollToBottom()
  }
}

function createObjectUrl(blob) {
  const url = URL.createObjectURL(blob)
  objectUrls.add(url)
  return url
}

function releaseObjectUrl(url) {
  if (!url || !objectUrls.has(url)) return
  URL.revokeObjectURL(url)
  objectUrls.delete(url)
}

function releaseAllAttachmentUrls() {
  for (const url of objectUrls) {
    URL.revokeObjectURL(url)
  }
  objectUrls.clear()
  historyAttachmentCache.clear()
}

async function loadCapabilities() {
  try {
    const res = await getCapabilities()
    visionEnabled.value = Boolean(res?.visionEnabled)
    visionModelName.value = res?.visionModelName || ''
  } catch {
    visionEnabled.value = false
    visionModelName.value = ''
  } finally {
    visionLoaded.value = true
  }
}

function validateFile(file) {
  const res = validateAttachmentFile(file, {
    visionEnabled: visionEnabled.value,
    imageCount: pendingImageCount.value,
  })
  return res.ok ? '' : res.error
}

function ensureImageFileName(file, prefix = '粘贴图片') {
  if (file?.name && fileExtension(file.name)) return file
  const suffix = screenshotFileName(new Date()).replace('屏幕截图_', '')
  return new File([file], `${prefix}_${suffix}`, { type: file.type || 'image/png' })
}

async function processFileUpload(file) {
  const errorMsg = validateFile(file)
  if (errorMsg) {
    ElMessage.warning(errorMsg)
    return false
  }
  const kind = fileKind(file) || 'file'
  uploading.value = true
  try {
    const targetSessionId = await resolveSessionId()
    const res = await uploadAttachment(file, targetSessionId)
    const resolvedKind = res?.kind === 'image' || kind === 'image' ? 'image' : 'file'
    const item = {
      id: res.id,
      fileName: res.fileName || file.name,
      kind: resolvedKind,
      fileSize: res.fileSize ?? file.size,
      contentType: res.contentType || file.type || '',
      width: res.width ?? res.parsedMeta?.width,
      height: res.height ?? res.parsedMeta?.height,
      sheetSummary: resolvedKind === 'image' ? '' : summarizeSheetMeta(res.parsedMeta),
    }
    if (resolvedKind === 'image') {
      item.previewUrl = createObjectUrl(file)
    }
    attachments.value.push(item)
    ElMessage.success(resolvedKind === 'image'
      ? `已添加图片：${item.fileName}`
      : `已上传附件：${item.fileName}`)
    return true
  } catch (err) {
    ElMessage.error(err?.message || '附件上传失败')
    return false
  } finally {
    uploading.value = false
  }
}

async function processFiles(files) {
  const list = Array.from(files || []).filter(Boolean)
  for (const raw of list) {
    if (uploading.value || streaming.value) break
    const file = fileKind(raw) === 'image' ? ensureImageFileName(raw) : raw
    const ok = await processFileUpload(file)
    if (!ok && list.length > 1) {
      // Keep processing other dropped files while surfacing the first validation warning.
    }
  }
}

function triggerFilePick() {
  if (uploading.value || streaming.value) return
  fileInputRef.value?.click()
}

function onFileChange(event) {
  const files = Array.from(event.target?.files || [])
  if (event.target) event.target.value = ''
  if (files.length) void processFiles(files)
}

function onDragEnter() {
  if (uploading.value || streaming.value) return
  dragDepth += 1
  dragActive.value = true
}

function onDragLeave() {
  dragDepth = Math.max(0, dragDepth - 1)
  if (dragDepth === 0) dragActive.value = false
}

function onDropFiles(event) {
  dragDepth = 0
  dragActive.value = false
  if (uploading.value || streaming.value) return
  const files = Array.from(event.dataTransfer?.files || [])
  if (files.length) void processFiles(files)
}

function onComposerPaste(event) {
  if (uploading.value || streaming.value) return
  const items = event.clipboardData?.items
  if (!items?.length) return
  const images = []
  for (const item of items) {
    if (item.kind !== 'file') continue
    const file = item.getAsFile?.()
    if (!file) continue
    const isImageMime = String(file.type || '').toLowerCase().startsWith('image/')
    if (fileKind(file) === 'image' || isImageMime) {
      images.push(ensureImageFileName(file))
    }
  }
  if (!images.length) return
  event.preventDefault()
  void processFiles(images)
}

async function captureScreenshot() {
  if (uploading.value || streaming.value || screenshotCapturing.value) return
  if (!visionEnabled.value) {
    ElMessage.warning(imageToolsBlockedReason.value || '尚未配置多模态模型')
    return
  }
  if (pendingImageCount.value >= MAX_IMAGES_PER_MESSAGE) {
    ElMessage.warning(`每条消息最多支持 ${MAX_IMAGES_PER_MESSAGE} 张图片`)
    return
  }
  if (!navigator.mediaDevices?.getDisplayMedia) {
    ElMessage.warning('当前浏览器不支持屏幕截图，请改用上传图片')
    return
  }
  screenshotCapturing.value = true
  let stream = null
  try {
    stream = await navigator.mediaDevices.getDisplayMedia({
      video: { frameRate: 5 },
      audio: false,
    })
    const video = document.createElement('video')
    video.muted = true
    video.playsInline = true
    video.srcObject = stream
    await new Promise(resolve => {
      if (video.readyState >= 2) {
        resolve()
        return
      }
      let settled = false
      const done = () => {
        if (settled) return
        settled = true
        resolve()
      }
      video.onloadeddata = done
      setTimeout(done, 1500)
    })
    await video.play().catch(() => {})
    await new Promise(resolve => requestAnimationFrame(() => resolve()))
    const vw = video.videoWidth || 0
    const vh = video.videoHeight || 0
    if (!vw || !vh) {
      throw new Error('未获取到屏幕画面')
    }
    const maxSide = 2560
    const scale = Math.min(1, maxSide / Math.max(vw, vh))
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round(vw * scale))
    canvas.height = Math.max(1, Math.round(vh * scale))
    const ctx = canvas.getContext('2d')
    if (!ctx) throw new Error('当前浏览器无法生成截图')
    ctx.drawImage(video, 0, 0, canvas.width, canvas.height)
    const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/png'))
    if (!blob) throw new Error('截图生成失败')
    const file = new File([blob], screenshotFileName(new Date()), { type: 'image/png' })
    await processFileUpload(file)
  } catch (err) {
    if (err?.name === 'NotAllowedError' || err?.name === 'AbortError') {
      return
    }
    ElMessage.error(err?.message || '截图失败，请重试')
  } finally {
    if (stream) {
      for (const track of stream.getTracks()) {
        try {
          track.stop()
        } catch {
          // Ignore stop failures after capture.
        }
      }
    }
    screenshotCapturing.value = false
  }
}

function removeAttachment(index) {
  const removed = attachments.value[index]
  if (removed?.previewUrl) releaseObjectUrl(removed.previewUrl)
  attachments.value.splice(index, 1)
}

function openImagePreview(att) {
  if (!att?.previewUrl) return
  previewImage.value = {
    url: att.previewUrl,
    fileName: att.fileName || '图片预览',
  }
}

function closeImagePreview() {
  previewImage.value = null
}

function onTextareaKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    void sendMessage()
  }
}

function autoResizeTextarea() {
  const el = textareaRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = `${Math.min(el.scrollHeight, 136)}px`
}

function resetTextareaHeight() {
  nextTick(() => {
    const el = textareaRef.value
    if (el) el.style.height = 'auto'
  })
}

function onNavigateCard(action) {
  emitUiAction(action)
}

function toolLabel(name) {
  return TOOL_LABELS[name] || name || '工具调用'
}

function processInfo(msg) {
  const steps = Array.isArray(msg.toolSteps) ? msg.toolSteps : []
  const hasSteps = steps.length > 0
  const running = steps.some(step => step.status === 'running')
  const failed = steps.filter(step => step.status === 'error').length
  let totalMs = 0
  let hasDuration = false
  for (const step of steps) {
    if (typeof step.durationMs === 'number' && step.durationMs >= 0) {
      totalMs += step.durationMs
      hasDuration = true
    }
  }
  let title = ''
  if (hasSteps) {
    if (running) {
      const done = steps.filter(step => step.status !== 'running').length
      title = done
        ? `正在执行 ${steps.length} 个步骤（已完成 ${done} 个）`
        : `正在执行 ${steps.length} 个步骤`
    } else {
      title = `已完成 ${steps.length} 个步骤`
      if (failed) title += `，其中 ${failed} 步失败`
    }
  } else if (msg.thinking) {
    title = msg.streaming ? '正在思考' : '思考过程'
  }
  return {
    hasSteps,
    hasProcess: hasSteps || !!msg.thinking,
    running,
    title,
    duration: hasSteps && !running && hasDuration ? formatStepDuration(totalMs) : '',
  }
}

function stepDurationText(step) {
  if (typeof step.durationMs === 'number' && step.durationMs >= 0) {
    return `${Math.round(step.durationMs)}ms`
  }
  return step.status === 'running' ? '执行中' : ''
}

const segmentCache = new Map()

function answerSegments(msg) {
  const content = msg.content || ''
  const cacheKey = `${msg.streaming ? 'stream' : 'done'}:${content}`
  const cached = segmentCache.get(cacheKey)
  if (cached) return cached
  const segments = splitAnswerSegments(content, !!msg.streaming).map(segment => (
    segment.kind === 'markdown'
      ? { kind: 'markdown', html: renderSafeMarkdown(segment.content) }
      : segment
  ))
  if (segmentCache.size >= 120) segmentCache.clear()
  segmentCache.set(cacheKey, segments)
  return segments
}

const copiedKey = ref('')
let copiedTimer = null

async function writeClipboard(text) {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // 降级到下面的 execCommand 方式
  }
  try {
    const helper = document.createElement('textarea')
    helper.value = text
    helper.setAttribute('readonly', '')
    helper.style.position = 'fixed'
    helper.style.opacity = '0'
    document.body.appendChild(helper)
    helper.select()
    const copied = document.execCommand('copy')
    document.body.removeChild(helper)
    return copied
  } catch {
    return false
  }
}

async function onMarkdownClick(event) {
  const btn = event.target?.closest?.('.md-code-copy')
  if (!btn) return
  const code = btn.closest('.md-code-wrap')?.querySelector('pre code')
  const text = code?.textContent || ''
  if (!text) return
  const copied = await writeClipboard(text)
  if (!copied) {
    ElMessage.warning('复制失败，请手动选择文本复制')
    return
  }
  btn.textContent = '已复制'
  btn.classList.add('is-done')
  setTimeout(() => {
    if (btn.isConnected) {
      btn.textContent = '复制'
      btn.classList.remove('is-done')
    }
  }, 1600)
}

async function copyReply(msg) {
  const text = stripAnswerUi(msg.content || '')
  if (!text) return
  const copied = await writeClipboard(text)
  if (!copied) {
    ElMessage.warning('复制失败，请手动选择文本复制')
    return
  }
  copiedKey.value = msg.key
  ElMessage.success('已复制回复内容')
  clearTimeout(copiedTimer)
  copiedTimer = setTimeout(() => {
    if (copiedKey.value === msg.key) copiedKey.value = ''
  }, 1800)
}

function regenerateReply(msg) {
  if (streaming.value) return
  const index = messages.value.findIndex(item => item.key === msg.key)
  if (index < 0) return
  let userIndex = index - 1
  while (userIndex >= 0 && messages.value[userIndex].role !== 'USER') {
    userIndex -= 1
  }
  if (userIndex < 0) return
  const userMessage = messages.value[userIndex]
  const question = userMessage.content || ''
  const previousAttachments = Array.isArray(userMessage.attachments) ? [...userMessage.attachments] : []
  if (!question && countImageAttachments(previousAttachments) === 0) return
  messages.value.splice(index)
  void sendMessage(question, { reuseUserTurn: true, regenerateAttachments: previousAttachments })
}

function onChoiceSend(text) {
  const value = String(text || '').trim()
  if (!value || streaming.value) return
  void sendMessage(value)
}

function isNumericPreviewColumn(preview, colIndex) {
  const rows = preview.rows || []
  if (!rows.length) return false
  let seen = 0
  for (const row of rows) {
    const raw = readRowCell(row, preview.columns[colIndex])
    if (raw === null || raw === undefined || raw === '') continue
    seen += 1
    if (typeof raw === 'number') continue
    if (!/^[-+]?[\d,]+(?:\.\d+)?%?$/.test(String(raw).trim())) return false
  }
  return seen > 0
}

onMounted(() => {
  void loadCapabilities()
})

onBeforeUnmount(() => {
  clearTimeout(copiedTimer)
  if (activeAbortController) {
    activeAbortController.abort()
    activeAbortController = null
  }
  releaseAllAttachmentUrls()
})
</script>

<template>
  <div
    class="agent-chat-panel"
    :class="{ 'is-dragging': dragActive }"
    @dragenter.prevent="onDragEnter"
    @dragover.prevent="dragActive = !uploading && !streaming"
    @dragleave.prevent="onDragLeave"
    @drop.prevent="onDropFiles"
  >
    <div v-if="dragActive" class="drop-overlay">
      <div class="drop-card">
        <span class="drop-icon" aria-hidden="true">📎</span>
        <strong>松开以上传文件或图片</strong>
        <small>支持 Excel / CSV（20MB）与 PNG / JPG / WEBP 图片（10MB）</small>
      </div>
    </div>

    <div class="context-bar">
      <span class="context-pill" :class="{ 'is-global': !contextLabel }">
        <span class="context-dot" aria-hidden="true"></span>
        <span>{{ contextLabel || '全局模式' }}</span>
      </span>
      <span v-if="sessionTitle" class="session-label" :title="sessionTitle">{{ sessionTitle }}</span>
    </div>

    <div ref="messageListRef" class="message-stream" v-loading="loadingHistory" @scroll="onScrollList">
      <div v-if="!loadingHistory && messages.length === 0" class="welcome-state">
        <div class="welcome-emblem" aria-hidden="true">✦</div>
        <h3>你好，我是 DataSphere AI 助手</h3>
        <p>可以帮你查询数据源与审计日志、导入 Excel 到数据字典、诊断或操作 BI 大屏，关键写操作会先请求你的确认。</p>
      </div>

      <article
        v-for="msg in messages"
        :key="msg.key"
        class="message-row"
        :class="msg.role === 'USER' ? 'is-user' : 'is-assistant'"
      >
        <!-- 用户消息：保留蓝色气泡 -->
        <template v-if="msg.role === 'USER'">
          <time
            v-if="msg.createdAt"
            class="msg-time"
            :datetime="msg.createdAt"
            :title="formatMessageFullTime(msg.createdAt)"
          >{{ formatMessageTime(msg.createdAt) }}</time>
          <div
            class="user-bubble"
            :class="{ 'is-images-only': !msg.content && countImageAttachments(msg.attachments) > 0 }"
          >
            <div
              v-if="msg.attachments && msg.attachments.length"
              class="msg-attachments"
              :class="{
                'has-images': countImageAttachments(msg.attachments) > 0,
                'images-single': countImageAttachments(msg.attachments) === 1,
              }"
            >
              <template v-for="att in msg.attachments" :key="att.id">
                <button
                  v-if="isImageAttachment(att) && att.previewUrl"
                  type="button"
                  class="bubble-image"
                  :title="`点击放大：${att.fileName || '图片'}`"
                  :aria-label="`查看图片 ${att.fileName || ''}`"
                  @click="openImagePreview(att)"
                >
                  <img :src="att.previewUrl" :alt="att.fileName || '图片'" loading="lazy" />
                </button>
                <span v-else class="attachment-chip readonly">
                  <span class="chip-icon" aria-hidden="true">{{ isImageAttachment(att) ? '🖼' : '📄' }}</span>
                  <span class="chip-name" :title="att.fileName">{{ att.fileName }}</span>
                  <small v-if="att.sheetSummary || (att.fileSize && !isImageAttachment(att))">
                    {{ [att.sheetSummary, formatBytes(att.fileSize)].filter(Boolean).join(' · ') }}
                  </small>
                </span>
              </template>
            </div>
            <div v-if="msg.content" class="user-text">{{ msg.content }}</div>
          </div>
        </template>

        <!-- 助手回复：去卡片化，直接排在面板白底上 -->
        <div v-else class="msg-assistant">
          <time
            v-if="msg.createdAt"
            class="msg-time msg-time-assistant"
            :datetime="msg.createdAt"
            :title="formatMessageFullTime(msg.createdAt)"
          >{{ formatMessageTime(msg.createdAt) }}</time>
          <!-- 执行过程：折叠为一行，点击展开时间线 -->
          <div v-if="processInfo(msg).hasProcess" class="process-block">
            <button
              type="button"
              class="process-toggle"
              :class="{ open: msg.processExpanded }"
              :aria-expanded="msg.processExpanded ? 'true' : 'false'"
              @click="msg.processExpanded = !msg.processExpanded"
            >
              <span v-if="processInfo(msg).running" class="process-spinner" aria-hidden="true">
                <span class="spinner"></span>
              </span>
              <svg v-else class="process-check" viewBox="0 0 16 16" aria-hidden="true">
                <circle cx="8" cy="8" r="6.2" />
                <path d="m5.2 8.2 1.9 1.9 3.7-3.8" />
              </svg>
              <span>{{ processInfo(msg).title }}</span>
              <template v-if="processInfo(msg).duration">
                <span class="process-sep" aria-hidden="true"></span>
                <span>{{ processInfo(msg).duration }}</span>
              </template>
              <svg class="process-caret" viewBox="0 0 16 16" aria-hidden="true">
                <path d="m4 6 4 4 4-4" />
              </svg>
            </button>
            <div v-if="msg.processExpanded" class="process-panel">
              <div v-if="msg.thinking" class="process-thinking">{{ msg.thinking }}</div>
              <div v-for="step in msg.toolSteps" :key="step.id" class="process-step-wrap">
                <button
                  type="button"
                  class="process-step"
                  :class="`is-${step.status}`"
                  :aria-expanded="step.expanded ? 'true' : 'false'"
                  @click="step.expanded = !step.expanded"
                >
                  <span class="step-main">
                    <span class="step-name">{{ toolLabel(step.toolName) }}</span>
                    <span class="step-tag">{{ step.toolName }}</span>
                  </span>
                  <span v-if="step.riskLevel && step.riskLevel !== 'READ'" class="step-risk">
                    {{ riskLabel(step.riskLevel) }}
                  </span>
                  <span v-if="stepDurationText(step)" class="step-dur">{{ stepDurationText(step) }}</span>
                </button>
                <div v-if="step.expanded" class="step-detail">
                  <div v-if="step.args !== null && step.args !== undefined" class="step-kv">
                    <label>参数</label>
                    <pre>{{ formatJson(step.args) }}</pre>
                  </div>
                  <div v-if="step.summary" class="step-kv">
                    <label>结果</label>
                    <p>{{ step.summary }}</p>
                  </div>
                  <div v-if="step.status === 'error' && !step.summary" class="step-kv">
                    <label>状态</label>
                    <p>执行失败</p>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- 回复正文：Markdown + answer-ui 富数据块 -->
          <template v-for="(segment, segIndex) in answerSegments(msg)" :key="segIndex">
            <div
              v-if="segment.kind === 'markdown'"
              class="markdown-body answer-text"
              v-html="segment.html"
              @click="onMarkdownClick"
            ></div>
            <AgentRichBlocks
              v-else
              :blocks="segment.blocks"
              :streaming="msg.streaming || streaming"
              @choose="onChoiceSend"
            />
          </template>

          <div
            v-if="msg.streaming && !msg.content && !msg.toolSteps.length && !msg.confirmCards.length"
            class="typing-indicator"
          >
            <span></span><span></span><span></span>
          </div>

          <!-- 工具预览表格：行内表格样式 -->
          <div v-for="(preview, pIdx) in msg.previews" :key="pIdx" class="rich-block preview-block">
            <div class="block-head">
              <span class="block-title">{{ preview.title || '数据预览' }}</span>
              <span v-if="preview.rows.length" class="block-note">{{ preview.rows.length }} 行</span>
            </div>
            <div v-if="preview.summary && preview.summary !== preview.title" class="preview-summary">
              {{ preview.summary }}
            </div>
            <div v-if="preview.warnings && preview.warnings.length" class="preview-warnings">
              <div v-for="(w, wi) in preview.warnings" :key="wi">⚠ {{ w }}</div>
            </div>
            <div v-if="preview.columns.length && preview.rows.length" class="rich-table-wrap">
              <table class="rich-table">
                <thead>
                  <tr>
                    <th
                      v-for="(col, ci) in preview.columns"
                      :key="ci"
                      :class="{ 'is-num': isNumericPreviewColumn(preview, ci) }"
                    >{{ columnLabel(col) }}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(row, ri) in preview.rows" :key="ri">
                    <td
                      v-for="(col, ci) in preview.columns"
                      :key="ci"
                      :class="{ 'is-num': isNumericPreviewColumn(preview, ci) }"
                    >{{ formatCellValue(readRowCell(row, col)) }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>

          <!-- 高风险确认卡 -->
          <div
            v-for="card in msg.confirmCards"
            :key="card.actionId"
            class="confirm-card"
            :class="statusBadgeMeta(card.status).cls"
          >
            <div class="confirm-head">
              <div class="confirm-title-wrap">
                <span class="risk-pill">{{ riskLabel(card.riskLevel) }}</span>
                <strong>{{ card.preview?.title || `确认执行：${card.toolName}` }}</strong>
              </div>
              <span class="status-badge" :class="statusBadgeMeta(card.status).cls">
                {{ statusBadgeMeta(card.status).text }}
              </span>
            </div>
            <p v-if="card.preview?.summary" class="confirm-summary">{{ card.preview.summary }}</p>
            <div v-if="card.preview?.warnings?.length" class="preview-warnings">
              <div v-for="(w, wi) in card.preview.warnings" :key="wi">⚠ {{ w }}</div>
            </div>
            <div
              v-if="card.preview?.columns?.length && card.preview?.rows?.length"
              class="rich-table-wrap confirm-table"
            >
              <table class="rich-table">
                <thead>
                  <tr>
                    <th v-for="(col, ci) in card.preview.columns" :key="ci">{{ columnLabel(col) }}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(row, ri) in card.preview.rows" :key="ri">
                    <td v-for="(col, ci) in card.preview.columns" :key="ci">
                      {{ formatCellValue(readRowCell(row, col)) }}
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div v-if="card.status === 'PENDING'" class="confirm-actions">
              <button
                type="button"
                class="confirm-btn"
                :disabled="card.submitting || streaming"
                @click="handleDecision(card, 'REJECT')"
              >取消</button>
              <button
                type="button"
                class="confirm-btn primary"
                :class="String(card.riskLevel).toUpperCase() === 'HIGH_RISK' ? 'is-danger' : 'is-warning'"
                :disabled="card.submitting || streaming"
                @click="handleDecision(card, 'APPROVE')"
              >
                <span v-if="card.submitting" class="spinner"></span>
                <span>{{ card.submitting ? '执行中' : '确认执行' }}</span>
              </button>
            </div>
          </div>

          <!-- 页面跳转：轻量「下一步」样式 -->
          <div
            v-for="(action, aIdx) in msg.uiActions.filter(a => a.type === 'navigate')"
            :key="aIdx"
            class="choice-block"
          >
            <button type="button" class="choice-btn" @click="onNavigateCard(action)">
              <span class="choice-main">
                <span class="choice-title">{{ action.title || `前往「${formatNavigateLabel(action)}」` }}</span>
                <span v-if="action.description" class="choice-desc">{{ action.description }}</span>
              </span>
              <svg class="choice-arrow" viewBox="0 0 16 16" aria-hidden="true">
                <path d="m6 3.5 4.5 4.5L6 12.5" />
              </svg>
            </button>
          </div>

          <div v-if="msg.error" class="msg-error">
            <span aria-hidden="true">⚠</span>
            <span>{{ msg.error }}</span>
          </div>

          <!-- 轻量操作条 -->
          <div v-if="msg.content && !msg.streaming && !msg.confirmCards.length" class="reply-actions">
            <button type="button" class="act-btn" @click="copyReply(msg)">
              <svg v-if="copiedKey !== msg.key" viewBox="0 0 16 16" aria-hidden="true">
                <path d="M5.2 5.2h6.2a1.6 1.6 0 0 1 1.6 1.6v5.4a1.6 1.6 0 0 1-1.6 1.6H5.2a1.6 1.6 0 0 1-1.6-1.6V6.8a1.6 1.6 0 0 1 1.6-1.6ZM10.8 5V3.8A1.3 1.3 0 0 0 9.5 2.5H3.8A1.3 1.3 0 0 0 2.5 3.8v5.7a1.3 1.3 0 0 0 1.3 1.3H5" />
              </svg>
              <svg v-else viewBox="0 0 16 16" aria-hidden="true">
                <path d="m3.5 8.4 2.9 2.9 6.1-6.5" />
              </svg>
              <span>{{ copiedKey === msg.key ? '已复制' : '复制' }}</span>
            </button>
            <button
              type="button"
              class="act-btn"
              :disabled="streaming"
              @click="regenerateReply(msg)"
            >
              <svg viewBox="0 0 16 16" aria-hidden="true">
                <path d="M13.2 8a5.2 5.2 0 1 1-1.6-3.7" />
                <path d="M13.4 2.4v2.8h-2.8" />
              </svg>
              <span>重新生成</span>
            </button>
          </div>
        </div>
      </article>
    </div>

    <footer class="composer-area">
      <div class="quick-chips" aria-label="快捷指令">
        <button
          v-for="chip in QUICK_PROMPTS"
          :key="chip"
          type="button"
          class="quick-chip"
          :disabled="streaming"
          @click="sendMessage(chip)"
        >
          {{ chip }}
        </button>
      </div>

      <div v-if="attachments.length" class="pending-attachments">
        <template v-for="(att, idx) in attachments" :key="att.id">
          <span v-if="att.kind === 'image'" class="pending-image-chip">
            <button
              type="button"
              class="pending-image-thumb"
              :title="`点击预览：${att.fileName}`"
              :aria-label="`预览图片 ${att.fileName}`"
              @click="openImagePreview(att)"
            >
              <img :src="att.previewUrl" :alt="att.fileName" />
            </button>
            <span class="pending-image-meta">
              <b :title="att.fileName">{{ att.fileName }}</b>
              <small>{{ [describeImageDimensions(att), formatBytes(att.fileSize)].filter(Boolean).join(' · ') }}</small>
            </span>
            <button
              type="button"
              class="chip-remove"
              title="移除图片"
              aria-label="移除图片"
              @click="removeAttachment(idx)"
            >
              ×
            </button>
          </span>
          <span v-else class="attachment-chip">
            <span class="chip-icon" aria-hidden="true">📎</span>
            <span class="chip-name" :title="att.fileName">{{ att.fileName }}</span>
            <small v-if="att.sheetSummary || att.fileSize">
              {{ [att.sheetSummary, formatBytes(att.fileSize)].filter(Boolean).join(' · ') }}
            </small>
            <button
              type="button"
              class="chip-remove"
              title="移除附件"
              aria-label="移除附件"
              @click="removeAttachment(idx)"
            >
              ×
            </button>
          </span>
        </template>
      </div>

      <div class="composer-box">
        <input
          ref="fileInputRef"
          type="file"
          class="hidden-file-input"
          accept=".xlsx,.xls,.csv,.png,.jpg,.jpeg,.webp"
          multiple
          @change="onFileChange"
        />
        <button
          type="button"
          class="attach-btn"
          :disabled="uploading || streaming"
          :title="uploading ? '正在上传...' : (visionEnabled ? '上传 Excel / CSV / 图片（最大 20MB）' : '上传 Excel / CSV（最大 20MB）')"
          aria-label="上传文件或图片"
          @click="triggerFilePick"
        >
          <span v-if="uploading" class="spinner dark"></span>
          <svg v-else viewBox="0 0 20 20" aria-hidden="true">
            <path d="M14.8 9.2 9 15a3.5 3.5 0 0 1-5-5l6.6-6.6a2.3 2.3 0 0 1 3.3 3.3L7.3 13.3a1.2 1.2 0 0 1-1.7-1.7l5.8-5.8" />
          </svg>
        </button>
        <button
          type="button"
          class="attach-btn screenshot-btn"
          :class="{ 'is-unavailable': !visionEnabled }"
          :disabled="imageToolsDisabled"
          :title="visionEnabled
            ? (screenshotCapturing ? '正在截取屏幕...' : '截取屏幕并发送至对话')
            : (imageToolsBlockedReason || '尚未配置多模态模型')"
          aria-label="截取屏幕并发送至对话"
          @click="captureScreenshot"
        >
          <span v-if="screenshotCapturing" class="spinner dark"></span>
          <svg v-else viewBox="0 0 20 20" aria-hidden="true">
            <path d="M3.5 7V5.2A1.7 1.7 0 0 1 5.2 3.5H7M13 3.5h1.8a1.7 1.7 0 0 1 1.7 1.7V7M16.5 13v1.8a1.7 1.7 0 0 1-1.7 1.7H13M7 16.5H5.2a1.7 1.7 0 0 1-1.7-1.7V13" />
            <rect x="6.4" y="6.4" width="7.2" height="7.2" rx="1.2" />
          </svg>
        </button>
        <textarea
          ref="textareaRef"
          v-model="draft"
          rows="1"
          class="composer-textarea"
          placeholder="输入问题或指令… Enter 发送，Shift+Enter 换行"
          :disabled="streaming"
          @input="autoResizeTextarea"
          @keydown="onTextareaKeydown"
          @paste="onComposerPaste"
        ></textarea>
        <button
          v-if="streaming"
          type="button"
          class="send-btn stop"
          title="停止生成"
          aria-label="停止生成"
          @click="stopActiveStream(true)"
        >
          <svg viewBox="0 0 16 16" aria-hidden="true">
            <rect x="4" y="4" width="8" height="8" rx="1.5" />
          </svg>
          <span>停止</span>
        </button>
        <button
          v-else
          type="button"
          class="send-btn"
          :disabled="!canSend"
          title="发送"
          aria-label="发送消息"
          @click="sendMessage()"
        >
          <svg viewBox="0 0 20 20" aria-hidden="true">
            <path d="M10 15V5m0 0-4.5 4.5M10 5l4.5 4.5" />
          </svg>
        </button>
      </div>
    </footer>

    <teleport to="body">
      <div
        v-if="previewImage"
        class="image-preview-mask"
        role="dialog"
        aria-modal="true"
        aria-label="图片预览"
        @click="closeImagePreview"
      >
        <div class="image-preview-box" @click.stop>
          <button
            type="button"
            class="image-preview-close"
            title="关闭预览"
            aria-label="关闭预览"
            @click="closeImagePreview"
          >
            ×
          </button>
          <img class="image-preview-img" :src="previewImage.url" :alt="previewImage.fileName" />
          <div class="image-preview-name">{{ previewImage.fileName }}</div>
        </div>
      </div>
    </teleport>
  </div>
</template>

<style scoped>
.agent-chat-panel {
  position: relative;
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  min-width: 0;
  background: #ffffff;
}

/* ---------- 拖拽上传遮罩 ---------- */
.drop-overlay {
  position: absolute;
  inset: 8px;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 2px dashed var(--color-primary, #1677ff);
  border-radius: 8px;
  background: rgba(232, 243, 255, 0.95);
  pointer-events: none;
}

.drop-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  color: var(--color-primary-active, #0958d9);
  text-align: center;
}

.drop-icon {
  font-size: 28px;
}

.drop-card small {
  color: var(--ui-text-secondary, #475569);
  font-size: 12px;
}

/* ---------- 顶部上下文条 ---------- */
.context-bar {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px 2px;
  background: #ffffff;
}

.context-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  padding: 3px 9px;
  border-radius: 999px;
  background: #f4f7fb;
  border: 1px solid #e8eef6;
  color: var(--ui-text-secondary, #526071);
  font-size: 11.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.context-dot {
  width: 5px;
  height: 5px;
  flex: none;
  border-radius: 50%;
  background: var(--color-success, #059669);
}

.session-label {
  font-size: 11.5px;
  color: var(--ui-text-muted, #6b7787);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 150px;
}

/* ---------- 消息流 ---------- */
.message-stream {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 10px 12px 12px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  overscroll-behavior: contain;
  scrollbar-width: thin;
}

.message-stream::-webkit-scrollbar {
  width: 5px;
}

.message-stream::-webkit-scrollbar-thumb {
  background: #e3e8ef;
  border-radius: 999px;
}

.welcome-state {
  margin: auto 0;
  padding: 20px 14px;
  text-align: center;
  color: var(--ui-text-secondary, #526071);
}

.welcome-emblem {
  width: 44px;
  height: 44px;
  margin: 0 auto 12px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: var(--color-primary-soft, #e8f3ff);
  border: 1px solid #cfe5ff;
  color: var(--color-primary, #1677ff);
  font-size: 20px;
}

.welcome-state h3 {
  margin: 0 0 8px;
  font-size: 15px;
  color: var(--ui-text-primary, #1d2129);
}

.welcome-state p {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
}

.message-row {
  display: flex;
  min-width: 0;
}

.message-row.is-user {
  flex-direction: column;
  align-items: flex-end;
  justify-content: flex-start;
  gap: 3px;
}

.message-row.is-assistant {
  justify-content: flex-start;
  width: 100%;
}

/* ---------- 用户气泡 ---------- */
.user-bubble {
  max-width: 86%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 12px;
  border-radius: 10px 10px 2px 10px;
  background: var(--color-primary, #1677ff);
  color: #ffffff;
  box-shadow: 0 1px 2px rgba(22, 119, 255, 0.18);
}

.user-text {
  font-size: 13px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}

.user-bubble.is-images-only {
  padding: 7px;
  gap: 0;
}

.msg-attachments,
.pending-attachments {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  gap: 6px;
}

.msg-attachments.has-images {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
  width: 100%;
}

.msg-attachments.has-images.images-single {
  grid-template-columns: minmax(0, 176px);
}

.bubble-image {
  position: relative;
  display: block;
  width: 100%;
  aspect-ratio: 16 / 10;
  padding: 0;
  border: 1px solid rgba(255, 255, 255, 0.55);
  border-radius: 6px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.2);
  cursor: zoom-in;
  transition: transform 0.15s ease, border-color 0.15s ease;
}

.bubble-image:hover {
  border-color: #ffffff;
  transform: translateY(-1px);
}

.bubble-image img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.pending-image-chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  max-width: 100%;
  padding: 5px 7px 5px 5px;
  border: 1px solid #cfe2ff;
  border-radius: 8px;
  background: #f6faff;
  color: #1e4f8a;
}

.pending-image-thumb {
  flex: none;
  width: 48px;
  height: 38px;
  padding: 0;
  border: 1px solid #dbe6f5;
  border-radius: 5px;
  overflow: hidden;
  background: #ffffff;
  cursor: zoom-in;
}

.pending-image-thumb img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.pending-image-meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
  line-height: 1.35;
}

.pending-image-meta b {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11.5px;
  font-weight: 600;
  color: #23456f;
}

.pending-image-meta small {
  font-size: 10.5px;
  color: #7b8aa0;
  white-space: nowrap;
}

.attachment-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 100%;
  padding: 3px 8px;
  border-radius: 4px;
  background: var(--color-primary-soft, #e8f3ff);
  border: 1px solid #cfe5ff;
  color: #1e4f8a;
  font-size: 12px;
}

.attachment-chip.readonly {
  background: rgba(255, 255, 255, 0.18);
  border-color: rgba(255, 255, 255, 0.35);
  color: #ffffff;
}

.chip-name {
  max-width: 160px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}

.attachment-chip small {
  opacity: 0.8;
  font-size: 11px;
  white-space: nowrap;
}

.chip-remove {
  border: 0;
  background: transparent;
  color: inherit;
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
  padding: 0 2px;
  opacity: 0.7;
}

.chip-remove:hover {
  opacity: 1;
}

/* ---------- 助手回复：去卡片化 ---------- */
.msg-assistant {
  width: 100%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 9px;
}

/* ---------- 消息时间 ---------- */
.msg-time {
  display: inline-block;
  padding: 0 2px;
  font-size: 10.5px;
  line-height: 1.5;
  color: var(--ui-text-placeholder, #98a3b3);
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.01em;
  user-select: none;
}

.msg-time-assistant {
  margin-bottom: -4px;
}

/* ---------- 执行过程折叠 ---------- */
.process-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-self: stretch;
  min-width: 0;
}

.process-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  align-self: flex-start;
  padding: 3px 0;
  border: 0;
  background: transparent;
  color: var(--ui-text-muted, #6b7787);
  font-family: inherit;
  font-size: 12px;
  line-height: 1.4;
  cursor: pointer;
  transition: color 0.15s ease;
}

.process-toggle:hover {
  color: var(--ui-text-primary, #1d2129);
}

.process-check {
  width: 14px;
  height: 14px;
  flex: 0 0 14px;
  fill: none;
  stroke: var(--color-success, #059669);
  stroke-width: 1.9;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.process-spinner {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 14px;
  height: 14px;
  flex: 0 0 14px;
  color: var(--color-primary, #1677ff);
}

.process-sep {
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: #c5cdd8;
}

.process-caret {
  width: 12px;
  height: 12px;
  flex: none;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
  transition: transform 0.18s ease;
}

.process-toggle.open .process-caret {
  transform: rotate(180deg);
}

.process-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: -2px 0 2px 6px;
  padding-left: 12px;
  border-left: 1px solid #e8ecf2;
}

.process-thinking {
  font-size: 12px;
  line-height: 1.6;
  color: var(--ui-text-muted, #6b7787);
  white-space: pre-wrap;
  word-break: break-word;
}

.process-step-wrap {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.process-step {
  position: relative;
  width: 100%;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--ui-text-body, #4e5969);
  font-family: inherit;
  font-size: 12px;
  line-height: 1.45;
  text-align: left;
  cursor: pointer;
}

.process-step::before {
  content: '';
  position: absolute;
  left: -15px;
  top: 6px;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--color-success, #059669);
  box-shadow: 0 0 0 2px #ffffff;
}

.process-step.is-error::before {
  background: var(--color-danger, #dc2626);
}

.process-step.is-running::before {
  background: var(--color-primary, #1677ff);
  animation: process-pulse 1.1s infinite ease-in-out;
}

@keyframes process-pulse {
  0%, 100% {
    opacity: 0.45;
  }
  50% {
    opacity: 1;
  }
}

.step-main {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 6px;
  overflow: hidden;
}

.step-name {
  color: var(--ui-text-body, #4e5969);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.step-tag {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 10.5px;
  color: var(--ui-text-placeholder, #98a3b3);
}

.step-risk {
  flex: none;
  padding: 0 4px;
  border-radius: 4px;
  background: #fef3c7;
  color: #92400e;
  font-size: 10px;
  font-weight: 600;
}

.step-dur {
  flex: none;
  font-size: 11px;
  color: var(--ui-text-placeholder, #98a3b3);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.step-detail {
  padding: 6px 8px;
  border-radius: 6px;
  background: #f7f9fc;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.step-kv label {
  display: block;
  margin-bottom: 2px;
  font-size: 10.5px;
  font-weight: 600;
  color: #6b7787;
}

.step-kv pre,
.step-kv p {
  margin: 0;
  font-size: 11px;
  line-height: 1.45;
  color: #4e5969;
  white-space: pre-wrap;
  word-break: break-word;
}

.step-kv pre {
  max-height: 140px;
  overflow: auto;
  padding: 5px 6px;
  border-radius: 4px;
  background: #eef1f5;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

/* ---------- Markdown 正文 ---------- */
.markdown-body {
  min-width: 0;
  font-size: 13.5px;
  line-height: 1.72;
  color: var(--ui-text-primary, #1d2129);
  overflow-wrap: anywhere;
}

.markdown-body :deep(.md-p) {
  margin: 0;
}

.markdown-body :deep(.md-p + .md-p),
.markdown-body :deep(.md-heading + .md-p),
.markdown-body :deep(.md-list + .md-p),
.markdown-body :deep(.md-quote + .md-p),
.markdown-body :deep(.md-table-wrap + .md-p),
.markdown-body :deep(.md-code-wrap + .md-p),
.markdown-body :deep(.md-hr + .md-p) {
  margin-top: 9px;
}

.markdown-body :deep(.md-heading) {
  position: relative;
  margin: 16px 0 6px;
  padding-left: 11px;
  font-weight: 650;
  line-height: 1.45;
  color: var(--ui-text-primary, #1d2129);
}

.markdown-body :deep(.md-heading)::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0.32em;
  width: 3px;
  height: 1em;
  border-radius: 2px;
  background: var(--color-primary, #1677ff);
}

.markdown-body :deep(h3.md-heading) {
  font-size: 15px;
}

.markdown-body :deep(h4.md-heading) {
  font-size: 13.8px;
}

.markdown-body :deep(h4.md-heading)::before {
  background: #9cc2f5;
}

.markdown-body :deep(h5.md-heading) {
  padding-left: 0;
  margin-top: 12px;
  font-size: 13.2px;
  color: #334155;
}

.markdown-body :deep(h5.md-heading)::before {
  display: none;
}

.markdown-body :deep(strong) {
  font-weight: 650;
  color: var(--ui-text-primary, #1d2129);
}

.markdown-body :deep(del) {
  color: #94a3b8;
}

/* ---------- 列表：无序圆点 / 有序数字标签 / 任务复选 ---------- */
.markdown-body :deep(.md-list) {
  margin: 6px 0;
  padding: 0;
  list-style: none;
}

.markdown-body :deep(.md-list-nested) {
  margin: 4px 0 2px;
}

.markdown-body :deep(.md-li) {
  position: relative;
  margin: 4px 0;
  padding-left: 18px;
  line-height: 1.68;
}

.markdown-body :deep(.md-list-nested .md-li) {
  margin: 3px 0;
}

.markdown-body :deep(.md-ul > .md-li:not(.md-task)) {
  padding-left: 16px;
}

.markdown-body :deep(.md-ul > .md-li:not(.md-task))::before {
  content: '';
  position: absolute;
  left: 5px;
  top: 0.74em;
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: #9db4cd;
}

.markdown-body :deep(.md-ul .md-ul > .md-li:not(.md-task))::before {
  top: calc(0.74em - 1px);
  left: 4px;
  width: 4px;
  height: 4px;
  background: transparent;
  border: 1.2px solid #9db4cd;
}

.markdown-body :deep(.md-ol) {
  counter-reset: md-ol;
}

.markdown-body :deep(.md-ol > .md-li) {
  counter-increment: md-ol;
  padding-left: 26px;
}

.markdown-body :deep(.md-ol > .md-li)::before {
  content: counter(md-ol);
  position: absolute;
  left: 0;
  top: 2px;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  box-sizing: border-box;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 5px;
  background: #eaf3ff;
  color: var(--color-primary, #1677ff);
  font-size: 10.5px;
  font-weight: 650;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.markdown-body :deep(.md-list-nested .md-ol > .md-li)::before {
  background: #f1f6fe;
  color: #3b82f6;
}

.markdown-body :deep(.md-task) {
  padding-left: 22px;
}

.markdown-body :deep(.md-check) {
  position: absolute;
  left: 0;
  top: 4px;
  width: 13px;
  height: 13px;
  border: 1.5px solid #c3cedd;
  border-radius: 4px;
  background: #ffffff;
}

.markdown-body :deep(.md-check.is-on) {
  border-color: var(--color-primary, #1677ff);
  background: var(--color-primary, #1677ff);
}

.markdown-body :deep(.md-check.is-on)::after {
  content: '';
  position: absolute;
  left: 3.4px;
  top: 0.6px;
  width: 3.8px;
  height: 7px;
  border: solid #ffffff;
  border-width: 0 1.6px 1.6px 0;
  transform: rotate(45deg);
}

/* ---------- 引用与分隔线 ---------- */
.markdown-body :deep(.md-quote) {
  margin: 10px 0;
  padding: 7px 11px;
  border-left: 2px solid #a9c9f5;
  border-radius: 0 6px 6px 0;
  background: #f6f9fe;
  color: var(--ui-text-secondary, #526071);
  font-size: 13px;
  line-height: 1.65;
}

.markdown-body :deep(.md-quote-p) {
  margin: 0;
}

.markdown-body :deep(.md-quote-p + .md-quote-p) {
  margin-top: 5px;
}

.markdown-body :deep(.md-hr) {
  height: 1px;
  margin: 14px 0;
  border: 0;
  background: #e6ebf2;
}

/* ---------- 表格 ---------- */
.markdown-body :deep(.md-table-wrap) {
  max-width: 100%;
  margin: 10px 0;
  overflow-x: auto;
  border: 1px solid #dbe3ee;
  border-radius: 10px;
  background: #ffffff;
  scrollbar-width: thin;
}

.markdown-body :deep(.md-table-wrap)::-webkit-scrollbar {
  height: 5px;
}

.markdown-body :deep(.md-table-wrap)::-webkit-scrollbar-thumb {
  background: #e2e8f0;
  border-radius: 999px;
}

.markdown-body :deep(.md-table) {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  line-height: 1.5;
}

.markdown-body :deep(.md-table th),
.markdown-body :deep(.md-table td) {
  padding: 8px 11px;
  border-right: 1px solid #e4eaf2;
  border-bottom: 1px solid #e4eaf2;
}

.markdown-body :deep(.md-table th) {
  border-bottom-color: #d7e0ec;
  background: #f4f7fb;
  font-size: 11.5px;
  font-weight: 600;
  color: #5b6b80;
  text-align: left;
  white-space: nowrap;
}

.markdown-body :deep(.md-table td) {
  color: var(--ui-text-body, #4e5969);
  vertical-align: middle;
  white-space: nowrap;
}

.markdown-body :deep(.md-table th:last-child),
.markdown-body :deep(.md-table td:last-child) {
  border-right: 0;
}

.markdown-body :deep(.md-table tbody tr:last-child td) {
  border-bottom: 0;
}

.markdown-body :deep(.md-table tbody tr:hover td) {
  background: #f8fbff;
}

.markdown-body :deep(.md-table td:first-child:not(.is-num)) {
  color: var(--ui-text-primary, #1d2129);
  font-weight: 500;
}

.markdown-body :deep(.md-table .is-num) {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

/* ---------- 行内代码与代码块 ---------- */
.markdown-body :deep(.md-inline-code) {
  padding: 1px 5px;
  border: 1px solid #e6ebf2;
  border-radius: 5px;
  background: #f5f7fa;
  color: #0f172a;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
}

.markdown-body :deep(.md-code-wrap) {
  margin: 10px 0;
  overflow: hidden;
  border: 1px solid #1e293b;
  border-radius: 10px;
  background: #0f172a;
}

.markdown-body :deep(.md-code-bar) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 10px;
  border-bottom: 1px solid #1e293b;
  background: #0b1220;
}

.markdown-body :deep(.md-code-lang) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 10.5px;
  letter-spacing: 0.04em;
  color: #7b8aa3;
  text-transform: uppercase;
}

.markdown-body :deep(.md-code-copy) {
  padding: 1px 5px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #8fa0b8;
  font-family: inherit;
  font-size: 11px;
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease;
}

.markdown-body :deep(.md-code-copy:hover) {
  background: rgba(255, 255, 255, 0.08);
  color: #e2e8f0;
}

.markdown-body :deep(.md-code-copy.is-done) {
  color: #6ee7b7;
}

.markdown-body :deep(.md-code-block) {
  margin: 0;
  padding: 11px 12px;
  background: transparent;
  color: #dbe4f0;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.6;
  overflow-x: auto;
  tab-size: 2;
}

.markdown-body :deep(.md-code-block code) {
  font-family: inherit;
}

/* ---------- 行内数据块（预览表格 / 确认卡表格） ---------- */
.rich-block {
  min-width: 0;
  margin-top: 2px;
}

.block-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}

.block-title {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  font-weight: 600;
  color: var(--ui-text-primary, #1d2129);
}

.block-note {
  flex: none;
  font-size: 10.5px;
  color: var(--ui-text-placeholder, #98a3b3);
  white-space: nowrap;
}

.preview-summary {
  margin: -2px 0 5px;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--ui-text-muted, #6b7787);
}

.preview-warnings {
  margin-bottom: 5px;
  padding: 5px 8px;
  border: 1px solid #f5e3bf;
  border-radius: 6px;
  background: #fffbeb;
  color: #92400e;
  font-size: 11.5px;
  line-height: 1.45;
}

.rich-table-wrap {
  width: 100%;
  max-width: 100%;
  overflow-x: auto;
}

.rich-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  line-height: 1.45;
}

.rich-table th {
  padding: 6px 8px;
  border-bottom: 1px solid #e7ecf3;
  font-size: 11px;
  font-weight: 500;
  color: var(--ui-text-muted, #6b7787);
  text-align: left;
  white-space: nowrap;
}

.rich-table td {
  padding: 7px 8px;
  border-bottom: 1px solid #f0f3f8;
  color: var(--ui-text-body, #4e5969);
  vertical-align: middle;
  white-space: nowrap;
  max-width: 190px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.rich-table th:first-child,
.rich-table td:first-child {
  padding-left: 0;
}

.rich-table th:last-child,
.rich-table td:last-child {
  padding-right: 0;
}

.rich-table tbody tr:last-child td {
  border-bottom: 0;
  padding-bottom: 2px;
}

.rich-table th.is-num,
.rich-table td.is-num {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.confirm-table {
  margin-top: 2px;
}

/* ---------- 确认卡：浅暖底 + 左侧警示色条 ---------- */
.confirm-card {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 2px;
  padding: 11px 12px;
  border: 1px solid #f2e2c4;
  border-left: 2px solid #e0a33a;
  border-radius: 10px;
  background: #fffdf8;
}

.confirm-card.is-approved,
.confirm-card.is-executed {
  border-color: #cdebd8;
  border-left-color: #059669;
  background: #f6fbf8;
}

.confirm-card.is-rejected,
.confirm-card.is-expired {
  border-color: #e5e9f0;
  border-left-color: #98a3b3;
  background: #fafbfc;
}

.confirm-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.confirm-title-wrap {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-width: 0;
  font-size: 12.5px;
  color: var(--ui-text-primary, #1d2129);
}

.confirm-title-wrap strong {
  font-weight: 600;
}

.risk-pill {
  flex: none;
  padding: 1px 5px;
  border: 1px solid #f3d38c;
  border-radius: 4px;
  background: #fef3c7;
  color: #92400e;
  font-size: 10px;
  font-weight: 600;
}

.status-badge {
  flex: none;
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
  line-height: 1.5;
}

.status-badge.is-pending {
  background: #fef3c7;
  color: #92400e;
}

.status-badge.is-approved,
.status-badge.is-executed {
  background: #e7f7ee;
  color: #047857;
}

.status-badge.is-rejected,
.status-badge.is-expired {
  background: #eef1f5;
  color: #6b7787;
}

.confirm-summary {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--ui-text-secondary, #526071);
}

.confirm-actions {
  display: flex;
  justify-content: flex-end;
  gap: 7px;
  margin-top: 2px;
}

.confirm-btn {
  height: 27px;
  padding: 0 10px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 1px solid var(--color-border-strong, #d9dfe9);
  border-radius: 6px;
  background: #ffffff;
  color: var(--ui-text-secondary, #526071);
  font-family: inherit;
  font-size: 11.5px;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease;
}

.confirm-btn:hover:not(:disabled) {
  border-color: #c3ccd9;
  color: var(--ui-text-primary, #1d2129);
}

.confirm-btn.primary {
  color: #ffffff;
  font-weight: 500;
  border-color: transparent;
}

.confirm-btn.primary.is-danger {
  background: var(--color-danger, #dc2626);
}

.confirm-btn.primary.is-danger:hover:not(:disabled) {
  background: #b91c1c;
  color: #ffffff;
}

.confirm-btn.primary.is-warning {
  background: var(--color-warning, #d97706);
}

.confirm-btn.primary.is-warning:hover:not(:disabled) {
  background: #b45309;
  color: #ffffff;
}

.confirm-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

/* ---------- 页面跳转 / 下一步选择样式 ---------- */
.choice-block {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 3px;
}

.choice-btn {
  width: 100%;
  min-height: 36px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 11px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #ffffff;
  color: var(--ui-text-primary, #1d2129);
  font-family: inherit;
  font-size: 12.5px;
  line-height: 1.4;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease;
}

.choice-btn:hover {
  border-color: var(--color-primary, #1677ff);
  background: #f7faff;
  color: var(--color-primary, #1677ff);
}

.choice-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.choice-title {
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.choice-desc {
  font-size: 11px;
  color: var(--ui-text-muted, #6b7787);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.choice-arrow {
  width: 13px;
  height: 13px;
  flex: 0 0 13px;
  fill: none;
  stroke: #a4aebd;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
  transition: transform 0.15s ease, stroke 0.15s ease;
}

.choice-btn:hover .choice-arrow {
  stroke: var(--color-primary, #1677ff);
  transform: translateX(2px);
}

.msg-error {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 7px 9px;
  border: 1px solid #f5d0d0;
  border-radius: 8px;
  background: #fff7f7;
  color: #b91c1c;
  font-size: 12px;
  line-height: 1.45;
}

/* ---------- 轻量操作条 ---------- */
.reply-actions {
  display: flex;
  align-items: center;
  gap: 2px;
  margin-top: 1px;
  opacity: 0.72;
  transition: opacity 0.15s ease;
}

.msg-assistant:hover .reply-actions {
  opacity: 1;
}

.act-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 7px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--ui-text-muted, #6b7787);
  font-family: inherit;
  font-size: 11.5px;
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease;
}

.act-btn:hover:not(:disabled) {
  background: #f5f7fa;
  color: var(--color-primary, #1677ff);
}

.act-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.act-btn svg {
  width: 13px;
  height: 13px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}

/* ---------- 输入区 ---------- */
.composer-area {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 8px 10px 10px;
  border-top: 1px solid var(--color-border, #ebeef5);
  background: #ffffff;
}

.quick-chips {
  display: flex;
  flex-wrap: nowrap;
  gap: 5px;
  overflow-x: auto;
  scrollbar-width: none;
}

.quick-chips::-webkit-scrollbar {
  display: none;
}

.quick-chip {
  flex: none;
  padding: 3px 8px;
  border: 1px solid #e8ecf2;
  border-radius: 999px;
  background: #fafbfd;
  color: var(--ui-text-secondary, #526071);
  font-family: inherit;
  font-size: 11px;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color 0.15s ease, color 0.15s ease, background 0.15s ease;
}

.quick-chip:hover:not(:disabled) {
  border-color: #c9dfff;
  background: #f4f9ff;
  color: var(--color-primary, #1677ff);
}

.quick-chip:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.composer-box {
  display: flex;
  align-items: flex-end;
  gap: 6px;
  padding: 6px 6px 6px 8px;
  border: 1px solid var(--color-border-strong, #d9dfe9);
  border-radius: 8px;
  background: #ffffff;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.composer-box:focus-within {
  border-color: var(--color-primary, #1677ff);
  box-shadow: 0 0 0 3px rgba(22, 119, 255, 0.12);
}

.hidden-file-input {
  display: none;
}

.attach-btn {
  flex: none;
  width: 26px;
  height: 28px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--ui-text-muted, #6b7787);
  cursor: pointer;
}

.attach-btn svg {
  width: 15px;
  height: 15px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.attach-btn:hover:not(:disabled) {
  background: #f2f4f7;
  color: var(--color-primary, #1677ff);
}

.attach-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.attach-btn.is-unavailable {
  opacity: 0.38;
}

.attach-btn.is-unavailable:hover:not(:disabled) {
  background: transparent;
  color: var(--ui-text-muted, #6b7787);
}

.composer-textarea {
  flex: 1;
  min-width: 0;
  max-height: 136px;
  padding: 4px 0;
  border: 0;
  background: transparent;
  color: var(--ui-text-primary, #1d2129);
  font-family: inherit;
  font-size: 12.5px;
  line-height: 1.55;
  resize: none;
  outline: none;
}

.composer-textarea::placeholder {
  color: var(--ui-text-placeholder, #98a3b3);
}

.send-btn {
  flex: none;
  height: 28px;
  min-width: 30px;
  padding: 0 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  border: 0;
  border-radius: 6px;
  background: var(--color-primary, #1677ff);
  color: #ffffff;
  font-family: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.14s ease, opacity 0.14s ease;
}

.send-btn svg {
  width: 14px;
  height: 14px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.9;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.send-btn.stop {
  background: #d9363e;
}

.send-btn.stop svg {
  fill: currentColor;
  stroke: none;
  width: 13px;
  height: 13px;
}

.send-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.send-btn:hover:not(:disabled) {
  background: var(--color-primary-hover, #4096ff);
}

/* ---------- 加载指示 ---------- */
.typing-indicator {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 2px;
}

.typing-indicator span {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--color-primary, #1677ff);
  animation: dot-bounce 1.2s infinite ease-in-out;
}

.typing-indicator span:nth-child(2) {
  animation-delay: 0.16s;
}

.typing-indicator span:nth-child(3) {
  animation-delay: 0.32s;
}

@keyframes dot-bounce {
  0%, 80%, 100% {
    opacity: 0.35;
    transform: scale(0.8);
  }
  40% {
    opacity: 1;
    transform: scale(1);
  }
}

.spinner {
  display: inline-block;
  width: 11px;
  height: 11px;
  border: 2px solid currentColor;
  border-top-color: transparent;
  border-radius: 50%;
  animation: spin 0.7s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

/* ---------- 图片放大预览 ---------- */
.image-preview-mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: rgba(15, 23, 42, 0.72);
  backdrop-filter: blur(2px);
}

.image-preview-box {
  position: relative;
  max-width: min(92vw, 1080px);
  max-height: 90vh;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  border-radius: 12px;
  background: #ffffff;
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.35);
}

.image-preview-img {
  display: block;
  max-width: 100%;
  max-height: calc(90vh - 78px);
  border-radius: 8px;
  object-fit: contain;
  background: #f4f6fa;
}

.image-preview-name {
  padding: 0 2px 2px;
  color: var(--ui-text-secondary, #526071);
  font-size: 12px;
  text-align: center;
  word-break: break-all;
}

.image-preview-close {
  position: absolute;
  top: -12px;
  right: -12px;
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
  border: 2px solid #ffffff;
  border-radius: 50%;
  background: #1f2937;
  color: #ffffff;
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}

.image-preview-close:hover {
  background: #111827;
}
</style>