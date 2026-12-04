import { authorizedRequest } from '../auth.js'
import { request, write } from './bi-dashboard-api.js'

const SHARE_BASE = '/api/bi'
const PUBLIC_SHARE_BASE = '/api/public/bi/shares'

function resourceSegment(resourceType) {
  return resourceType === 'SCREEN' ? 'screens' : 'dashboards'
}

async function publicFetch(path, { method = 'GET', body, accessToken } = {}) {
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (accessToken) headers['X-Share-Access-Token'] = accessToken

  const response = await fetch(path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  })

  if (!response.ok) {
    const payload = await response.json().catch(() => null)
    const error = new Error(payload?.error || payload?.message || `请求失败（${response.status}）`)
    error.status = response.status
    error.payload = payload
    error.expired = Boolean(payload?.expired) || response.status === 410
    error.requiresPassword = Boolean(payload?.requiresPassword)
    throw error
  }

  if (response.status === 204) return null
  const text = await response.text()
  return text ? JSON.parse(text) : null
}

function triggerBlobDownload(blob, filename) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export const biShareApi = {
  getShare: (resourceType, resourceId) =>
    request(`${SHARE_BASE}/${resourceSegment(resourceType)}/${resourceId}/share`),
  saveShare: (resourceType, resourceId, body) =>
    write(`${SHARE_BASE}/${resourceSegment(resourceType)}/${resourceId}/share`, 'PUT', body),
  deleteShare: (resourceType, resourceId) =>
    write(`${SHARE_BASE}/${resourceSegment(resourceType)}/${resourceId}/share`, 'DELETE'),

  getPublicMeta: token => publicFetch(`${PUBLIC_SHARE_BASE}/${encodeURIComponent(token)}/meta`),
  verifyPublicShare: (token, password) =>
    publicFetch(`${PUBLIC_SHARE_BASE}/${encodeURIComponent(token)}/verify`, {
      method: 'POST',
      body: { password },
    }),
  getPublicContent: (token, accessToken) =>
    publicFetch(`${PUBLIC_SHARE_BASE}/${encodeURIComponent(token)}/content`, { accessToken }),
  queryPublicChartData: (token, body, accessToken) =>
    publicFetch(`${PUBLIC_SHARE_BASE}/${encodeURIComponent(token)}/chart-data`, {
      method: 'POST',
      body,
      accessToken,
    }),
  queryPublicFieldValues: (token, body, accessToken) =>
    publicFetch(`${PUBLIC_SHARE_BASE}/${encodeURIComponent(token)}/field-values`, {
      method: 'POST',
      body,
      accessToken,
    }),

  async downloadExcelExport({ url, payload, accessToken, filename = 'bi-export.xlsx' }) {
    const isPublic = url.startsWith('/api/public/')
    const headers = { 'Content-Type': 'application/json' }
    if (accessToken) headers['X-Share-Access-Token'] = accessToken

    const response = isPublic
      ? await fetch(url, { method: 'POST', headers, body: JSON.stringify(payload) })
      : await authorizedRequest(url, { method: 'POST', headers, body: JSON.stringify(payload) })

    if (!response.ok) {
      const body = await response.json().catch(() => null)
      throw new Error(body?.error || body?.message || `导出失败（${response.status}）`)
    }
    const blob = await response.blob()
    const safeName = filename.toLowerCase().endsWith('.xlsx') ? filename : `${filename}.xlsx`
    triggerBlobDownload(blob, safeName)
  },
}
