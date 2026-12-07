import { authorizedRequest, sessionExpired } from '../auth.js'

function buildQuery(params = {}) {
  const qs = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') {
      qs.set(key, String(value))
    }
  }
  const text = qs.toString()
  return text ? `?${text}` : ''
}

async function parseResponseError(response) {
  const text = await response.text().catch(() => '')
  let body = null
  if (text) {
    try {
      body = JSON.parse(text)
    } catch {
      body = null
    }
  }
  const fallback = response.status === 403
    ? '当前账号没有操作权限'
    : `请求失败（${response.status}）`
  const message = body?.error || body?.message || (text && !body ? text : fallback)
  const error = new Error(message)
  error.status = response.status
  error.code = body?.code || ''
  error.payload = body
  return error
}

function extractFilename(disposition, fallbackName) {
  if (!disposition) return fallbackName
  const utf8Match = /filename\*\s*=\s*UTF-8''([^;\r\n]+)/i.exec(disposition)
  if (utf8Match?.[1]) {
    try {
      return decodeURIComponent(utf8Match[1].trim())
    } catch {
      return utf8Match[1].trim()
    }
  }
  const quotedMatch = /filename\s*=\s*"([^"]+)"/i.exec(disposition)
  if (quotedMatch?.[1]) return quotedMatch[1].trim()
  const plainMatch = /filename\s*=\s*([^;\r\n]+)/i.exec(disposition)
  if (plainMatch?.[1]) return plainMatch[1].trim()
  return fallbackName
}

export async function askdataRequest(path, options = {}) {
  const method = (options.method || 'GET').toUpperCase()
  const response = method !== 'GET'
    ? await authorizedRequest(path, { ...options, method })
    : await fetch(path, { ...options, method: 'GET', credentials: 'same-origin' })

  if (method === 'GET') sessionExpired(response)
  if (!response.ok) throw await parseResponseError(response)
  if (response.status === 204) return null

  const text = await response.text()
  return text ? JSON.parse(text) : null
}

export function askdataWrite(path, method, body) {
  return askdataRequest(path, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}

export function askdataUpload(path, formData) {
  return askdataRequest(path, {
    method: 'POST',
    body: formData,
  })
}

export async function askdataDownload(path, fallbackName = 'export.xlsx') {
  const response = await fetch(path, { credentials: 'same-origin' })
  sessionExpired(response)
  if (!response.ok) throw await parseResponseError(response)

  const blob = await response.blob()
  const filename = extractFilename(response.headers.get('Content-Disposition'), fallbackName)
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

function dispatchSseBlock(block, onEvent) {
  if (!block || !block.trim()) return
  let eventName = 'message'
  const dataLines = []
  for (const line of block.split('\n')) {
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('event:')) {
      eventName = line.slice(6).trim() || 'message'
    } else if (line.startsWith('data:')) {
      const value = line.slice(5)
      dataLines.push(value.startsWith(' ') ? value.slice(1) : value)
    }
  }
  if (!dataLines.length) return
  const raw = dataLines.join('\n')
  let parsed = raw
  try {
    parsed = JSON.parse(raw)
  } catch {
    parsed = raw
  }
  onEvent?.(eventName, parsed)
}

export async function askdataStream(path, payload, { onEvent, signal } = {}) {
  const response = await authorizedRequest(path, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
    },
    body: JSON.stringify(payload),
    signal,
  })

  if (!response.ok) throw await parseResponseError(response)
  if (!response.body) throw new Error('当前浏览器不支持流式响应')

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  try {
    while (true) {
      const { value, done } = await reader.read()
      if (value) {
        buffer += decoder.decode(value, { stream: true })
        buffer = buffer.replace(/\r\n/g, '\n').replace(/\r(?!$)/g, '\n')
        let sepIndex = buffer.indexOf('\n\n')
        while (sepIndex !== -1) {
          const block = buffer.slice(0, sepIndex)
          buffer = buffer.slice(sepIndex + 2)
          dispatchSseBlock(block, onEvent)
          sepIndex = buffer.indexOf('\n\n')
        }
      }
      if (done) {
        buffer += decoder.decode()
        buffer = buffer.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
        if (buffer.trim()) {
          for (const block of buffer.split('\n\n')) {
            dispatchSseBlock(block, onEvent)
          }
        }
        break
      }
    }
  } finally {
    reader.releaseLock()
  }
}

