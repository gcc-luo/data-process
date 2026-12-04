/** Canvas background helpers and image-source validation (original implementation). */

export const MAX_IMAGE_BYTES = 2 * 1024 * 1024
const DATA_URL = /^data:image\/(png|jpe?g|webp);base64,([A-Za-z0-9+/=]+)$/i

export const BACKGROUND_PRESETS = Object.freeze([
  { id: 'theme', label: '跟随主题' },
  { id: 'solid', label: '纯色' },
  { id: 'linear', label: '线性渐变' },
  { id: 'radial', label: '径向渐变' },
  { id: 'image', label: '背景图' },
])

export const PATTERNS = Object.freeze([
  { id: 'none', label: '无' },
  { id: 'grid', label: '网格' },
  { id: 'dots', label: '点阵' },
])

export function dataUrlBytes(src) {
  const match = DATA_URL.exec(src || '')
  if (!match) return 0
  const b64 = match[2]
  const padding = b64.endsWith('==') ? 2 : b64.endsWith('=') ? 1 : 0
  return Math.floor((b64.length * 3) / 4) - padding
}

/** Returns { ok, error } for image sources used by backgrounds and image widgets. */
export function validateImageSource(src) {
  if (typeof src !== 'string' || !src.trim()) return { ok: false, error: '图片地址为空' }
  const value = src.trim()
  if (value.startsWith('data:')) {
    if (!DATA_URL.test(value)) return { ok: false, error: '仅支持 png/jpg/webp 图片' }
    if (dataUrlBytes(value) > MAX_IMAGE_BYTES) return { ok: false, error: '图片不能超过 2 MB' }
    return { ok: true }
  }
  if (/^https?:\/\/[^\s"'()<>]+$/i.test(value)) return { ok: true }
  return { ok: false, error: '图片仅支持 http/https 地址或本地上传' }
}

const COLOR = /^(#[0-9a-f]{3,8}|rgba?\([\d\s.,%]+\))$/i

function safeColor(value, fallback) {
  return typeof value === 'string' && COLOR.test(value.trim()) ? value.trim() : fallback
}

function patternLayer(pattern, color) {
  if (pattern === 'grid') {
    return {
      image: `linear-gradient(${color} 1px, transparent 1px), linear-gradient(90deg, ${color} 1px, transparent 1px)`,
      size: '40px 40px',
    }
  }
  if (pattern === 'dots') return { image: `radial-gradient(${color} 1.2px, transparent 1.4px)`, size: '24px 24px' }
  return null
}

/**
 * Builds inline CSS for a canvas. `bg` is { mode, color, color2, angle, image, pattern }.
 * Falls back to the theme background when mode is `theme` or the config is invalid.
 */
export function buildBackgroundStyle(bg, theme) {
  const cfg = bg && typeof bg === 'object' ? bg : {}
  const themeBg = theme?.canvasBackground || '#f3f6fb'
  const patternName = cfg.pattern || theme?.canvasPattern || 'none'
  const tint = theme?.chartDark ? 'rgba(255, 255, 255, 0.05)' : 'rgba(15, 23, 42, 0.05)'
  const layers = []
  const sizes = []
  const pat = patternLayer(patternName, tint)
  if (pat) { layers.push(pat.image); sizes.push(pat.size) }

  let base = themeBg
  let imageUrl = null
  switch (cfg.mode) {
    case 'solid': base = safeColor(cfg.color, themeBg); break
    case 'linear': {
      const angle = Number.isFinite(Number(cfg.angle)) ? Number(cfg.angle) : 160
      base = `linear-gradient(${angle}deg, ${safeColor(cfg.color, '#0b1f3f')}, ${safeColor(cfg.color2, '#143a6e')})`
      break
    }
    case 'radial':
      base = `radial-gradient(circle at 50% 30%, ${safeColor(cfg.color2, '#1a4a85')}, ${safeColor(cfg.color, '#071428')})`
      break
    case 'image':
      if (validateImageSource(cfg.image).ok) imageUrl = cfg.image.trim()
      break
    default: break
  }

  const out = {}
  if (imageUrl) {
    layers.push(`url("${imageUrl.replace(/"/g, '%22')}")`)
    sizes.push('cover')
    out.backgroundColor = themeBg.startsWith('linear') || themeBg.startsWith('radial') ? '#000' : themeBg
  } else if (base.includes('gradient')) {
    layers.push(base)
    sizes.push('auto')
  } else {
    out.backgroundColor = base
  }
  if (layers.length) {
    out.backgroundImage = layers.join(', ')
    out.backgroundSize = sizes.join(', ')
    out.backgroundPosition = 'center'
  }
  return out
}
