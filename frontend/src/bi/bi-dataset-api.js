/** BI dataset REST API client. Uses fetch for reads and authorizedRequest (CSRF) for mutations. */
import { authorizedRequest, sessionExpired } from '../auth.js'

const BASE = '/api/bi/datasets'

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

async function request(path, options = {}) {
  const method = (options.method || 'GET').toUpperCase()
  const response = method !== 'GET'
    ? await authorizedRequest(path, options)
    : await fetch(path, { credentials: 'same-origin' })

  if (method === 'GET') sessionExpired(response)

  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const fallback = response.status === 403 ? '当前账号没有操作权限' : `请求失败（${response.status}）`
    const error = new Error(body?.error || body?.message || fallback)
    error.status = response.status
    error.payload = body
    throw error
  }

  if (response.status === 204) return null
  const text = await response.text()
  return text ? JSON.parse(text) : null
}

function write(path, method, body) {
  return request(path, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}

export const tree = keyword => request(`${BASE}/tree${buildQuery({ keyword })}`)
export const createFolder = body => write(`${BASE}/folders`, 'POST', body)
export const updateFolder = (id, body) => write(`${BASE}/folders/${id}`, 'PUT', body)
export const deleteFolder = id => write(`${BASE}/folders/${id}`, 'DELETE')

export const sources = () => request(`${BASE}/sources`)
export const tables = (sourceId, params = {}) =>
  request(`${BASE}/sources/${sourceId}/tables${buildQuery(params)}`)
export const columns = (sourceId, params = {}) => {
  const query = typeof params === 'string' ? { table: params } : params
  return request(`${BASE}/sources/${sourceId}/columns${buildQuery(query)}`)
}

export const get = id => request(`${BASE}/${id}`)
export const create = body => write(BASE, 'POST', body)
export const update = (id, body) => write(`${BASE}/${id}`, 'PUT', body)
export const remove = id => write(`${BASE}/${id}`, 'DELETE')
export const syncFields = id => write(`${BASE}/${id}/sync-fields`, 'POST')

export const preview = body => write(`${BASE}/preview`, 'POST', body)
export const parseSqlFields = body => write(`${BASE}/sql/parse-fields`, 'POST', body)
export const validateCalcField = body => write(`${BASE}/calc-field/validate`, 'POST', body)

export const biDatasetApi = {
  tree,
  createFolder,
  updateFolder,
  deleteFolder,
  sources,
  tables,
  columns,
  get,
  create,
  update,
  remove,
  syncFields,
  preview,
  parseSqlFields,
  validateCalcField,
}
