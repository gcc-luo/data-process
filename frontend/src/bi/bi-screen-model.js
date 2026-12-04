import { normalizeThemeId } from './bi-theme.js'

export const screenThemes = {
  ocean: { label: '深海', background: '#101e32', foreground: '#e3eef9', accent: '#56c6d5', chart: 'dark' },
  graphite: { label: '石墨', background: '#20252d', foreground: '#f1f2f4', accent: '#f3c369', chart: 'dark' },
  paper: { label: '浅白', background: '#f4f7fa', foreground: '#20394d', accent: '#287598', chart: 'light' },
}

export const screenComponents = { text: '文本', frame: '装饰边框', line: '装饰线', chart: '图表' }

export function defaultScreenConfig() {
  return { width: 1920, height: 1080, themeId: 'deep-space', frameId: 'corner', background: { mode: 'theme' } }
}

/** Upgrades legacy screen configs (theme: ocean/graphite/paper) in place; legacy screens keep a frameless look. */
export function normalizeScreenConfig(config) {
  if (!config || typeof config !== 'object') return config
  const legacy = config.themeId === undefined
  config.themeId = normalizeThemeId(config.themeId ?? config.theme)
  if (!config.frameId) config.frameId = legacy ? 'none' : 'plain'
  if (!config.background || typeof config.background !== 'object') config.background = { mode: 'theme' }
  return config
}

export function newId() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
}

export function createPage(number) {
  return { id: newId(), name: `页面 ${number}`, items: [], guides: { x: [], y: [] } }
}

export function createScreenItem(type, config, chart) {
  return {
    id: newId(), type, name: chart?.name || screenComponents[type],
    x: 40, y: 40, width: Math.min(config.width - 40, type === 'chart' ? 480 : 360),
    height: type === 'chart' ? 280 : 80,
    ...(type === 'text' ? { text: '文本', fontSize: 36 } : {}),
    ...(chart ? { chart } : {}),
  }
}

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
