import { authorizedRequest } from './auth.js'

/**
 * 数据血缘只读接口。全部走 GET：血缘由已发布任务自动解析，页面里没有任何写入口。
 * 非 2xx 统一抛 Error，403 给出「没有权限」而不是笼统的「操作失败」——这个模块最常见的
 * 失败原因就是账号没被授予 data.lineage.read。
 */
async function lineageRequest(path, query) {
  const search = query ? `?${new URLSearchParams(query)}` : ''
  const response = await fetch(`/api/lineage${path}${search}`, { credentials: 'same-origin' })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    if (response.status === 403) throw new Error('当前账号没有相应权限')
    if (response.status === 404) throw new Error(body?.error || '对象或任务不存在')
    throw new Error(body?.error || '读取血缘失败，请稍后重试')
  }
  const text = await response.text()
  return text ? JSON.parse(text) : null
}

/** 左侧定位栏：对象清单，可按名称/表名模糊过滤。 */
export function getLineageObjects({ keyword = '', limit = 300 } = {}) {
  const query = { limit }
  if (keyword) query.keyword = keyword
  return lineageRequest('/objects', query)
}

/** 画布：level=field|table，depth=1|2|all。 */
export function getLineageGraph({ objectId, level = 'field', depth = '1' }) {
  return lineageRequest('/graph', { objectId, level, depth })
}

/** 字段详情：depth=1|all（1 为直接上下游，all 为整条链路）。 */
export function getFieldLineage(objectId, field, depth = '1') {
  return lineageRequest(`/objects/${objectId}/fields/${encodeURIComponent(field)}`, { depth })
}

/** 任务视图。 */
export function getTaskLineage(taskId) {
  return lineageRequest(`/tasks/${taskId}`)
}

/** 影响分析（一期）：服务端算全量可达集合，不复用画布截断结果。 */
export function getLineageImpact({ objectId, field = null, direction = 'down', maxDepth = 'all', kinds = [], level = 'table', keyword = '', limit = 10000 }) {
  const query = { objectId, direction, maxDepth, level, limit }
  if (field) query.field = field
  if (kinds?.length) query.kinds = kinds.join(',')
  if (keyword) query.keyword = keyword
  return lineageRequest('/impact', query)
}

export { lineageRequest }
