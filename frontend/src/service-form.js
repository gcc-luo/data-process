const pathPattern = /^[a-z0-9]+(?:-[a-z0-9]+)*(?:\/[a-z0-9]+(?:-[a-z0-9]+)*)*$/
const parameterPattern = /^[A-Za-z][A-Za-z0-9_]{0,63}$/

export const PARAMETER_TYPES = Object.freeze(['STRING', 'INTEGER', 'DECIMAL', 'BOOLEAN', 'DATE', 'DATETIME'])
export const CONDITION_OPERATORS = Object.freeze(['EQ', 'NE', 'GT', 'GTE', 'LT', 'LTE', 'CONTAINS', 'STARTS_WITH'])
export const SORT_DIRECTIONS = Object.freeze(['ASC', 'DESC'])

export function newDraft() {
  return {
    name: '',
    description: '',
    method: 'GET',
    path: '',
    mode: 'OBJECT',
    sourceId: null,
    objectIds: [],
    outputFields: [],
    parameters: [],
    conditions: [],
    sort: [],
    sql: '',
    maxPageSize: 100,
    _modeCache: {
      OBJECT: { objectIds: [], outputFields: [], conditions: [], sort: [] },
      SQL: { objectIds: [], sql: '' },
    },
  }
}

function updateAt(list, index, patch, emptyMessage) {
  if (!Number.isInteger(index) || index < 0 || index >= list.length) throw new RangeError(emptyMessage)
  return list.map((item, i) => (i === index ? { ...item, ...patch } : item))
}

function removeAt(list, index, emptyMessage) {
  if (!Number.isInteger(index) || index < 0 || index >= list.length) throw new RangeError(emptyMessage)
  return list.filter((_, i) => i !== index)
}

export function addCondition(draft) {
  return { ...draft, conditions: [...draft.conditions, { field: '', operator: 'EQ', parameter: '' }] }
}

export function changeCondition(draft, index, patch) {
  return { ...draft, conditions: updateAt(draft.conditions, index, patch, '查询条件不存在') }
}

export function removeCondition(draft, index) {
  return { ...draft, conditions: removeAt(draft.conditions, index, '查询条件不存在') }
}

export function addParameter(draft) {
  return { ...draft, parameters: [...draft.parameters, { name: '', type: 'STRING', required: false }] }
}

export function changeParameter(draft, index, patch) {
  return { ...draft, parameters: updateAt(draft.parameters, index, patch, '入参定义不存在') }
}

export function removeParameter(draft, index) {
  return { ...draft, parameters: removeAt(draft.parameters, index, '入参定义不存在') }
}

export function addSort(draft) {
  return { ...draft, sort: [...draft.sort, { field: '', direction: 'ASC' }] }
}

export function changeSort(draft, index, patch) {
  return { ...draft, sort: updateAt(draft.sort, index, patch, '排序配置不存在') }
}

export function removeSort(draft, index) {
  return { ...draft, sort: removeAt(draft.sort, index, '排序配置不存在') }
}

export function switchMode(draft, nextMode) {
  if (!['OBJECT', 'SQL'].includes(nextMode)) throw new TypeError('查询模式仅支持 OBJECT 或 SQL')
  if (draft.mode === nextMode) return draft
  const cache = {
    OBJECT: {
      objectIds: [...(draft._modeCache?.OBJECT?.objectIds || [])],
      outputFields: [...(draft._modeCache?.OBJECT?.outputFields || [])],
      conditions: (draft._modeCache?.OBJECT?.conditions || []).map(c => ({ ...c })),
      sort: (draft._modeCache?.OBJECT?.sort || []).map(s => ({ ...s })),
    },
    SQL: {
      objectIds: [...(draft._modeCache?.SQL?.objectIds || [])],
      sql: draft._modeCache?.SQL?.sql || '',
    },
  }
  if (draft.mode === 'OBJECT') {
    cache.OBJECT = {
      objectIds: [...(draft.objectIds || [])],
      outputFields: [...(draft.outputFields || [])],
      conditions: (draft.conditions || []).map(c => ({ ...c })),
      sort: (draft.sort || []).map(s => ({ ...s })),
    }
  } else {
    cache.SQL = {
      objectIds: [...(draft.objectIds || [])],
      sql: draft.sql || '',
    }
  }
  if (nextMode === 'OBJECT') {
    return {
      ...draft,
      mode: 'OBJECT',
      objectIds: [...cache.OBJECT.objectIds],
      outputFields: [...cache.OBJECT.outputFields],
      conditions: cache.OBJECT.conditions.map(c => ({ ...c })),
      sort: cache.OBJECT.sort.map(s => ({ ...s })),
      sql: '',
      _modeCache: cache,
    }
  }
  return {
    ...draft,
    mode: 'SQL',
    objectIds: [...cache.SQL.objectIds],
    outputFields: [],
    conditions: [],
    sort: [],
    sql: cache.SQL.sql,
    _modeCache: cache,
  }
}

