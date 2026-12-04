import test from 'node:test'
import assert from 'node:assert/strict'
import {
  BASIC_COMPONENTS,
  createScreenItem,
  defaultScreenConfig,
  formatClockTime,
  nextCarouselPageId,
  normalizeScreenConfig,
} from '../src/bi/bi-screen-model.js'

test('screen components include image, clock and filter with sensible defaults', () => {
  const keys = BASIC_COMPONENTS.map(([k]) => k)
  assert.ok(keys.includes('image'))
  assert.ok(keys.includes('clock'))
  assert.ok(keys.includes('filter'))

  const cfg = defaultScreenConfig()
  assert.equal(cfg.carouselSeconds, 0)
  assert.equal(cfg.refreshSeconds, 0)
  assert.equal(cfg.enableLinkage, true)

  const legacy = normalizeScreenConfig({ width: 1920, height: 1080, theme: 'ocean' })
  assert.equal(legacy.carouselSeconds, 0)
  assert.equal(legacy.refreshSeconds, 0)
  assert.equal(legacy.enableLinkage, true)

  const img = createScreenItem('image', cfg)
  assert.equal(img.fit, 'contain')
  assert.equal(img.src, '')

  const clk = createScreenItem('clock', cfg)
  assert.equal(clk.format, 'YYYY-MM-DD HH:mm:ss')
  assert.equal(clk.showWeekday, false)

  const flt = createScreenItem('filter', cfg)
  assert.equal(flt.widget.kind, 'select')
  assert.deepEqual(flt.widget.targetChartIds, [])
})

test('formatClockTime formats all presets and optional weekday', () => {
  const d = new Date(2026, 11, 4, 15, 6, 9) // Friday
  assert.equal(formatClockTime(d, 'YYYY-MM-DD HH:mm:ss', false), '2026-12-04 15:06:09')
  assert.equal(formatClockTime(d, 'HH:mm:ss', false), '15:06:09')
  assert.equal(formatClockTime(d, 'YYYY-MM-DD', false), '2026-12-04')
  assert.equal(formatClockTime(d, 'YYYY年MM月DD日 HH:mm:ss', true), '2026年12月04日 15:06:09 周五')
  assert.equal(formatClockTime('bad-date'), '')
})

test('nextCarouselPageId cycles round-robin across pages', () => {
  const pages = [{ id: 'p1' }, { id: 'p2' }, { id: 'p3' }]
  assert.equal(nextCarouselPageId(pages, 'p1'), 'p2')
  assert.equal(nextCarouselPageId(pages, 'p2'), 'p3')
  assert.equal(nextCarouselPageId(pages, 'p3'), 'p1')
  assert.equal(nextCarouselPageId(pages, 'missing'), 'p1')
  assert.equal(nextCarouselPageId([{ id: 'only' }], 'only'), 'only')
})
