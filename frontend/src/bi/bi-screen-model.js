import { normalizeThemeId } from './bi-theme.js'
import {
  DEFAULT_TEXT_STYLE,
  buildShowcasePageItems as buildShowcaseItems,
  defaultDecorationProps,
  isDecorationType,
} from './bi-decoration-model.js'

export const screenThemes = {
  ocean: { label: '深海', background: '#101e32', foreground: '#e3eef9', accent: '#56c6d5', chart: 'dark' },
  graphite: { label: '石墨', background: '#20252d', foreground: '#f1f2f4', accent: '#f3c369', chart: 'dark' },
  paper: { label: '浅白', background: '#f4f7fa', foreground: '#20394d', accent: '#287598', chart: 'light' },
}

export const screenComponents = {
  text: '文本',
  frame: '装饰边框',
  line: '装饰线',
  chart: '图表',
  image: '图片',
  clock: '实时时钟',
  filter: '过滤组件',
  header: '顶部标题栏',
  'section-title': '分区标题',
  'screen-border': '整屏边框',
  'kpi-badge': '指标标签',
  ring: '圆环装饰',
}

export const BASIC_COMPONENTS = Object.freeze([
  ['chart', '图表'],
  ['text', '文本'],
  ['image', '图片'],
  ['clock', '实时时钟'],
  ['filter', '过滤组件'],
  ['frame', '装饰边框'],
  ['line', '装饰线'],
])

export const DECORATION_COMPONENTS = Object.freeze([
  ['header', '顶部标题栏'],
  ['section-title', '分区标题'],
  ['screen-border', '整屏边框'],
  ['kpi-badge', '指标标签'],
  ['ring', '圆环装饰'],
])

export function defaultScreenConfig() {
  return {
    width: 1920,
    height: 1080,
    themeId: 'deep-space',
    frameId: 'corner',
    background: { mode: 'theme' },
    carouselSeconds: 0,
    refreshSeconds: 0,
    enableLinkage: true,
  }
}

/** Upgrades legacy screen configs (theme: ocean/graphite/paper) in place; legacy screens keep a frameless look. */
export function normalizeScreenConfig(config) {
  if (!config || typeof config !== 'object') return config
  const legacy = config.themeId === undefined
  config.themeId = normalizeThemeId(config.themeId ?? config.theme)
  if (!config.frameId) config.frameId = legacy ? 'none' : 'plain'
  if (!config.background || typeof config.background !== 'object') config.background = { mode: 'theme' }
  if (!Number.isFinite(Number(config.carouselSeconds))) config.carouselSeconds = 0
  if (!Number.isFinite(Number(config.refreshSeconds))) config.refreshSeconds = 0
  if (config.enableLinkage === undefined) config.enableLinkage = true
  return config
}

export function newId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
}

export function createPage(number) {
  return { id: newId(), name: `页面 ${number}`, items: [], guides: { x: [], y: [] } }
}

export function createScreenItem(type, config = { width: 1920, height: 1080 }, chart) {
  const w = Number(config?.width) || 1920
  const h = Number(config?.height) || 1080
  const base = { id: newId(), type, name: chart?.name || screenComponents[type] || type }

  if (type === 'header') {
    return { ...base, x: 0, y: 0, width: w, height: Math.min(h, 96), ...defaultDecorationProps('header') }
  }
  if (type === 'section-title') {
    return { ...base, x: 40, y: Math.min(h - 42, 120), width: Math.min(w - 80, 420), height: 42, ...defaultDecorationProps('section-title') }
  }
  if (type === 'screen-border') {
    return { ...base, x: 0, y: 0, width: w, height: h, ...defaultDecorationProps('screen-border') }
  }
  if (type === 'kpi-badge') {
    return { ...base, x: 80, y: Math.min(h - 108, 180), width: Math.min(w - 80, 240), height: 108, ...defaultDecorationProps('kpi-badge') }
  }
  if (type === 'ring') {
    const size = Math.min(w, h, 380)
    return {
      ...base,
      x: Math.max(0, Math.round((w - size) / 2)),
      y: Math.max(0, Math.round((h - size) / 2)),
      width: size,
      height: size,
      ...defaultDecorationProps('ring'),
    }
  }
  if (type === 'image') {
    return {
      ...base,
      x: 40,
      y: 40,
      width: Math.min(w - 40, 400),
      height: Math.min(h - 40, 260),
      src: '',
      fit: 'contain',
      radius: 6,
      opacity: 1,
    }
  }
  if (type === 'clock') {
    return {
      ...base,
      x: 40,
      y: 28,
      width: Math.min(w - 40, 320),
      height: 56,
      format: 'YYYY-MM-DD HH:mm:ss',
      showWeekday: false,
      fontSize: 24,
      fontWeight: 600,
      letterSpacing: 1,
      textAlign: 'left',
      color: '',
      fontFamily: '"DIN Alternate", "Roboto Mono", ui-monospace, monospace',
      textGlow: true,
    }
  }
  if (type === 'filter') {
    return {
      ...base,
      x: 40,
      y: 110,
      width: Math.min(w - 40, 360),
      height: 84,
      widget: { label: '筛选条件', datasetId: null, field: '', kind: 'select', targetChartIds: [] },
    }
  }
  if (type === 'frame') {
    return { ...base, x: 40, y: 40, width: Math.min(w - 40, 440), height: Math.min(h - 40, 280), frameId: 'corner', opacity: 1 }
  }
  if (type === 'text') {
    return {
      ...base,
      x: 40,
      y: 40,
      width: Math.min(w - 40, 360),
      height: 80,
      text: '文本',
      fontSize: 36,
      ...DEFAULT_TEXT_STYLE,
    }
  }
  return {
    ...base,
    x: 40,
    y: 40,
    width: Math.min(w - 40, type === 'chart' ? 480 : 360),
    height: type === 'chart' ? 280 : 80,
    ...(chart ? { chart } : {}),
  }
}

