export const screenThemes = {
  ocean: { label: '深海', background: '#101e32', foreground: '#e3eef9', accent: '#56c6d5', chart: 'dark' },
  graphite: { label: '石墨', background: '#20252d', foreground: '#f1f2f4', accent: '#f3c369', chart: 'dark' },
  paper: { label: '浅白', background: '#f4f7fa', foreground: '#20394d', accent: '#287598', chart: 'light' },
}

export const screenComponents = { text: '文本', frame: '装饰边框', line: '装饰线', chart: '图表' }

export function defaultScreenConfig() {
  return { width: 1920, height: 1080, theme: 'ocean' }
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