export function toDraftPayload(draft) {
  const base = {
    name: String(draft.name || '').trim(),
    description: String(draft.description || '').trim(),
    method: draft.method,
    path: String(draft.path || '').trim(),
    mode: draft.mode,
    sourceId: Number(draft.sourceId || 0),
    parameters: (draft.parameters || []).map(p => ({
      name: String(p.name || '').trim(),
      type: p.type,
      required: Boolean(p.required),
    })),
    maxPageSize: Number(draft.maxPageSize || 100),
  }
  if (draft.mode === 'OBJECT') {
    return {
      ...base,
      objectIds: (draft.objectIds || []).slice(0, 1).map(Number),
      outputFields: [...(draft.outputFields || [])],
      conditions: (draft.conditions || []).map(c => ({
        field: String(c.field || ''),
        operator: c.operator,
        parameter: String(c.parameter || ''),
      })),
      sort: (draft.sort || []).map(s => ({
        field: String(s.field || ''),
        direction: s.direction,
      })),
      sql: '',
    }
  }
  return {
    ...base,
    objectIds: (draft.objectIds || []).map(Number),
    outputFields: [],
    conditions: [],
    sort: [],
    sql: String(draft.sql || ''),
  }
}

export function fromServerDefinition(definition) {
  const d = definition || {}
  const base = newDraft()
  const mode = d.mode === 'SQL' ? 'SQL' : 'OBJECT'
  const objectIds = (d.objects || []).map(o => o.id)
  const outputFields = [...(d.outputFields || [])]
  const parameters = (d.parameters || []).map(p => ({
    name: p.name || '',
    type: p.type || 'STRING',
    required: Boolean(p.required),
  }))
  const conditions = (d.conditions || []).map(c => ({
    field: c.field || '',
    operator: c.operator || 'EQ',
    parameter: c.parameter || '',
  }))
  const sort = (d.sort || []).map(s => ({
    field: s.field || '',
    direction: s.direction || 'ASC',
  }))
  const sql = d.sql || ''
  return {
    ...base,
    name: d.name || '',
    description: d.description || '',
    method: d.method === 'POST' ? 'POST' : 'GET',
    path: d.path || '',
    mode,
    sourceId: d.sourceId || null,
    objectIds,
    outputFields,
    parameters,
    conditions,
    sort,
    sql,
    maxPageSize: d.maxPageSize || 100,
    _modeCache: {
      OBJECT: mode === 'OBJECT'
        ? { objectIds: [...objectIds], outputFields: [...outputFields], conditions: conditions.map(c => ({ ...c })), sort: sort.map(s => ({ ...s })) }
        : base._modeCache.OBJECT,
      SQL: mode === 'SQL'
        ? { objectIds: [...objectIds], sql }
        : base._modeCache.SQL,
    },
  }
}