export function buildShowcasePageItems(config) {
  return buildShowcaseItems(config, newId)
}

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

/** Pure clock formatter for live screen clock widgets. */
export function formatClockTime(dateInput, format = 'YYYY-MM-DD HH:mm:ss', showWeekday = false) {
  const d = dateInput instanceof Date ? dateInput : new Date(dateInput)
  if (Number.isNaN(d.getTime())) return ''
  const pad = n => String(n).padStart(2, '0')
  const yyyy = d.getFullYear()
  const mm = pad(d.getMonth() + 1)
  const dd = pad(d.getDate())
  const hh = pad(d.getHours())
  const mi = pad(d.getMinutes())
  const ss = pad(d.getSeconds())
  let out = `${yyyy}-${mm}-${dd} ${hh}:${mi}:${ss}`
  if (format === 'HH:mm:ss') out = `${hh}:${mi}:${ss}`
  else if (format === 'YYYY-MM-DD') out = `${yyyy}-${mm}-${dd}`
  else if (format === 'YYYY年MM月DD日 HH:mm:ss') out = `${yyyy}年${mm}月${dd}日 ${hh}:${mi}:${ss}`
  return showWeekday ? `${out} ${WEEKDAYS[d.getDay()]}` : out
}

/** Returns the next page id in round-robin order for multi-page screen carousels. */
export function nextCarouselPageId(pages, currentPageId) {
  if (!Array.isArray(pages) || pages.length < 2) return currentPageId ?? pages?.[0]?.id ?? null
  const idx = pages.findIndex(p => p.id === currentPageId)
  const next = idx < 0 ? 0 : (idx + 1) % pages.length
  return pages[next].id
}

export { isDecorationType }

export function snapPosition(value, size, targets, threshold) {
  let best = { value, distance: threshold, guide: null }
  for (const target of targets) {
    for (const offset of [0, size / 2, size]) {
      const candidate = target - offset
      const distance = Math.abs(candidate - value)
      if (distance <= best.distance) best = { value: candidate, distance, guide: target }
    }
  }
  return best
}

export function itemBounds(items) {
  const left = Math.min(...items.map(item => item.x))
  const top = Math.min(...items.map(item => item.y))
  const right = Math.max(...items.map(item => item.x + item.width))
  const bottom = Math.max(...items.map(item => item.y + item.height))
  return { x: left, y: top, width: right - left, height: bottom - top }
}

export function selectionUnits(items) {
  const units = new Map()
  for (const item of items) {
    const key = item.groupId ? `group:${item.groupId}` : `item:${item.id}`
    if (!units.has(key)) units.set(key, [])
    units.get(key).push(item)
  }
  return [...units.values()].map(members => ({ members, ...itemBounds(members) }))
}

export function arrangeUnits(units, axis, action) {
  const size = axis === 'x' ? 'width' : 'height'
  if (action === 'distribute') {
    const ordered = [...units].sort((a, b) => a[axis] - b[axis])
    const first = ordered[0]
    const last = ordered.at(-1)
    const total = ordered.reduce((sum, unit) => sum + unit[size], 0)
    const gap = (last[axis] + last[size] - first[axis] - total) / (ordered.length - 1)
    if (gap < 0) return false
    let cursor = first[axis]
    for (const unit of ordered) {
      const shift = Math.round(cursor) - unit[axis]
      for (const item of unit.members) item[axis] += shift
      cursor += unit[size] + gap
    }
    return true
  }
  const min = Math.min(...units.map(unit => unit[axis]))
  const max = Math.max(...units.map(unit => unit[axis] + unit[size]))
  for (const unit of units) {
    const coordinate = action === 'start' ? min : action === 'end' ? max - unit[size] : (min + max - unit[size]) / 2
    const shift = Math.round(coordinate) - unit[axis]
    for (const item of unit.members) item[axis] += shift
  }
  return true
}
