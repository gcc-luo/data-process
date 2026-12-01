import { authorizedRequest, sessionExpired } from './auth.js'

/** Admin & platform API helper; never used for external /api/data-service/** verification. */
export async function serviceRequest(path, options = {}) {
  const method = (options.method || 'GET').toUpperCase()
  const response = method !== 'GET'
    ? await authorizedRequest(path, options)
    : await fetch(path, { credentials: 'same-origin' })

  if (method === 'GET') sessionExpired(response)

  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const fallback = response.status === 403 ? '当前账号没有操作权限' : '请求失败，请检查配置'
    const error = new Error(body?.error || body?.message || fallback)
    error.status = response.status
    error.code = body?.code || ''
    throw error
  }

  const text = await response.text()
  return text ? JSON.parse(text) : null
}

export function serviceWrite(path, method, body) {
  return serviceRequest(path, {
    method,
    headers: { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}
