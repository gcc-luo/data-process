/**
 * 富交互回复解析与几何计算。
 *
 * 助手消息正文中的 ```answer-ui 围栏块用于承载行内富数据块，每行一个 JSON 对象
 * （或整个围栏为一个 JSON 数组 / 对象），支持的块类型：
 * - stats:   {"type":"stats","items":[{"label":"运行总数","value":"128","unit":"次","delta":"较上周 +12.3%","tone":"up"}]}
 * - chart:   {"type":"chart","title":"每日运行次数","unit":"次","variant":"line|bar","data":[{"label":"12-25","value":14}]}
 * - table:   {"type":"table","title":"标题","note":"共 2 个","columns":["任务名称","失败次数"],"rows":[["订单汇总同步","3 次"]]}
 * - choices: {"type":"choices","caption":"下一步你可以","items":["查看失败任务详情"]}
 *
 * 其余正文内容仍交给 renderSafeMarkdown 渲染；无法解析的块会被丢弃，绝不作为原始 JSON 展示。
 */

export const RICH_BLOCK_TYPES = ['stats', 'chart', 'table', 'choices']

const LIMITS = {
  blocks: 12,
  statsItems: 4,
  chartPoints: 24,
  tableColumns: 6,
  tableRows: 30,
  choices: 4,
}

const TONES = new Set(['up', 'down', 'warn'])
const CELL_TONES = new Set(['danger', 'warn', 'success'])
const ALIGNS = new Set(['left', 'center', 'right'])

function clip(value, max = 120) {
  const text = value === null || value === undefined ? '' : String(value).trim()
  return text.length > max ? `${text.slice(0, max - 1)}…` : text
}

function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}

function normalizeStats(raw) {
  if (!Array.isArray(raw.items)) return null
  const items = []
  for (const item of raw.items) {
    if (!isPlainObject(item)) continue
    const label = clip(item.label, 30)
    if (!label || item.value === undefined || item.value === null || item.value === '') continue
    const unit = clip(item.unit, 8)
    const delta = clip(item.delta, 40)
    const tone = TONES.has(item.tone) ? item.tone : ''
    items.push({ label, value: clip(item.value, 20), unit, delta, tone })
    if (items.length >= LIMITS.statsItems) break
  }
  if (!items.length) return null
  return { type: 'stats', items }
}

function normalizeChart(raw) {
  if (!Array.isArray(raw.data)) return null
  const data = []
  for (const point of raw.data) {
    if (!isPlainObject(point)) continue
    const value = Number(point.value)
    if (!Number.isFinite(value)) continue
    const label = clip(point.label, 16)
    if (!label) continue
    data.push({ label, value })
    if (data.length >= LIMITS.chartPoints) break
  }
  if (!data.length) return null
  return {
    type: 'chart',
    variant: raw.variant === 'bar' ? 'bar' : 'line',
    title: clip(raw.title, 40),
    unit: clip(raw.unit, 10),
    data,
  }
}

function normalizeCell(cell) {
  if (isPlainObject(cell)) {
    const text = clip(cell.text ?? cell.value ?? '', 80)
    const tone = CELL_TONES.has(cell.tone) ? cell.tone : ''
    return { text, tone }
  }
  return { text: clip(cell, 80), tone: '' }
}

function normalizeTable(raw) {
  if (!Array.isArray(raw.columns) || !raw.columns.length) return null
  const columns = []
  for (let i = 0; i < raw.columns.length && columns.length < LIMITS.tableColumns; i += 1) {
    const col = raw.columns[i]
    let label = ''
    let align = i === 0 ? 'left' : 'right'
    if (isPlainObject(col)) {
      label = clip(col.label ?? col.title ?? '', 24)
      if (ALIGNS.has(col.align)) align = col.align
    } else {
      label = clip(col, 24)
    }
    if (!label) continue
    columns.push({ label, align })
  }
  if (!columns.length) return null
  const rows = []
  if (Array.isArray(raw.rows)) {
    for (const row of raw.rows) {
      const cells = Array.isArray(row) ? row : [row]
      const normalized = cells.slice(0, columns.length).map(normalizeCell)
      while (normalized.length < columns.length) normalized.push({ text: '', tone: '' })
      if (normalized.every(cell => !cell.text)) continue
      rows.push(normalized)
      if (rows.length >= LIMITS.tableRows) break
    }
  }
  if (!rows.length) return null
  return {
    type: 'table',
    title: clip(raw.title, 40),
    note: clip(raw.note, 24),
    columns,
    rows,
  }
}