export const askdataModelApi = {
  list: (params = {}) => askdataRequest(`/api/askdata/models${buildQuery(params)}`),
  create: body => askdataWrite('/api/askdata/models', 'POST', body),
  update: (id, body) => askdataWrite(`/api/askdata/models/${id}`, 'PUT', body),
  setDefault: id => askdataWrite(`/api/askdata/models/${id}/default`, 'POST'),
  testSaved: id => askdataWrite(`/api/askdata/models/${id}/test`, 'POST'),
  testDraft: (body, id) => askdataWrite(`/api/askdata/models/test-draft${buildQuery({ id })}`, 'POST', body),
  remove: id => askdataWrite(`/api/askdata/models/${id}`, 'DELETE'),
}

export const askdataKnowledgeApi = {
  targets: () => askdataRequest('/api/askdata/knowledge/targets'),
  listDirs: () => askdataRequest('/api/askdata/knowledge/dirs'),
  createDir: body => askdataWrite('/api/askdata/knowledge/dirs', 'POST', body),
  renameDir: (id, body) => askdataWrite(`/api/askdata/knowledge/dirs/${id}`, 'PUT', body),
  deleteDir: id => askdataWrite(`/api/askdata/knowledge/dirs/${id}`, 'DELETE'),
  sortDirs: items => askdataWrite('/api/askdata/knowledge/dirs/sort', 'POST', items),
  list: (params = {}) => askdataRequest(`/api/askdata/knowledge${buildQuery(params)}`),
  create: body => askdataWrite('/api/askdata/knowledge', 'POST', body),
  update: (id, body) => askdataWrite(`/api/askdata/knowledge/${id}`, 'PUT', body),
  remove: id => askdataWrite(`/api/askdata/knowledge/${id}`, 'DELETE'),
  batchDelete: ids => askdataWrite('/api/askdata/knowledge/batch-delete', 'POST', { ids }),
  importDoc: formData => askdataUpload('/api/askdata/knowledge/import-doc', formData),
  reindexItem: id => askdataWrite(`/api/askdata/knowledge/${id}/reindex`, 'POST'),
  reindexAll: () => askdataWrite('/api/askdata/knowledge/reindex-all', 'POST'),
  testSql: body => askdataWrite('/api/askdata/knowledge/test-sql', 'POST', body),
  retrievalDebug: body => askdataWrite('/api/askdata/knowledge/retrieval-debug', 'POST', body),
}

export const askdataChatApi = {
  targets: () => askdataRequest('/api/askdata/targets'),
  sourceTables: id => askdataRequest(`/api/askdata/targets/sources/${id}/tables`),
  listSessions: (params = {}) => askdataRequest(`/api/askdata/sessions${buildQuery(params)}`),
  createSession: body => askdataWrite('/api/askdata/sessions', 'POST', body),
  updateSession: (id, body) => askdataWrite(`/api/askdata/sessions/${id}`, 'PUT', body),
  deleteSession: id => askdataWrite(`/api/askdata/sessions/${id}`, 'DELETE'),
  listMessages: sessionId => askdataRequest(`/api/askdata/sessions/${sessionId}/messages`),
  stream: (payload, options) => askdataStream('/api/askdata/chat/stream', payload, options),
  submitFeedback: (messageId, body) => askdataWrite(`/api/askdata/messages/${messageId}/feedback`, 'POST', body),
  exportExcel: (messageId, fallbackName = `askdata-export-${messageId}.xlsx`) =>
    askdataDownload(`/api/askdata/messages/${messageId}/export`, fallbackName),
}

export const askdataLogApi = {
  stats: () => askdataRequest('/api/askdata/logs/stats'),
  list: (params = {}) => askdataRequest(`/api/askdata/logs${buildQuery(params)}`),
  get: id => askdataRequest(`/api/askdata/logs/${id}`),
  promote: (id, body) => askdataWrite(`/api/askdata/logs/${id}/promote`, 'POST', body),
  updateFeedbackStatus: (id, body) => askdataWrite(`/api/askdata/logs/${id}/feedback-status`, 'PUT', body),
  batchDelete: ids => askdataWrite('/api/askdata/logs/batch-delete', 'POST', { ids }),
  remove: id => askdataWrite(`/api/askdata/logs/${id}`, 'DELETE'),
}
