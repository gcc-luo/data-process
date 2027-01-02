/**
 * 转换类型的唯一来源：标签、颜色变量、样式类都从这里取。
 *
 * 后端 transform_kind 是固定枚举（DIRECT / RENAME / CAST / CALC / CLEAN / MASK / UNRESOLVED），
 * 页面、画布、图例、影响分析、CSV 导出都引用本文件，禁止在组件里各写一份映射——
 * 一旦枚举增项，散落的映射会静默显示成空白标签。
 */
export const LINEAGE_KINDS = {
  DIRECT: { label: '直通', variable: '--lineage-direct', className: 'k-direct', hint: '字段原样写入，未做改名或计算' },
  RENAME: { label: '改名', variable: '--lineage-rename', className: 'k-rename', hint: '字段映射到不同名称' },
  CAST: { label: '类型转换', variable: '--lineage-cast', className: 'k-cast', hint: '写入时转换了字段类型' },
  CALC: { label: '计算', variable: '--lineage-calc', className: 'k-calc', hint: '由计算表达式生成' },
  CLEAN: { label: '清洗', variable: '--lineage-clean', className: 'k-clean', hint: '清洗规则处理后的结果' },
  MASK: { label: '脱敏', variable: '--lineage-mask', className: 'k-mask', hint: '按脱敏策略写入' },
  UNRESOLVED: { label: '未解析', variable: '--lineage-unresolved', className: 'k-unresolved', hint: '任务用 SQL 脚本写入，字段映射无法解析' }
}

export const LINEAGE_KIND_ORDER = ['DIRECT', 'RENAME', 'CAST', 'CALC', 'CLEAN', 'MASK', 'UNRESOLVED']

/** 未知枚举兜底为「其他」，避免出现空白标签。 */
export function kindMeta(kind) {
  return LINEAGE_KINDS[String(kind || '').toUpperCase()] || { label: '其他', variable: '--lineage-direct', className: 'k-direct', hint: '' }
}

export function kindLabel(kind) {
  return kindMeta(kind).label
}

export function kindClass(kind) {
  return kindMeta(kind).className
}

export function kindColor(kind) {
  return `var(${kindMeta(kind).variable})`
}

/** 图例：只列出本次图里真实出现的类型，顺序固定。 */
export function kindsInEdges(edges = []) {
  const seen = new Set()
  edges.forEach(edge => {
    if (edge?.kind) seen.add(String(edge.kind).toUpperCase())
    Object.keys(edge?.kinds || {}).forEach(kind => seen.add(String(kind).toUpperCase()))
  })
  return LINEAGE_KIND_ORDER.filter(kind => seen.has(kind))
}

/** 表级边的合并类型：组内出现多种时按数量降序取首个作为主色，其余进 kinds。 */
export function primaryKind(kinds = {}) {
  const entries = Object.entries(kinds)
  if (!entries.length) return 'DIRECT'
  entries.sort((a, b) => b[1] - a[1])
  return entries[0][0]
}
