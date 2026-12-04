import test from 'node:test'
import assert from 'node:assert/strict'
import {
  DECORATION_TYPES,
  FONT_FAMILIES,
  buildShowcasePageItems,
  buildTextStyle,
  defaultDecorationProps,
  isDecorationType,
} from '../src/bi/bi-decoration-model.js'
import { BASIC_COMPONENTS, DECORATION_COMPONENTS, createScreenItem } from '../src/bi/bi-screen-model.js'

test('DECORATION_TYPES defines all 5 decoration types and 21 variants', () => {
  const expectedCounts = {
    header: 6,
    'section-title': 5,
    'screen-border': 4,
    'kpi-badge': 3,
    ring: 3,
  }
  assert.deepEqual(Object.keys(DECORATION_TYPES), Object.keys(expectedCounts))
  let total = 0
  for (const [type, count] of Object.entries(expectedCounts)) {
    assert.equal(isDecorationType(type), true)
    assert.equal(DECORATION_TYPES[type].variants.length, count, `${type} variant count`)
    total += count
  }
  assert.equal(total, 21)
  assert.equal(isDecorationType('chart'), false)
  assert.ok(FONT_FAMILIES.length >= 4)
  assert.equal(BASIC_COMPONENTS.length, 7)
  assert.equal(DECORATION_COMPONENTS.length, 5)
})

test('createScreenItem sets valid geometry and defaults for decorations and text', () => {
  const cfg = { width: 1920, height: 1080 }
  const header = createScreenItem('header', cfg)
  assert.equal(header.width, 1920)
  assert.equal(header.height, 96)
  assert.equal(header.variant, 'bevel-glow')

  const border = createScreenItem('screen-border', cfg)
  assert.equal(border.x, 0)
  assert.equal(border.y, 0)
  assert.equal(border.width, 1920)
  assert.equal(border.height, 1080)
  assert.equal(border.variant, 'full-frame')

  const ring = createScreenItem('ring', cfg)
  assert.equal(ring.width, 380)
  assert.equal(ring.height, 380)
  assert.equal(ring.x, (1920 - 380) / 2)

  const badge = createScreenItem('kpi-badge', cfg)
  assert.equal(badge.variant, 'hex')
  assert.ok(badge.value)

  const title = createScreenItem('section-title', cfg)
  assert.equal(title.variant, 'slash-line')

  const text = createScreenItem('text', cfg)
  assert.equal(text.fontWeight, 600)
  assert.equal(text.textAlign, 'left')
  assert.equal(text.textGlow, false)
  assert.deepEqual(defaultDecorationProps('unknown'), {})
})

test('buildTextStyle formats typography options and glow correctly', () => {
  const plain = buildTextStyle({ fontSize: 28, fontWeight: 700, letterSpacing: 4, textAlign: 'center', color: '#ffffff', textGlow: false })
  assert.equal(plain.fontSize, '28px')
  assert.equal(plain.fontWeight, 700)
  assert.equal(plain.letterSpacing, '4px')
  assert.equal(plain.textAlign, 'center')
  assert.equal(plain.color, '#ffffff')
  assert.equal(plain.textShadow, undefined)

  const glowing = buildTextStyle({ textGlow: true, accent: '#27e0c6' })
  assert.ok(glowing.textShadow.includes('#27e0c6'))
})

test('buildShowcasePageItems generates bounded items with unique IDs across canvas sizes', () => {
  for (const cfg of [{ width: 1920, height: 1080 }, { width: 1280, height: 720 }]) {
    const items = buildShowcasePageItems(cfg)
    assert.ok(items.length >= 12)
    const ids = new Set(items.map(i => i.id))
    assert.equal(ids.size, items.length)
    assert.ok(items.some(i => i.type === 'screen-border'))
    assert.ok(items.some(i => i.type === 'header'))
    assert.ok(items.some(i => i.type === 'ring'))
    assert.equal(items.filter(i => i.type === 'kpi-badge').length, 4)
    for (const it of items) {
      assert.ok(it.x >= 0 && it.y >= 0, `${it.name} non-negative`)
      assert.ok(it.width >= 1 && it.height >= 1, `${it.name} positive size`)
      assert.ok(it.x + it.width <= cfg.width, `${it.name} fits width`)
      assert.ok(it.y + it.height <= cfg.height, `${it.name} fits height`)
    }
  }
})