function normalizeChoices(raw) {
  if (!Array.isArray(raw.items)) return null
  const items = []
  for (const item of raw.items) {
    let label = ''
    let send = ''
    if (isPlainObject(item)) {
      label = clip(item.label, 80)
      send = clip(item.send ?? item.label, 200)
    } else {
      label = clip(item, 80)
      send = clip(item, 200)
    }
    if (!label || !send) continue
    items.push({ label, send })
    if (items.length >= LIMITS.choices) break
  }
  if (!items.length) return null
  return {
    type: 'choices',
    caption: clip(raw.caption, 40) || '下一步你可以',
    items,
  }
}

const NORMALIZERS = {
  stats: normalizeStats,
  chart: normalizeChart,
  table: normalizeTable,
  choices: normalizeChoices,
}

/** 规范化单个块，非法返回 null。 */
export function normalizeRichBlock(raw) {
  if (!isPlainObject(raw) || !RICH_BLOCK_TYPES.includes(raw.type)) return null
  const normalizer = NORMALIZERS[raw.type]
  if (!normalizer) return null
  try {
    return normalizer(raw)
  } catch {
    return null
  }
}

/** 解析 answer-ui 围栏正文（JSONL 或单个 JSON 数组/对象）。 */
export function parseRichFence(body) {
  const text = String(body ?? '').trim()
  if (!text) return []
  let candidates = null
  try {
    const parsed = JSON.parse(text)
    if (Array.isArray(parsed)) candidates = parsed
    else if (isPlainObject(parsed) && Array.isArray(parsed.blocks)) candidates = parsed.blocks
    else candidates = [parsed]
  } catch {
    candidates = []
    for (const rawLine of text.split('\n')) {
      const line = rawLine.trim()
      if (!line || !line.startsWith('{')) continue
      try {
        candidates.push(JSON.parse(line))
      } catch {
        // 忽略不完整或非法行
      }
    }
  }
  if (!Array.isArray(candidates)) return []
  const blocks = []
  for (const candidate of candidates) {
    const block = normalizeRichBlock(candidate)
    if (block) blocks.push(block)
    if (blocks.length >= LIMITS.blocks) break
  }
  return blocks
}

/**
 * 将回复正文拆分为 Markdown 片段与富数据块片段。
 * 流式输出时未闭合的 answer-ui 围栏会被暂时丢弃，避免原始 JSON 闪现。
 */
export function splitAnswerSegments(content, streaming = false) {
  const text = String(content ?? '').replace(/\r\n?/g, '\n')
  if (!text.trim()) return []
  const lines = text.split('\n')
  const segments = []
  let markdownLines = []
  let fence = null

  const flushMarkdown = () => {
    const raw = markdownLines.join('\n').trim()
    markdownLines = []
    if (raw) segments.push({ kind: 'markdown', content: raw })
  }

  for (const line of lines) {
    const open = line.match(/^\s*```([A-Za-z0-9_-]*)\s*$/)
    if (!fence) {
      if (open) {
        if (open[1].toLowerCase() === 'answer-ui') {
          flushMarkdown()
          fence = { kind: 'answer', lines: [] }
        } else {
          fence = { kind: 'code', lines: [line] }
        }
        continue
      }
      markdownLines.push(line)
      continue
    }
    if (fence.kind === 'code') {
      fence.lines.push(line)
      if (/^\s*```\s*$/.test(line)) {
        markdownLines.push(...fence.lines)
        fence = null
      }
      continue
    }
    // answer-ui 围栏
    if (/^\s*```\s*$/.test(line)) {
      const blocks = parseRichFence(fence.lines.join('\n'))
      if (blocks.length) segments.push({ kind: 'rich', blocks })
      fence = null
    } else {
      fence.lines.push(line)
    }
  }

  if (fence && fence.kind === 'code') markdownLines.push(...fence.lines)
  // answer-ui 未闭合（流式或模型未写结束围栏）直接丢弃
  flushMarkdown()
  return segments
}

/** 复制回复时剥离 answer-ui 围栏，只保留正文。 */
export function stripAnswerUi(content) {
  const text = String(content ?? '').replace(/\r\n?/g, '\n')
  if (!text) return ''
  const out = []
  let inRich = false
  let inCode = false
  for (const line of text.split('\n')) {
    if (inCode) {
      out.push(line)
      if (/^\s*```\s*$/.test(line)) inCode = false
      continue
    }
    if (inRich) {
      if (/^\s*```\s*$/.test(line)) inRich = false
      continue
    }
    const open = line.match(/^\s*```([A-Za-z0-9_-]*)\s*$/)
    if (open && open[1].toLowerCase() === 'answer-ui') {
      inRich = true
      continue
    }
    if (open) inCode = true
    out.push(line)
  }
  return out.join('\n').replace(/\n{3,}/g, '\n\n').trim()
}