export function validateStep(draft, step) {
  if (step === 0) {
    const name = String(draft.name || '').trim()
    const path = String(draft.path || '').trim()
    const maxPageSize = Number(draft.maxPageSize)
    if (!name || name.length > 160) return '请输入有效的服务名称（1-160 字）'
    if (String(draft.description || '').length > 1000) return '服务描述不能超过 1000 字'
    if (!['GET', 'POST'].includes(draft.method)) return '请求方式仅支持 GET 或 POST'
    if (!path || path.length > 180 || !pathPattern.test(path)) {
      return '服务路径仅支持小写字母、数字、连字符及单斜杠分层（如 customer/orders）'
    }
    if (!Number.isInteger(maxPageSize) || maxPageSize < 1 || maxPageSize > 1000) {
      return '每页最大行数须为 1 至 1000 的整数'
    }
    return ''
  }
  if (step === 1) {
    if (!draft.sourceId || Number(draft.sourceId) < 1) return '请选择数据源'
    const ids = draft.objectIds || []
    if (!ids.length) return '请至少选择一个已登记数据对象'
    if (draft.mode === 'OBJECT' && ids.length !== 1) return '单对象模式仅支持选择一个数据对象'

    const seenParams = new Set()
    for (const p of draft.parameters || []) {
      const pname = String(p.name || '').trim()
      if (!parameterPattern.test(pname)) return `参数名称「${pname || '空'}」无效，须以字母开头且仅含字母、数字和下划线`
      if (pname === 'page' || pname === 'size') return '参数名称不能为保留分页参数 page 或 size'
      if (!PARAMETER_TYPES.includes(p.type)) return `参数「${pname}」的类型无效`
      if (seenParams.has(pname)) return `存在重复的入参名称：${pname}`
      seenParams.add(pname)
    }

    if (draft.mode === 'OBJECT') {
      if (!(draft.outputFields || []).length) return '请至少选择一个输出字段'
      for (const c of draft.conditions || []) {
        if (!c.field || !CONDITION_OPERATORS.includes(c.operator) || !c.parameter) {
          return '请完整填写所有查询条件的字段、运算符与绑定入参'
        }
        if (!seenParams.has(String(c.parameter).trim())) {
          return `查询条件引用的入参「${c.parameter}」未在入参列表中声明`
        }
      }
      for (const s of draft.sort || []) {
        if (!s.field || !SORT_DIRECTIONS.includes(s.direction)) {
          return '请完整填写所有排序规则的字段与方向'
        }
      }
      return ''
    }

    if (!String(draft.sql || '').trim()) return '请输入只读 SELECT 查询语句'
    return ''
  }
  return ''
}

export function buildDebugParams(parameters, rawValues = {}) {
  const result = {}
  for (const p of parameters || []) {
    const raw = rawValues[p.name]
    const empty = raw === undefined || raw === null || (typeof raw === 'string' && raw.trim() === '')
    if (empty) {
      if (p.required) throw new TypeError(`请填写必填参数：${p.name}`)
      continue
    }
    if (p.type === 'BOOLEAN') {
      if (typeof raw === 'boolean') {
        result[p.name] = raw
      } else if (raw === 'true' || raw === 'false') {
        result[p.name] = raw === 'true'
      } else {
        throw new TypeError(`参数 ${p.name} 须为 true 或 false`)
      }
      continue
    }
    if (p.type === 'INTEGER') {
      const text = String(raw).trim()
      if (!/^-?\d+$/.test(text)) throw new TypeError(`参数 ${p.name} 须为整数`)
      const num = Number(text)
      result[p.name] = Number.isSafeInteger(num) ? num : text
      continue
    }
    if (p.type === 'DECIMAL') {
      const text = String(raw).trim()
      if (!/^-?\d+(?:\.\d+)?$/.test(text)) throw new TypeError(`参数 ${p.name} 须为数字`)
      result[p.name] = text
      continue
    }
    result[p.name] = String(raw)
  }
  return result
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
    return { method, url: query.size ? `${prefix}?${query}` : prefix, headers, credentials: 'omit' }
  }
  headers['Content-Type'] = 'application/json'
  return { method, url: prefix, headers, body: JSON.stringify(clean), credentials: 'omit' }
}
