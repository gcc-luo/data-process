/** Visual theme tokens shared by BI dashboards and screens. All values are original designs. */

const base = {
  canvasPattern: 'none',
  panelBorderWidth: 1,
  panelRadius: 6,
  panelShadow: 'none',
  panelOpacity: 1,
  panelBlur: 0,
  titleSize: 14,
  titleAlign: 'left',
  gradient: false,
}

function theme(id, label, dark, fields) {
  return Object.freeze({ ...base, id, label, chartDark: dark, ...fields })
}

export const BI_THEMES = Object.freeze({
  'deep-space': theme('deep-space', '深空蓝', true, {
    canvasBackground: 'linear-gradient(160deg, #07142b 0%, #0c2347 100%)', canvasPattern: 'grid',
    panelBackground: 'rgba(14, 38, 79, 0.72)', panelBorderColor: 'rgba(86, 182, 255, 0.45)', panelShadow: '0 0 14px rgba(40, 140, 255, 0.18)',
    textColor: '#e6f1ff', subTextColor: '#8fb2dc', titleColor: '#7cd4ff', accent: '#3ea8ff', gradient: true,
    palette: ['#3ea8ff', '#2ee6c4', '#ffc857', '#8f7bff', '#ff7a9c', '#46d1ff', '#9be15d', '#ff9f43'],
  }),
  'tech-cyan': theme('tech-cyan', '科技青', true, {
    canvasBackground: 'linear-gradient(150deg, #04201f 0%, #08383a 100%)', canvasPattern: 'dots',
    panelBackground: 'rgba(6, 52, 54, 0.7)', panelBorderColor: 'rgba(52, 232, 207, 0.4)', panelShadow: '0 0 14px rgba(30, 220, 190, 0.16)',
    textColor: '#dffcf7', subTextColor: '#86c9c0', titleColor: '#4df0d8', accent: '#27e0c6', gradient: true,
    palette: ['#27e0c6', '#4aa8ff', '#f6d365', '#b18cff', '#ff8a7a', '#5be39a', '#37c8f0', '#ffb347'],
  }),
  'night-violet': theme('night-violet', '暗夜紫', true, {
    canvasBackground: 'linear-gradient(155deg, #130c2b 0%, #261552 100%)', canvasPattern: 'grid',
    panelBackground: 'rgba(40, 24, 86, 0.7)', panelBorderColor: 'rgba(166, 134, 255, 0.45)', panelShadow: '0 0 14px rgba(140, 100, 255, 0.2)',
    textColor: '#efe9ff', subTextColor: '#a99bd6', titleColor: '#c3a8ff', accent: '#a07bff', gradient: true,
    palette: ['#a07bff', '#ff72b6', '#4fd6ff', '#ffd166', '#5ee6a8', '#ff8f6b', '#7c9cff', '#d98cff'],
  }),
  'graphite-gold': theme('graphite-gold', '石墨金', true, {
    canvasBackground: 'linear-gradient(160deg, #15171c 0%, #23262e 100%)',
    panelBackground: 'rgba(36, 39, 48, 0.85)', panelBorderColor: 'rgba(240, 192, 96, 0.4)', panelShadow: '0 2px 12px rgba(0, 0, 0, 0.35)',
    textColor: '#f3f1ea', subTextColor: '#a8a496', titleColor: '#f0c060', accent: '#f0c060', panelRadius: 4,
    palette: ['#f0c060', '#6fb7ff', '#7ddc9a', '#ff8a70', '#b79cff', '#4fd0d0', '#e8a0c8', '#c9d36a'],
  }),
  'business-white': theme('business-white', '商务白', false, {
    canvasBackground: '#f3f6fb',
    panelBackground: '#ffffff', panelBorderColor: '#e3e8ef', panelShadow: '0 1px 3px rgba(15, 23, 42, 0.06)',
    textColor: '#1f2937', subTextColor: '#6b7280', titleColor: '#1f2937', accent: '#3b82f6',
    palette: ['#3b82f6', '#10b981', '#f59e0b', '#6366f1', '#ec4899', '#14b8a6', '#f97316', '#8b5cf6'],
  }),
  'fresh-green': theme('fresh-green', '清新绿', false, {
    canvasBackground: 'linear-gradient(160deg, #f1faf4 0%, #e3f5ea 100%)',
    panelBackground: '#ffffff', panelBorderColor: '#cfe9d9', panelShadow: '0 2px 8px rgba(30, 140, 80, 0.08)', panelRadius: 10,
    textColor: '#1d3b2a', subTextColor: '#5c7d69', titleColor: '#17803f', accent: '#22a85a',
    palette: ['#22a85a', '#3b9eff', '#f5a623', '#8e6bd8', '#ef6f6c', '#1fb5a3', '#9bc53d', '#f78fb3'],
  }),
  'warm-orange': theme('warm-orange', '暖阳橙', false, {
    canvasBackground: 'linear-gradient(160deg, #fff7ee 0%, #ffeedb 100%)',
    panelBackground: '#ffffff', panelBorderColor: '#f6dcc0', panelShadow: '0 2px 8px rgba(220, 120, 30, 0.1)', panelRadius: 10,
    textColor: '#3d2a17', subTextColor: '#8a6a4a', titleColor: '#d9650f', accent: '#f08a24',
    palette: ['#f08a24', '#e5484d', '#3b82f6', '#2fb27a', '#8b5cf6', '#f5c542', '#14a3b8', '#d6578a'],
  }),
  'minimal-gray': theme('minimal-gray', '极简灰', false, {
    canvasBackground: '#eceef1',
    panelBackground: '#fafafa', panelBorderColor: '#d8dbe0', panelShadow: 'none', panelRadius: 2,
    textColor: '#2b2f36', subTextColor: '#777e89', titleColor: '#2b2f36', accent: '#4b5563',
    palette: ['#4b5563', '#7c8aa5', '#a3a9b5', '#2f6fb2', '#b0733a', '#5c9e83', '#8a6aa8', '#c0504d'],
  }),
})

