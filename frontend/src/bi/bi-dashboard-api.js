/** BI dashboard & chart REST API client. Uses fetch for reads and authorizedRequest (CSRF) for mutations. */
import { authorizedRequest, sessionExpired } from '../auth.js'

const DASHBOARD_BASE = '/api/bi/dashboards'
const CHART_BASE = '/api/bi/charts'

export function buildQuery(params = {}) {
  const qs = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') {
      qs.set(key, String(value))
    }
  }
  const text = qs.toString()
  return text ? `?${text}` : ''
}

export async function request(path, options = {}) {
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

export function write(path, method, body) {
  return request(path, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}

export const tree = keyword => request(`${DASHBOARD_BASE}/tree${buildQuery({ keyword })}`)
export const createFolder = body => write(`${DASHBOARD_BASE}/folders`, 'POST', body)
export const updateFolder = (id, body) => write(`${DASHBOARD_BASE}/folders/${id}`, 'PUT', body)
export const deleteFolder = id => write(`${DASHBOARD_BASE}/folders/${id}`, 'DELETE')

export const get = id => request(`${DASHBOARD_BASE}/${id}`)
export const create = body => write(DASHBOARD_BASE, 'POST', body)
export const update = (id, body) => write(`${DASHBOARD_BASE}/${id}`, 'PUT', body)
export const remove = id => write(`${DASHBOARD_BASE}/${id}`, 'DELETE')
export const publish = id => write(`${DASHBOARD_BASE}/${id}/publish`, 'POST')
export const unpublish = id => write(`${DASHBOARD_BASE}/${id}/unpublish`, 'POST')

export const listCharts = dashboardId => request(`${CHART_BASE}/dashboard/${dashboardId}`)
export const createChart = body => write(CHART_BASE, 'POST', body)
export const updateChart = (id, body) => write(`${CHART_BASE}/${id}`, 'PUT', body)
export const deleteChart = id => write(`${CHART_BASE}/${id}`, 'DELETE')
export const queryChartData = body => write(`${CHART_BASE}/data`, 'POST', body)
export const queryFieldValues = body => write(`${CHART_BASE}/field-values`, 'POST', body)

export const biDashboardApi = {
  tree,
  createFolder,
  updateFolder,
  deleteFolder,
  get,
  create,
  update,
  remove,
  publish,
  unpublish,
  listCharts,
  createChart,
  updateChart,
  deleteChart,
  queryChartData,
  queryFieldValues,
}
