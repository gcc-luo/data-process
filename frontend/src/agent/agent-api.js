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

function parseSseBlock(block, { dropTruncatedJson = false } = {}) {
  if (!block || !block.trim()) return null
  let event = 'message'
  const dataLines = []

  for (const rawLine of block.split('\n')) {
    const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('event:')) {
      const value = line.slice(6)
      event = (value.startsWith(' ') ? value.slice(1) : value) || 'message'
    } else if (line.startsWith('data:')) {
      const value = line.slice(5)
      dataLines.push(value.startsWith(' ') ? value.slice(1) : value)
    }
  }

  if (!dataLines.length) return null
  const raw = dataLines.join('\n')
  let data = raw
  try {
    data = JSON.parse(raw)
  } catch {
    const leading = raw.trimStart()
    if (dropTruncatedJson && (leading.startsWith('{') || leading.startsWith('['))) {
      return null
    }
    data = raw
  }
  return { event, data }
}

export function parseSseChunk(buffer, options) {
  if (!buffer) return { events: [], remainder: '' }
  const normalized = String(buffer).replace(/\r\n/g, '\n').replace(/\r(?!$)/g, '\n')
  const events = []
  let start = 0
  let sepIndex = normalized.indexOf('\n\n', start)

  while (sepIndex !== -1) {
    const parsed = parseSseBlock(normalized.slice(start, sepIndex), options)
    if (parsed) events.push(parsed)
    start = sepIndex + 2
    sepIndex = normalized.indexOf('\n\n', start)
  }

  return { events, remainder: normalized.slice(start) }
}

function dispatchSseEvent(handlers, event, data) {
  if (!handlers) return
  if (event !== 'onEvent' && Object.hasOwn(handlers, event) && typeof handlers[event] === 'function') {
    handlers[event](data, event)
  }
  if (typeof handlers.onEvent === 'function') {
    handlers.onEvent(event, data)
  }
}

export async function streamSse(url, body, handlers = {}, signal) {
  const response = await authorizedRequest(url, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
    },
    body: body === undefined ? undefined : JSON.stringify(body),
    signal,
  })

  if (!response.ok) throw await parseResponseError(response)
  const contentType = response.headers?.get?.('content-type') || ''
  if (!contentType.toLowerCase().includes('text/event-stream')) {
    await response.body?.cancel?.().catch(() => {})
    throw new Error(`期望 SSE 流响应，实际 Content-Type 为 ${contentType || '空'}`)
  }
  if (!response.body) throw new Error('当前浏览器不支持流式响应')

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let completed = false
  let isFirstChunk = true

  try {
    while (true) {
      const { value, done } = await reader.read()
      if (value) {
        buffer += decoder.decode(value, { stream: true })
        if (isFirstChunk && buffer.length > 0) {
          isFirstChunk = false
          if (buffer.startsWith('\uFEFF')) buffer = buffer.slice(1)
        }
        const { events, remainder } = parseSseChunk(buffer)
        buffer = remainder
        for (const item of events) {
          dispatchSseEvent(handlers, item.event, item.data)
        }
      }
      if (done) {
        completed = true
        buffer += decoder.decode()
        if (isFirstChunk && buffer.length > 0) {
          isFirstChunk = false
          if (buffer.startsWith('\uFEFF')) buffer = buffer.slice(1)
        }
        const flushed = buffer.replace(/\r/g, '\n')
        if (flushed.trim()) {
          const { events } = parseSseChunk(`${flushed}\n\n`, { dropTruncatedJson: true })
          for (const item of events) {
            dispatchSseEvent(handlers, item.event, item.data)
          }
        }
        break
      }
    }
  } finally {
    if (!completed) {
      await reader.cancel().catch(() => {})
    }
    reader.releaseLock()
  }
}

async function agentRequest(path, options = {}) {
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

function agentWrite(path, method, body) {
  return agentRequest(path, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}

export function listTools() {
  return agentRequest('/api/agent/tools')
}

export function getCapabilities() {
  return agentRequest('/api/agent/capabilities')
}

export function getAttachment(id) {
  return agentRequest(`/api/agent/attachments/${id}`)
}

export async function fetchAttachmentBlob(id) {
  const response = await fetch(`/api/agent/attachments/${id}/content`, {
    method: 'GET',
    credentials: 'same-origin',
  })
  if (response.status === 401) sessionExpired(response)
  if (!response.ok) throw await parseResponseError(response)
  return response.blob()
}

export function listSessions({ keyword, page, size } = {}) {
  return agentRequest(`/api/agent/sessions${buildQuery({ keyword, page, size })}`)
}

export function createSession({ title, modelId, context, contextJson } = {}) {
  return agentWrite('/api/agent/sessions', 'POST', { title, modelId, context, contextJson })
}

export function updateSession(id, payload) {
  return agentWrite(`/api/agent/sessions/${id}`, 'PATCH', payload)
}

export function deleteSession(id) {
  return agentWrite(`/api/agent/sessions/${id}`, 'DELETE')
}

export function listMessages(id, { beforeId, limit } = {}) {
  return agentRequest(`/api/agent/sessions/${id}/messages${buildQuery({ beforeId, limit })}`)
}

export function cancelRun(runId) {
  return agentWrite(`/api/agent/runs/${runId}/cancel`, 'POST')
}

export function uploadAttachment(file, sessionId) {
  const formData = new FormData()
  formData.append('file', file)
  if (sessionId !== undefined && sessionId !== null && sessionId !== '') {
    formData.append('sessionId', String(sessionId))
  }
  return agentRequest('/api/agent/attachments', {
    method: 'POST',
    body: formData,
  })
}

export function streamChat(sessionId, payload, handlers, signal) {
  return streamSse(`/api/agent/sessions/${sessionId}/chat/stream`, payload, handlers, signal)
}

export function streamDecision(actionId, decision, handlers, signal) {
  return streamSse(`/api/agent/pending-actions/${actionId}/decision`, { decision }, handlers, signal)
}