export const BI_THEME_LIST = Object.freeze(Object.values(BI_THEMES))
export const DEFAULT_THEME_ID = 'business-white'

const LEGACY = Object.freeze({
  light: 'business-white', dark: 'deep-space',
  ocean: 'deep-space', graphite: 'graphite-gold', paper: 'business-white',
})

export function normalizeThemeId(id) {
  if (typeof id !== 'string') return DEFAULT_THEME_ID
  if (BI_THEMES[id]) return id
  return LEGACY[id] || DEFAULT_THEME_ID
}

/** Resolves an id, legacy value, theme object, or { themeId, themeOverrides } into a full theme. */
export function resolveTheme(input, overrides = null) {
  let id = input
  let extra = overrides
  if (input && typeof input === 'object') {
    if (input.palette && input.panelBackground) return { ...input, ...(overrides || {}) }
    id = input.themeId ?? input.theme
    extra = input.themeOverrides ?? overrides
  }
  const resolved = BI_THEMES[normalizeThemeId(id)]
  if (!extra || typeof extra !== 'object') return resolved
  const merged = { ...resolved }
  for (const [key, value] of Object.entries(extra)) {
    if (value !== undefined && value !== null && value !== '' && key in resolved && key !== 'id') merged[key] = value
  }
  return merged
}

/** CSS custom properties injected on a canvas root. */
export function themeToCssVars(input, overrides = null) {
  const t = resolveTheme(input, overrides)
  return {
    '--bi-canvas-bg': t.canvasBackground,
    '--bi-panel-bg': t.panelBackground,
    '--bi-panel-border': t.panelBorderColor,
    '--bi-panel-border-width': `${t.panelBorderWidth}px`,
    '--bi-panel-radius': `${t.panelRadius}px`,
    '--bi-panel-shadow': t.panelShadow,
    '--bi-panel-opacity': String(t.panelOpacity),
    '--bi-panel-blur': `${t.panelBlur}px`,
    '--bi-text': t.textColor,
    '--bi-sub-text': t.subTextColor,
    '--bi-title': t.titleColor,
    '--bi-title-size': `${t.titleSize}px`,
    '--bi-title-align': t.titleAlign,
    '--bi-accent': t.accent,
  }
}

/** Chart tokens consumed by the ECharts option builders. */
export function themeToChartTokens(input, overrides = null) {
  const t = resolveTheme(input, overrides)
  const dark = t.chartDark
  return {
    isDark: dark,
    textColor: t.textColor,
    subTextColor: t.subTextColor,
    axisLineColor: dark ? 'rgba(255, 255, 255, 0.22)' : '#d1d5db',
    splitLineColor: dark ? 'rgba(255, 255, 255, 0.1)' : '#e5e7eb',
    tooltipBg: dark ? '#10203d' : '#ffffff',
    tooltipBorder: dark ? t.panelBorderColor : '#e5e7eb',
    palette: t.palette,
    gradient: Boolean(t.gradient),
  }
}
