import test from 'node:test'
import assert from 'node:assert/strict'
import { BI_THEMES } from '../src/bi/bi-theme.js'
import { buildBackgroundStyle, validateImageSource, dataUrlBytes, MAX_IMAGE_BYTES } from '../src/bi/bi-background.js'

const tiny = 'data:image/png;base64,iVBORw0KGgo='

test('validateImageSource accepts http(s) and small png/jpg/webp data URLs only', () => {
  assert.equal(validateImageSource('https://example.com/a.png').ok, true)
  assert.equal(validateImageSource(tiny).ok, true)
  assert.equal(validateImageSource('javascript:alert(1)').ok, false)
  assert.equal(validateImageSource('data:image/svg+xml;base64,AAAA').ok, false)
  assert.equal(validateImageSource('ftp://x/y.png').ok, false)
  assert.equal(validateImageSource('').ok, false)
  assert.equal(validateImageSource('https://x.com/a"onerror=1').ok, false)
  const big = `data:image/png;base64,${'A'.repeat(Math.ceil((MAX_IMAGE_BYTES * 4) / 3) + 8)}`
  assert.ok(dataUrlBytes(big) > MAX_IMAGE_BYTES)
  assert.equal(validateImageSource(big).ok, false)
})

test('buildBackgroundStyle follows theme, supports modes and ignores unsafe input', () => {
  const t = BI_THEMES['deep-space']
  const themed = buildBackgroundStyle({ mode: 'theme' }, t)
  assert.ok(themed.backgroundImage.includes('linear-gradient(160deg'))
  assert.ok(themed.backgroundImage.includes('40px 40px') === false)
  assert.ok(themed.backgroundSize.includes('40px 40px'))

  const solid = buildBackgroundStyle({ mode: 'solid', color: '#112233', pattern: 'none' }, t)
  assert.equal(solid.backgroundColor, '#112233')
  assert.equal(solid.backgroundImage, undefined)

  const bad = buildBackgroundStyle({ mode: 'solid', color: 'red;background:url(x)', pattern: 'none' }, BI_THEMES['business-white'])
  assert.equal(bad.backgroundColor, '#f3f6fb')

  const linear = buildBackgroundStyle({ mode: 'linear', color: '#000000', color2: '#ffffff', angle: 90, pattern: 'none' }, t)
  assert.ok(linear.backgroundImage.startsWith('linear-gradient(90deg, #000000, #ffffff'))

  const img = buildBackgroundStyle({ mode: 'image', image: 'https://example.com/bg.jpg', pattern: 'none' }, t)
  assert.ok(img.backgroundImage.includes('url("https://example.com/bg.jpg")'))
  const badImg = buildBackgroundStyle({ mode: 'image', image: 'javascript:1', pattern: 'none' }, t)
  assert.ok(!String(badImg.backgroundImage || '').includes('javascript'))

  assert.ok(buildBackgroundStyle(null, BI_THEMES['business-white']).backgroundColor)
})
