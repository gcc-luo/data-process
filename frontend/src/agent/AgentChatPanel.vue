<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  cancelRun,
  listMessages,
  streamChat,
  streamDecision,
  uploadAttachment,
} from './agent-api.js'
import { emitUiAction, getPageContext, usePageContext } from './agent-bridge.js'

const MAX_UPLOAD_BYTES = 20 * 1024 * 1024
const ALLOWED_EXTENSIONS = new Set(['xlsx', 'xls', 'csv'])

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
const streaming = ref(false)
const activeRunId = ref(null)
const messageListRef = ref(null)
const fileInputRef = ref(null)
const textareaRef = ref(null)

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

function escapeHtml(text) {
  return String(text ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/**
 * Safe escaped Markdown renderer.
 * Strips NUL bytes, escapes HTML entities BEFORE introducing fixed allowlisted tags,
 * scans fenced code blocks linearly to avoid backtracking, and restores all
 * placeholders in a single pass.
 */
function renderSafeMarkdown(raw) {
  if (!raw) return ''
  const normalized = String(raw).replace(/\u0000/g, '').replace(/\r\n?/g, '\n')
  const codeBlocks = []
  const inlineCodes = []

  // Linearly scan fenced code blocks before escaping text outside them
  const parts = []
  let cursor = 0
  while (cursor < normalized.length) {
    const openIdx = normalized.indexOf('```', cursor)
    if (openIdx === -1) {
      parts.push(escapeHtml(normalized.slice(cursor)))
      break
    }
    if (openIdx > cursor) {
      parts.push(escapeHtml(normalized.slice(cursor, openIdx)))
    }
    const lineEnd = normalized.indexOf('\n', openIdx + 3)
    const headerEnd = lineEnd === -1 ? normalized.length : lineEnd
    const rawLang = normalized.slice(openIdx + 3, headerEnd).trim()
    const lang = /^[a-zA-Z0-9_-]{1,24}$/.test(rawLang) ? rawLang : ''
    const codeStart = lineEnd === -1 ? normalized.length : lineEnd + 1
    const closeIdx = normalized.indexOf('```', codeStart)
    if (closeIdx === -1) {
      // Unclosed fence: render remainder literally as escaped text without catastrophic backtracking
      parts.push(escapeHtml(normalized.slice(openIdx)))
      break
    }
    const codeBody = escapeHtml(normalized.slice(codeStart, closeIdx).replace(/\n$/, ''))
    const token = `\u0000CB${codeBlocks.length}\u0000`
    const langTag = lang ? `<span class="md-code-lang">${lang}</span>` : ''
    codeBlocks.push(`<pre class="md-code-block">${langTag}<code>${codeBody}</code></pre>`)
    parts.push(`\n${token}\n`)
    cursor = closeIdx + 3
  }

  let text = parts.join('')
  text = text.replace(/`([^`\n]+)`/g, (_, code) => {
    const token = `\u0000IC${inlineCodes.length}\u0000`
    inlineCodes.push(`<code class="md-inline-code">${code}</code>`)
    return token
  })

  const formatInline = line =>
    line
      .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
      .replace(/\*([^*\n]+)\*/g, '<em>$1</em>')

  const lines = text.split('\n')
  const html = []
  let listType = null

  const closeList = () => {
    if (listType) {
      html.push(`</${listType}>`)
      listType = null
    }
  }

  for (const line of lines) {
    const trimmed = line.trim()
    if (!trimmed) {
      closeList()
      html.push('<div class="md-spacer"></div>')
      continue
    }
    if (/^\u0000CB\d+\u0000$/.test(trimmed)) {
      closeList()
      html.push(trimmed)
      continue
    }
    const headingMatch = trimmed.match(/^(#{1,4})\s+(.+)$/)
    if (headingMatch) {
      closeList()
      const level = Math.min(headingMatch[1].length + 2, 5)
      html.push(`<h${level} class="md-heading">${formatInline(headingMatch[2])}</h${level}>`)
      continue
    }
    const ulMatch = trimmed.match(/^[-*]\s+(.+)$/)
    if (ulMatch) {
      if (listType !== 'ul') {
        closeList()
        html.push('<ul class="md-list">')
        listType = 'ul'
      }
      html.push(`<li>${formatInline(ulMatch[1])}</li>`)
      continue
    }
    const olMatch = trimmed.match(/^\d+\.\s+(.+)$/)
    if (olMatch) {
      if (listType !== 'ol') {
        closeList()
        html.push('<ol class="md-list">')
        listType = 'ol'
      }
      html.push(`<li>${formatInline(olMatch[1])}</li>`)
      continue
    }
    const quoteMatch = trimmed.match(/^&gt;\s?(.*)$/)
    if (quoteMatch) {
      closeList()
      html.push(`<blockquote class="md-quote">${formatInline(quoteMatch[1])}</blockquote>`)
      continue
    }
    closeList()
    html.push(`<p class="md-p">${formatInline(line)}</p>`)
  }
  closeList()

  return html
    .join('')
    .replace(/\u0000(CB|IC)(\d+)\u0000/g, (_, kind, idx) =>
      (kind === 'CB' ? codeBlocks : inlineCodes)[Number(idx)] || '',
    )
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
    toolSteps: [],
    previews: [],
    confirmCards: [],
    uiActions: [],
    attachments: [],
    error: '',
    streaming: false,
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
    attachments.value = []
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
      let step = null
      for (let i = assistantMsg.toolSteps.length - 1; i >= 0; i -= 1) {
        const candidate = assistantMsg.toolSteps[i]
        if (candidate.status === 'running' && candidate.toolName === toolName) {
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

async function sendMessage(presetText) {
  if (streaming.value || sendingLock) return
  const text = (typeof presetText === 'string' ? presetText : draft.value).trim()
  if (!text) return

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

    const sendingAttachments = [...attachments.value]
    draft.value = ''
    attachments.value = []
    resetTextareaHeight()

    const userMsg = {
      key: nextKey('user'),
      role: 'USER',
      content: text,
      attachments: sendingAttachments,
      toolSteps: [],
      previews: [],
      confirmCards: [],
      uiActions: [],
      error: '',
      streaming: false,
    }
    assistantMsg = createAssistantMessage({ streaming: true })

    messages.value.push(userMsg, assistantMsg)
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
    if (assistantMsg) assistantMsg.streaming = false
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

  const assistantMsg = createAssistantMessage({ streaming: true })
  messages.value.push(assistantMsg)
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

function validateFile(file) {
  if (!file) return '请选择文件'
  const dot = file.name.lastIndexOf('.')
  const ext = dot >= 0 ? file.name.slice(dot + 1).toLowerCase() : ''
  if (!ALLOWED_EXTENSIONS.has(ext)) {
    return '仅支持上传 .xlsx、.xls、.csv 文件'
  }
  if (file.size > MAX_UPLOAD_BYTES) {
    return '文件大小不能超过 20MB'
  }
  return ''
}

async function processFileUpload(file) {
  const errorMsg = validateFile(file)
  if (errorMsg) {
    ElMessage.warning(errorMsg)
    return
  }
  uploading.value = true
  try {
    const targetSessionId = await resolveSessionId()
    const res = await uploadAttachment(file, targetSessionId)
    attachments.value.push({
      id: res.id,
      fileName: res.fileName || file.name,
      fileSize: res.fileSize ?? file.size,
      sheetSummary: summarizeSheetMeta(res.parsedMeta),
    })
    ElMessage.success(`已上传附件：${res.fileName || file.name}`)
  } catch (err) {
    ElMessage.error(err?.message || '附件上传失败')
  } finally {
    uploading.value = false
  }
}

function triggerFilePick() {
  if (uploading.value || streaming.value) return
  fileInputRef.value?.click()
}

function onFileChange(event) {
  const file = event.target?.files?.[0]
  if (event.target) event.target.value = ''
  if (file) void processFileUpload(file)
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
  const file = event.dataTransfer?.files?.[0]
  if (file) void processFileUpload(file)
}

function removeAttachment(index) {
  attachments.value.splice(index, 1)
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

onBeforeUnmount(() => {
  if (activeAbortController) {
    activeAbortController.abort()
    activeAbortController = null
  }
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
        <strong>松开以上传 Excel / CSV 附件</strong>
        <small>支持 .xlsx / .xls / .csv，单文件最大 20MB</small>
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
        <div class="message-bubble">
          <div v-if="msg.attachments && msg.attachments.length" class="msg-attachments">
            <span v-for="att in msg.attachments" :key="att.id" class="attachment-chip readonly">
              <span class="chip-icon" aria-hidden="true">📄</span>
              <span class="chip-name" :title="att.fileName">{{ att.fileName }}</span>
              <small v-if="att.sheetSummary || att.fileSize">
                {{ [att.sheetSummary, formatBytes(att.fileSize)].filter(Boolean).join(' · ') }}
              </small>
            </span>
          </div>

          <div v-if="msg.role === 'USER'" class="user-text">{{ msg.content }}</div>

          <template v-else>
            <div v-if="msg.thinking" class="thinking-box">
              <button
                type="button"
                class="thinking-toggle"
                @click="msg.thinkingExpanded = !msg.thinkingExpanded"
              >
                <span class="toggle-caret" :class="{ open: msg.thinkingExpanded }">▸</span>
                <span>思考过程</span>
              </button>
              <div v-if="msg.thinkingExpanded" class="thinking-content">{{ msg.thinking }}</div>
            </div>

            <div v-if="msg.toolSteps.length" class="tool-trace-list">
              <div v-for="step in msg.toolSteps" :key="step.id" class="tool-trace-item">
                <button
                  type="button"
                  class="tool-trace-head"
                  @click="step.expanded = !step.expanded"
                >
                  <span class="tool-status" :class="`is-${step.status}`" aria-hidden="true">
                    <span v-if="step.status === 'running'" class="spinner"></span>
                    <span v-else-if="step.status === 'success'">✓</span>
                    <span v-else>!</span>
                  </span>
                  <span class="tool-name">{{ step.toolName }}</span>
                  <span v-if="step.riskLevel && step.riskLevel !== 'READ'" class="tool-risk">
                    {{ riskLabel(step.riskLevel) }}
                  </span>
                  <span v-if="step.durationMs !== null" class="tool-duration">{{ step.durationMs }}ms</span>
                  <span class="toggle-caret" :class="{ open: step.expanded }">▸</span>
                </button>
                <div v-if="step.expanded" class="tool-trace-body">
                  <div v-if="step.args !== null && step.args !== undefined" class="tool-kv">
                    <label>参数</label>
                    <pre>{{ formatJson(step.args) }}</pre>
                  </div>
                  <div v-if="step.summary" class="tool-kv">
                    <label>结果</label>
                    <p>{{ step.summary }}</p>
                  </div>
                </div>
              </div>
            </div>

            <div
              v-if="msg.content"
              class="markdown-body"
              v-html="renderSafeMarkdown(msg.content)"
            ></div>
            <div v-else-if="msg.streaming && !msg.toolSteps.length && !msg.confirmCards.length" class="typing-indicator">
              <span></span><span></span><span></span>
            </div>

            <div v-for="(preview, pIdx) in msg.previews" :key="pIdx" class="preview-card">
              <div v-if="preview.title || preview.summary" class="preview-head">
                <strong v-if="preview.title">{{ preview.title }}</strong>
                <span v-if="preview.summary">{{ preview.summary }}</span>
              </div>
              <div v-if="preview.warnings && preview.warnings.length" class="preview-warnings">
                <div v-for="(w, wi) in preview.warnings" :key="wi">⚠ {{ w }}</div>
              </div>
              <div v-if="preview.columns.length && preview.rows.length" class="mini-table-wrap">
                <table class="mini-table">
                  <thead>
                    <tr>
                      <th v-for="(col, ci) in preview.columns" :key="ci">{{ columnLabel(col) }}</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="(row, ri) in preview.rows" :key="ri">
                      <td v-for="(col, ci) in preview.columns" :key="ci">
                        {{ formatCellValue(readRowCell(row, col)) }}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>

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
                class="mini-table-wrap"
              >
                <table class="mini-table">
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
                <el-button
                  size="small"
                  :disabled="card.submitting || streaming"
                  @click="handleDecision(card, 'REJECT')"
                >
                  取消
                </el-button>
                <el-button
                  size="small"
                  type="warning"
                  :loading="card.submitting"
                  :disabled="card.submitting || streaming"
                  @click="handleDecision(card, 'APPROVE')"
                >
                  确认执行
                </el-button>
              </div>
            </div>

            <div
              v-for="(action, aIdx) in msg.uiActions.filter(a => a.type === 'navigate')"
              :key="aIdx"
              class="navigate-card"
            >
              <div class="navigate-info">
                <strong>{{ action.title || `已定位：${formatNavigateLabel(action)}` }}</strong>
                <span v-if="action.description">{{ action.description }}</span>
              </div>
              <el-button size="small" type="primary" plain @click="onNavigateCard(action)">
                前往查看
              </el-button>
            </div>

            <div v-if="msg.error" class="msg-error">
              <span aria-hidden="true">⚠</span>
              <span>{{ msg.error }}</span>
            </div>
          </template>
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
        <span v-for="(att, idx) in attachments" :key="att.id" class="attachment-chip">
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
      </div>

      <div class="composer-box">
        <input
          ref="fileInputRef"
          type="file"
          class="hidden-file-input"
          accept=".xlsx,.xls,.csv"
          @change="onFileChange"
        />
        <button
          type="button"
          class="attach-btn"
          :disabled="uploading || streaming"
          :title="uploading ? '正在上传...' : '上传 Excel / CSV（最大 20MB）'"
          aria-label="上传 Excel 或 CSV 附件"
          @click="triggerFilePick"
        >
          <span v-if="uploading" class="spinner dark"></span>
          <svg v-else viewBox="0 0 20 20" aria-hidden="true">
            <path d="M14.8 9.2 9 15a3.5 3.5 0 0 1-5-5l6.6-6.6a2.3 2.3 0 0 1 3.3 3.3L7.3 13.3a1.2 1.2 0 0 1-1.7-1.7l5.8-5.8" />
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
          :disabled="!draft.trim()"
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
  background: #f8fafc;
}

.drop-overlay {
  position: absolute;
  inset: 8px;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 2px dashed var(--color-primary, #1668dc);
  border-radius: 10px;
  background: rgba(237, 245, 255, 0.92);
  pointer-events: none;
}

.drop-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  color: var(--color-primary-active, #1254b5);
  text-align: center;
}

.drop-icon {
  font-size: 28px;
}

.drop-card small {
  color: var(--ui-text-secondary, #475569);
  font-size: 12px;
}

.context-bar {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 12px;
  border-bottom: 1px solid var(--color-border, #e2e8f0);
  background: #ffffff;
}

.context-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  padding: 3px 9px;
  border-radius: 999px;
  background: #eef2ff;
  border: 1px solid #c7d2fe;
  color: #3730a3;
  font-size: 12px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.context-pill.is-global {
  background: #f1f5f9;
  border-color: #e2e8f0;
  color: #475569;
}

.context-dot {
  width: 6px;
  height: 6px;
  flex: none;
  border-radius: 50%;
  background: #4f46e5;
}

.context-pill.is-global .context-dot {
  background: #94a3b8;
}

.session-label {
  font-size: 12px;
  color: var(--ui-text-muted, #64748b);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 140px;
}

.message-stream {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overscroll-behavior: contain;
}

.welcome-state {
  margin: auto 0;
  padding: 20px 14px;
  text-align: center;
  color: var(--ui-text-secondary, #475569);
}

.welcome-emblem {
  width: 44px;
  height: 44px;
  margin: 0 auto 12px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #1668dc 0%, #6366f1 100%);
  color: #ffffff;
  font-size: 20px;
  box-shadow: 0 8px 18px rgba(79, 70, 229, 0.24);
}

.welcome-state h3 {
  margin: 0 0 8px;
  font-size: 15px;
  color: var(--ui-text-primary, #0f172a);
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
  justify-content: flex-end;
}

.message-row.is-assistant {
  justify-content: flex-start;
}

.message-bubble {
  max-width: 92%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.message-row.is-user .message-bubble {
  padding: 9px 12px;
  border-radius: 12px 12px 3px 12px;
  background: linear-gradient(135deg, #1668dc 0%, #2563eb 100%);
  color: #ffffff;
  box-shadow: 0 2px 6px rgba(22, 104, 220, 0.18);
}

.message-row.is-assistant .message-bubble {
  width: 100%;
  max-width: 100%;
  padding: 10px 12px;
  border-radius: 4px 12px 12px 12px;
  background: #ffffff;
  border: 1px solid var(--color-border, #e2e8f0);
  color: var(--ui-text-primary, #0f172a);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.04);
}

.user-text {
  font-size: 13px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}

.msg-attachments,
.pending-attachments {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.attachment-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 100%;
  padding: 3px 8px;
  border-radius: 6px;
  background: #edf5ff;
  border: 1px solid #bfdbfe;
  color: #1e3a8a;
  font-size: 12px;
}

.message-row.is-user .attachment-chip.readonly {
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

.thinking-box {
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #f8fafc;
  overflow: hidden;
}

.thinking-toggle {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border: 0;
  background: transparent;
  color: #475569;
  font-size: 12px;
  cursor: pointer;
  text-align: left;
}

.thinking-content {
  padding: 6px 8px 8px;
  border-top: 1px solid #e2e8f0;
  font-size: 12px;
  line-height: 1.5;
  color: #475569;
  white-space: pre-wrap;
  word-break: break-word;
}

.toggle-caret {
  display: inline-block;
  font-size: 11px;
  transition: transform 0.15s ease;
}

.toggle-caret.open {
  transform: rotate(90deg);
}

.tool-trace-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.tool-trace-item {
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #f8fafc;
  overflow: hidden;
}

.tool-trace-head {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  border: 0;
  background: transparent;
  font-size: 12px;
  color: #334155;
  cursor: pointer;
  text-align: left;
}

.tool-status {
  width: 16px;
  height: 16px;
  flex: none;
  border-radius: 50%;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 700;
}

.tool-status.is-running {
  background: #dbeafe;
  color: #1d4ed8;
}

.tool-status.is-success {
  background: #dcfce7;
  color: #15803d;
}

.tool-status.is-error {
  background: #fee2e2;
  color: #b91c1c;
}

.tool-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: var(--font-mono, monospace);
  font-size: 11.5px;
}

.tool-risk {
  flex: none;
  padding: 1px 5px;
  border-radius: 4px;
  background: #fef3c7;
  color: #92400e;
  font-size: 10.5px;
  font-weight: 600;
}

.tool-duration {
  flex: none;
  font-size: 11px;
  color: #64748b;
  font-variant-numeric: tabular-nums;
}

.tool-trace-body {
  padding: 7px 9px;
  border-top: 1px solid #e2e8f0;
  background: #ffffff;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.tool-kv label {
  display: block;
  font-size: 11px;
  font-weight: 600;
  color: #64748b;
  margin-bottom: 3px;
}

.tool-kv pre,
.tool-kv p {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.45;
  color: #334155;
  white-space: pre-wrap;
  word-break: break-word;
}

.tool-kv pre {
  padding: 6px;
  border-radius: 4px;
  background: #f1f5f9;
  font-family: var(--font-mono, monospace);
  max-height: 150px;
  overflow: auto;
}

.markdown-body {
  font-size: 13px;
  line-height: 1.6;
  color: var(--ui-text-primary, #0f172a);
  word-break: break-word;
}

.markdown-body :deep(.md-p) {
  margin: 0;
}

.markdown-body :deep(.md-spacer) {
  height: 6px;
}

.markdown-body :deep(.md-heading) {
  margin: 6px 0 3px;
  font-weight: 650;
  line-height: 1.35;
}

.markdown-body :deep(.md-list) {
  margin: 3px 0;
  padding-left: 18px;
}

.markdown-body :deep(.md-quote) {
  margin: 4px 0;
  padding: 3px 8px;
  border-left: 3px solid #93c5fd;
  background: #f8fafc;
  color: #475569;
}

.markdown-body :deep(.md-inline-code) {
  padding: 1px 4px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #0f172a;
  font-family: var(--font-mono, monospace);
  font-size: 12px;
}

.markdown-body :deep(.md-code-block) {
  position: relative;
  margin: 6px 0;
  padding: 9px 10px;
  border-radius: 6px;
  background: #0f172a;
  color: #e2e8f0;
  font-family: var(--font-mono, monospace);
  font-size: 12px;
  line-height: 1.5;
  overflow-x: auto;
}

.markdown-body :deep(.md-code-lang) {
  position: absolute;
  top: 4px;
  right: 8px;
  font-size: 10px;
  color: #94a3b8;
  text-transform: uppercase;
}

.typing-indicator {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 2px;
}

.typing-indicator span {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #6366f1;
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

.preview-card {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 8px;
  background: #f8fafc;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.preview-head {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
}

.preview-head strong {
  color: #0f172a;
}

.preview-head span {
  color: #475569;
}

.preview-warnings {
  padding: 6px 8px;
  border-radius: 5px;
  background: #fffbeb;
  border: 1px solid #fde68a;
  color: #92400e;
  font-size: 11.5px;
  line-height: 1.45;
}

.mini-table-wrap {
  width: 100%;
  overflow-x: auto;
  border: 1px solid #e2e8f0;
  border-radius: 5px;
  background: #ffffff;
}

.mini-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 11.5px;
}

.mini-table th,
.mini-table td {
  padding: 5px 7px;
  border-bottom: 1px solid #f1f5f9;
  text-align: left;
  white-space: nowrap;
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mini-table th {
  background: #f8fafc;
  color: #475569;
  font-weight: 600;
}

.mini-table tr:last-child td {
  border-bottom: 0;
}

.confirm-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  border-radius: 8px;
  border: 1px solid #fcd34d;
  background: #fffbeb;
}

.confirm-card.is-approved,
.confirm-card.is-executed {
  border-color: #a7f3d0;
  background: #ecfdf5;
}

.confirm-card.is-rejected,
.confirm-card.is-expired {
  border-color: #e2e8f0;
  background: #f8fafc;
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
  gap: 6px;
  min-width: 0;
  font-size: 12.5px;
  color: #0f172a;
}

.risk-pill {
  flex: none;
  padding: 1px 6px;
  border-radius: 4px;
  background: #fef3c7;
  border: 1px solid #f59e0b;
  color: #92400e;
  font-size: 10.5px;
  font-weight: 700;
}

.status-badge {
  flex: none;
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
}

.status-badge.is-pending {
  background: #f59e0b;
  color: #ffffff;
}

.status-badge.is-approved,
.status-badge.is-executed {
  background: #059669;
  color: #ffffff;
}

.status-badge.is-rejected,
.status-badge.is-expired {
  background: #64748b;
  color: #ffffff;
}

.confirm-summary {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: #334155;
}

.confirm-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.navigate-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 10px;
  border: 1px solid #bfdbfe;
  border-radius: 7px;
  background: #eff6ff;
}

.navigate-info {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
}

.navigate-info strong {
  color: #1e40af;
}

.navigate-info span {
  color: #475569;
}

.msg-error {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 7px 9px;
  border-radius: 6px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
  font-size: 12px;
  line-height: 1.45;
}

.composer-area {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 9px 10px 10px;
  border-top: 1px solid var(--color-border, #e2e8f0);
  background: #ffffff;
}

.quick-chips {
  display: flex;
  flex-wrap: nowrap;
  gap: 6px;
  overflow-x: auto;
  scrollbar-width: none;
}

.quick-chips::-webkit-scrollbar {
  display: none;
}

.quick-chip {
  flex: none;
  padding: 4px 9px;
  border: 1px solid #e2e8f0;
  border-radius: 999px;
  background: #f8fafc;
  color: #334155;
  font-size: 11.5px;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color 0.15s ease, color 0.15s ease, background 0.15s ease;
}

.quick-chip:hover:not(:disabled) {
  border-color: #93c5fd;
  background: #edf5ff;
  color: #1668dc;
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
  border: 1px solid var(--color-border-strong, #cbd5e1);
  border-radius: 10px;
  background: #ffffff;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}

.composer-box:focus-within {
  border-color: var(--color-primary, #1668dc);
  box-shadow: 0 0 0 3px rgba(22, 104, 220, 0.12);
}

.hidden-file-input {
  display: none;
}

.attach-btn {
  flex: none;
  width: 30px;
  height: 30px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: #475569;
  cursor: pointer;
}

.attach-btn svg {
  width: 17px;
  height: 17px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.75;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.attach-btn:hover:not(:disabled) {
  background: #f1f5f9;
  color: #1668dc;
}

.attach-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.composer-textarea {
  flex: 1;
  min-width: 0;
  max-height: 136px;
  padding: 5px 2px;
  border: 0;
  background: transparent;
  color: var(--ui-text-primary, #0f172a);
  font-family: inherit;
  font-size: 13px;
  line-height: 1.45;
  resize: none;
  outline: none;
}

.composer-textarea::placeholder {
  color: #94a3b8;
}

.send-btn {
  flex: none;
  height: 30px;
  min-width: 30px;
  padding: 0 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  border: 0;
  border-radius: 7px;
  background: linear-gradient(135deg, #1668dc 0%, #4f46e5 100%);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: filter 0.14s ease, opacity 0.14s ease;
}

.send-btn svg {
  width: 16px;
  height: 16px;
  fill: none;
  stroke: currentColor;
  stroke-width: 2;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.send-btn.stop {
  background: #dc2626;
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
  filter: brightness(1.06);
}

.spinner {
  width: 11px;
  height: 11px;
  border: 2px solid currentColor;
  border-top-color: transparent;
  border-radius: 50%;
  animation: spin 0.7s linear infinite;
}

.spinner.dark {
  color: #1668dc;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
