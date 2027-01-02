import { kindLabel } from './lineage-kinds.js'

/**
 * 影响分析 CSV 序列化（纯函数，便于独立断言）。
 *
 * 三个约束来自 spec §4.4，改之前先读：
 * 1. UTF-8 BOM 必须在首位，否则 Excel 双击打开是乱码；
 * 2. 含逗号/引号/换行的值按 RFC 4180 加引号并双写内部引号；
 * 3. 导出范围 = 当前筛选条件下的全部结果，不受前端分页影响（由调用方保证 rows 是全量）。
 */

const BOM = '\uFEFF'

/** RFC 4180：值里出现分隔符、引号或换行时必须整段加引号，内部引号双写。 */
export function escapeCell(value) {
  if (value == null) return ''
  const text = String(value)
  return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

export const IMPACT_COLUMNS = [
  { key: 'hops', label: '层级' },
  { key: 'objectName', label: '对象' },
  { key: 'table', label: '表名' },
  { key: 'sourceName', label: '数据源' },
  { key: 'field', label: '字段' },
  { key: 'taskName', label: '关联任务' },
  { key: 'kinds', label: '转换类型' },
  { key: 'resolved', label: '解析状态' },
  { key: 'pathCount', label: '路径数' },
  { key: 'path', label: '路径摘要' }
]

/** 一行结果 → 各列文本；字段级显示「来源字段 → 目标字段」，表级留空。 */
export function rowValues(row) {
  const field = row.viaField || row.field
    ? `${row.viaField || ''}${row.viaField && row.field ? ' → ' : ''}${row.field || ''}`
    : ''
  const kinds = Object.keys(row.kinds || {}).length
    ? Object.entries(row.kinds)
        .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
        .map(([kind, count]) => (count > 1 ? `${kindLabel(kind)}×${count}` : kindLabel(kind)))
        .join('/')
    : ''
  return {
    hops: row.hops,
    objectName: row.node?.name || '',
    table: row.node?.table || '',
    sourceName: row.node?.sourceName || '',
    field,
    taskName: row.taskName ? `${row.taskName} v${row.taskVersion}` : '',
    kinds,
    resolved: row.resolved ? '已解析' : '未解析',
    pathCount: row.pathCount || 1,
    path: row.path || ''
  }
}

/**
 * meta 里的筛选条件写成开头几行 `#` 注释：人看一眼就知道这份清单是什么条件下导出的。
 * Excel 会把 `#` 行当普通文本行显示，不影响列对齐。
 */
export function metaLines(meta = {}) {
  const lines = ['# 数据血缘影响分析']
  const push = (label, value) => { if (value != null && value !== '') lines.push(`# ${label}：${value}`) }
  push('分析对象', meta.objectName ? `${meta.objectName}（${meta.table}）` : meta.table)
  push('分析维度', meta.level === 'field' ? `字段级${meta.field ? ` · ${meta.field}` : ''}` : '表级')
  push('方向', meta.directionLabel)
  push('最大层级', meta.maxDepth === 'all' ? '全部' : `${meta.maxDepth} 跳`)
  push('转换类型', meta.kindsLabel)
  push('关键字', meta.keyword)
  push('结果条数', meta.total)
  push('参与任务', meta.taskCount)
  push('未解析节点', meta.unresolvedCount)
  push('生成时间', meta.generatedAt)
  push('说明', '仅覆盖处理任务链路，BI 数据集、数据服务与外部系统暂未纳入')
  return lines
}

/** rows 必须是「当前筛选条件下的全部结果」，不能是当前页。 */
export function toCsv(rows = [], meta = {}) {
  const lines = metaLines(meta)
  lines.push(IMPACT_COLUMNS.map(column => escapeCell(column.label)).join(','))
  for (const row of rows) {
    const values = rowValues(row)
    lines.push(IMPACT_COLUMNS.map(column => escapeCell(values[column.key])).join(','))
  }
  return BOM + lines.join('\r\n')
}

/** 文件名：影响分析_{表名}_{方向}_{时间戳}.csv（时间戳用本地时间，便于和导出动作对上）。 */
export function csvFileName({ table, directionLabel, now = new Date() } = {}) {
  const pad = value => String(value).padStart(2, '0')
  const stamp = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}-${pad(now.getHours())}${pad(now.getMinutes())}`
  return `影响分析_${table || '对象'}_${directionLabel || '下游'}_${stamp}.csv`
}