/** 耗时文案：不足 100ms 用毫秒，否则用一位小数的秒。 */
export function formatStepDuration(ms) {
  if (ms === null || ms === undefined || ms === '') return ''
  const value = Number(ms)
  if (!Number.isFinite(value) || value < 0) return ''
  if (value < 100) return `${Math.round(value)} 毫秒`
  return `${(value / 1000).toFixed(1)} 秒`
}

const CHART = {
  width: 366,
  height: 144,
  left: 30,
  right: 6,
  top: 16,
  bottom: 112,
  labelY: 132,
}

const round2 = value => Math.round(value * 100) / 100

function niceStep(raw) {
  if (!(raw > 0)) return 1
  const magnitude = 10 ** Math.floor(Math.log10(raw))
  const norm = raw / magnitude
  let step
  if (norm <= 1) step = 1
  else if (norm <= 2) step = 2
  else if (norm <= 2.5) step = 2.5
  else if (norm <= 5) step = 5
  else step = 10
  return step * magnitude
}

export function formatChartNumber(value) {
  if (!Number.isFinite(value)) return ''
  const rounded = Math.round(value * 100) / 100
  return Number.isInteger(rounded) ? String(rounded) : String(rounded).replace(/0+$/, '').replace(/\.$/, '')
}

/** 计算折线/柱状图的 SVG 几何信息（固定 viewBox，随容器宽度缩放）。 */
export function buildChartModel(block) {
  const data = (block?.data || []).filter(
    point => point && Number.isFinite(Number(point.value)),
  ).map(point => ({ label: String(point.label ?? ''), value: Number(point.value) }))
  if (!data.length) return null

  const values = data.map(point => point.value)
  const rawMax = Math.max(0, ...values)
  const rawMin = Math.min(0, ...values)
  const step = niceStep((rawMax - rawMin || 1) / 3)
  let niceMax = Math.ceil(rawMax / step) * step
  let niceMin = Math.floor(rawMin / step) * step
  if (niceMax === niceMin) niceMax = niceMin + step * 3
  const span = niceMax - niceMin

  const plotWidth = CHART.width - CHART.left - CHART.right
  const plotHeight = CHART.bottom - CHART.top
  const yOf = value => CHART.bottom - ((value - niceMin) / span) * plotHeight

  const ticks = []
  const intervals = Math.max(1, Math.round(span / step))
  for (let i = 0; i <= intervals; i += 1) {
    const value = niceMin + step * i
    ticks.push({
      value,
      label: formatChartNumber(value),
      y: round2(yOf(value)),
    })
  }

  const count = data.length
  const variant = block?.variant === 'bar' ? 'bar' : 'line'
  const points = []

  if (variant === 'line') {
    data.forEach((point, index) => {
      const x = count === 1
        ? CHART.left + plotWidth / 2
        : CHART.left + (plotWidth * index) / (count - 1)
      points.push({
        x: round2(x),
        y: round2(yOf(point.value)),
        value: point.value,
        label: point.label,
        display: formatChartNumber(point.value),
      })
    })
  } else {
    const band = plotWidth / count
    const barWidth = Math.max(4, Math.min(22, band * 0.52))
    const zeroY = yOf(Math.max(niceMin, 0))
    data.forEach((point, index) => {
      const center = CHART.left + band * (index + 0.5)
      const y = yOf(point.value)
      const top = Math.min(y, zeroY)
      points.push({
        x: round2(center),
        cx: round2(center),
        y: round2(top),
        height: round2(Math.max(1, Math.abs(zeroY - y))),
        value: point.value,
        label: point.label,
        display: formatChartNumber(point.value),
      })
    })
  }

  const labelStep = count > 7 ? Math.ceil(count / 7) : 1
  const xLabels = []
  data.forEach((point, index) => {
    const isLast = index === count - 1
    if (index % labelStep !== 0 && !isLast) return
    if (isLast && xLabels.length) {
      const previous = xLabels[xLabels.length - 1]
      const currentX = points[index].x
      if (currentX - previous.x < 30) xLabels.pop()
    }
    xLabels.push({ x: points[index].x, label: point.label })
  })

  return {
    width: CHART.width,
    height: CHART.height,
    variant,
    plot: {
      left: CHART.left,
      right: CHART.width - CHART.right,
      top: CHART.top,
      bottom: CHART.bottom,
    },
    labelY: CHART.labelY,
    ticks,
    points,
    xLabels,
    linePoints: variant === 'line' ? points.map(point => `${point.x},${point.y}`).join(' ') : '',
    barWidth: variant === 'bar'
      ? round2(Math.max(4, Math.min(22, (plotWidth / count) * 0.52)))
      : 0,
    showValues: count <= 12,
  }
}
