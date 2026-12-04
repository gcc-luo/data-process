import test from 'node:test'
import assert from 'node:assert/strict'
import {
  BI_THEMES, BI_THEME_LIST, DEFAULT_THEME_ID, normalizeThemeId, resolveTheme, themeToCssVars, themeToChartTokens,
} from '../src/bi/bi-theme.js'

const REQUIRED = [
  'canvasBackground', 'panelBackground', 'panelBorderColor', 'panelBorderWidth', 'panelRadius', 'panelShadow',
  'panelOpacity', 'panelBlur', 'textColor', 'subTextColor', 'titleColor', 'titleSize', 'titleAlign', 'palette', 'accent', 'chartDark',
]

function luminance(hex) {
  const m = /^#([0-9a-f]{6})$/i.exec(hex)
  if (!m) return null
  const n = parseInt(m[1], 16)
  return (0.299 * ((n >> 16) & 255) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255
}

test('ships 8 themes with complete tokens and 8-color palettes', () => {
  assert.equal(BI_THEME_LIST.length, 8)
  for (const t of BI_THEME_LIST) {
    for (const key of REQUIRED) assert.notEqual(t[key], undefined, `${t.id}.${key}`)
    assert.equal(t.palette.length, 8)
    assert.ok(t.label)
  }
})

test('text color contrasts with panel/canvas luminance for solid themes', () => {
  for (const t of BI_THEME_LIST) {
    const text = luminance(t.textColor)
    const panel = luminance(t.panelBackground)
    if (text !== null && panel !== null) assert.ok(Math.abs(text - panel) > 0.5, t.id)
    assert.equal(t.chartDark, text > 0.5, `${t.id} chartDark matches text brightness`)
  }
})

test('legacy values map to new themes and unknown falls back', () => {
  assert.equal(normalizeThemeId('light'), 'business-white')
  assert.equal(normalizeThemeId('dark'), 'deep-space')
  assert.equal(normalizeThemeId('ocean'), 'deep-space')
  assert.equal(normalizeThemeId('graphite'), 'graphite-gold')
  assert.equal(normalizeThemeId('paper'), 'business-white')
  assert.equal(normalizeThemeId('nope'), DEFAULT_THEME_ID)
  assert.equal(normalizeThemeId(undefined), DEFAULT_THEME_ID)
  assert.equal(resolveTheme('zzz').id, DEFAULT_THEME_ID)
})

test('resolveTheme merges valid overrides only', () => {
  const t = resolveTheme({ themeId: 'tech-cyan', themeOverrides: { accent: '#ff0000', id: 'hack', unknown: 1, textColor: '' } })
  assert.equal(t.id, 'tech-cyan')
  assert.equal(t.accent, '#ff0000')
  assert.equal(t.textColor, BI_THEMES['tech-cyan'].textColor)
  assert.equal(t.unknown, undefined)
  assert.equal(resolveTheme('deep-space', { panelRadius: 12 }).panelRadius, 12)
})

test('css vars and chart tokens derive from the theme', () => {
  const vars = themeToCssVars('deep-space')
  assert.equal(vars['--bi-panel-bg'], BI_THEMES['deep-space'].panelBackground)
  assert.equal(vars['--bi-panel-radius'], '6px')
  const dark = themeToChartTokens('deep-space')
  const light = themeToChartTokens('business-white')
  assert.equal(dark.isDark, true)
  assert.equal(light.isDark, false)
  assert.equal(dark.palette.length, 8)
  assert.equal(light.gradient, false)
})
