import test from 'node:test'
import assert from 'node:assert/strict'
import { defaultScreenConfig, normalizeScreenConfig } from '../src/bi/bi-screen-model.js'

test('new screens default to the deep-space theme with corner frames', () => {
  const config = defaultScreenConfig()
  assert.equal(config.themeId, 'deep-space')
  assert.equal(config.frameId, 'corner')
  assert.deepEqual(config.background, { mode: 'theme' })
})

test('legacy screen configs are upgraded in place and stay frameless', () => {
  const legacy = { width: 1920, height: 1080, theme: 'graphite' }
  normalizeScreenConfig(legacy)
  assert.equal(legacy.themeId, 'graphite-gold')
  assert.equal(legacy.frameId, 'none')
  assert.deepEqual(legacy.background, { mode: 'theme' })

  const unknown = normalizeScreenConfig({ theme: 'weird' })
  assert.equal(unknown.themeId, 'business-white')

  const modern = normalizeScreenConfig({ themeId: 'tech-cyan', frameId: 'glow', background: { mode: 'solid', color: '#000000' } })
  assert.equal(modern.themeId, 'tech-cyan')
  assert.equal(modern.frameId, 'glow')
  assert.equal(modern.background.mode, 'solid')
  assert.equal(normalizeScreenConfig(null), null)
})
