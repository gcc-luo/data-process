const pathPattern = /^[a-z0-9]+(?:-[a-z0-9]+)*(?:\/[a-z0-9]+(?:-[a-z0-9]+)*)*$/
const parameterPattern = /^[A-Za-z][A-Za-z0-9_]{0,63}$/

export function newDraft() {
  return { name: '', description: '', method: 'GET', path: '', mode: 'OBJECT', sourceId: null,
    objectIds: [], outputFields: [], parameters: [], conditions: [], sort: [], sql: '', maxPageSize: 100 }
}

export function addCondition(draft) {
  return { ...draft, conditions: [...draft.conditions, { field: '', operator: 'EQ', parameter: '' }] }
}

export function changeCondition(draft, index, patch) {
  if (!Number.isInteger(index) || index < 0 || index >= draft.conditions.length) throw new RangeError('查询条件不存在')
  const conditions = draft.conditions.map((condition, i) => i === index ? { ...condition, ...patch } : condition)
  return { ...draft, conditions }
}

export function removeCondition(draft, index) {
  if (!Number.isInteger(index) || index < 0 || index >= draft.conditions.length) throw new RangeError('查询条件不存在')
  return { ...draft, conditions: draft.conditions.filter((_, i) => i !== index) }
}

export function buildExternalRequest(method, path, params, token) {
  if (!['GET', 'POST'].includes(method) || typeof path !== 'string' || path.length > 180 || !pathPattern.test(path))
    throw new TypeError('服务路径或请求方式无效')
  if (typeof token !== 'string' || !token || !params || typeof params !== 'object' || Array.isArray(params))
    throw new TypeError('调用凭据或参数无效')
  const clean = {}
  for (const [key, value] of Object.entries(params)) {
    if (!parameterPattern.test(key)) throw new TypeError('参数名称无效')
    if (value === null || value === undefined) continue
    if (!['string', 'number', 'boolean'].includes(typeof value) || (typeof value === 'number' && !Number.isFinite(value)))
      throw new TypeError('参数值无效')
    clean[key] = value
  }
  const headers = { Accept: 'application/json', Authorization: `Bearer ${token}` }
  const prefix = `/api/data-service/${path}`
  if (method === 'GET') {
    const query = new URLSearchParams()
    for (const [key, value] of Object.entries(clean)) query.set(key, String(value))
    return { method, url: query.size ? `${prefix}?${query}` : prefix, headers }
  }
  headers['Content-Type'] = 'application/json'
  return { method, url: prefix, headers, body: JSON.stringify(clean) }
}
