export const IMAGE_EXTENSIONS = new Set(['png', 'jpg', 'jpeg', 'webp'])
export const SPREADSHEET_EXTENSIONS = new Set(['xlsx', 'xls', 'csv'])
export const MAX_FILE_BYTES = 20 * 1024 * 1024
export const MAX_IMAGE_BYTES = 10 * 1024 * 1024
export const MAX_IMAGES_PER_MESSAGE = 4

export function fileExtension(name) {
  const text = String(name || '').trim()
  const clean = text.split(/[?#]/)[0]
  const dot = clean.lastIndexOf('.')
  if (dot < 0 || dot === clean.length - 1) return ''
  return clean.slice(dot + 1).toLowerCase()
}

export function isImageFileName(name) {
  return IMAGE_EXTENSIONS.has(fileExtension(name))
}

export function isSpreadsheetFileName(name) {
  return SPREADSHEET_EXTENSIONS.has(fileExtension(name))
}

export function fileKind(file) {
  if (!file) return ''
  if (isImageFileName(file.name)) return 'image'
  if (isSpreadsheetFileName(file.name)) return 'file'
  const type = String(file.type || '').toLowerCase()
  if (type === 'image/png' || type === 'image/jpeg' || type === 'image/webp') return 'image'
  return ''
}

export function validateAttachmentFile(file, options = {}) {
  const visionEnabled = options.visionEnabled !== false
  const imageCount = Number(options.imageCount) || 0
  if (!file) return { ok: false, kind: '', error: '请选择文件' }
  const kind = fileKind(file)
  if (kind === 'image') {
    if (!visionEnabled) {
      return {
        ok: false,
        kind,
        error: '尚未配置多模态模型，请前往「智能问数 → 模型管理」添加并启用 VISION 多模态模型',
      }
    }
    if (Number(file.size) > MAX_IMAGE_BYTES) {
      return { ok: false, kind, error: '图片大小不能超过 10MB' }
    }
    if (imageCount >= MAX_IMAGES_PER_MESSAGE) {
      return { ok: false, kind, error: `每条消息最多支持 ${MAX_IMAGES_PER_MESSAGE} 张图片` }
    }
    return { ok: true, kind }
  }
  if (kind === 'file') {
    if (Number(file.size) > MAX_FILE_BYTES) {
      return { ok: false, kind, error: '文件大小不能超过 20MB' }
    }
    return { ok: true, kind }
  }
  return { ok: false, kind: '', error: '仅支持上传 .xlsx、.xls、.csv 或 .png、.jpg、.jpeg、.webp 文件' }
}

export function attachmentKind(att) {
  if (!att) return 'file'
  if (att.kind === 'image') return 'image'
  const type = String(att.contentType || '').toLowerCase()
  if (type.startsWith('image/')) return 'image'
  if (att.parsedMeta && typeof att.parsedMeta === 'object' && att.parsedMeta.kind === 'image') return 'image'
  if (isImageFileName(att.fileName)) return 'image'
  return 'file'
}

export function isImageAttachment(att) {
  return attachmentKind(att) === 'image'
}

export function countImageAttachments(attachments) {
  return Array.isArray(attachments) ? attachments.filter(isImageAttachment).length : 0
}

export function canSendComposer(draft, attachments) {
  const hasText = String(draft || '').trim().length > 0
  if (hasText) return true
  return countImageAttachments(attachments) > 0
}

function pad2(value) {
  return String(value).padStart(2, '0')
}

export function screenshotFileName(date = new Date()) {
  const d = date instanceof Date && !Number.isNaN(date.getTime()) ? date : new Date()
  return `屏幕截图_${d.getFullYear()}${pad2(d.getMonth() + 1)}${pad2(d.getDate())}_${pad2(d.getHours())}${pad2(d.getMinutes())}${pad2(d.getSeconds())}.png`
}

export function describeImageDimensions(att) {
  const width = Number(att?.width ?? att?.parsedMeta?.width)
  const height = Number(att?.height ?? att?.parsedMeta?.height)
  if (Number.isFinite(width) && width > 0 && Number.isFinite(height) && height > 0) {
    return `${width} × ${height}`
  }
  return ''
}
