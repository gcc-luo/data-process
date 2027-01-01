import test from 'node:test'
import assert from 'node:assert/strict'
import {
  attachmentKind,
  canSendComposer,
  countImageAttachments,
  describeImageDimensions,
  fileKind,
  screenshotFileName,
  validateAttachmentFile,
} from '../src/agent/agent-vision.js'

const img = (name = 'a.png', size = 1000, type = 'image/png') => ({ name, size, type })
const xlsx = (size = 1000) => ({ name: 'data.xlsx', size, type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })

test('classifies images and spreadsheets by extension', () => {
  assert.equal(fileKind(img('shot.PNG')), 'image')
  assert.equal(fileKind(img('photo.jpeg')), 'image')
  assert.equal(fileKind(img('capture.webp')), 'image')
  assert.equal(fileKind(xlsx()), 'file')
  assert.equal(fileKind({ name: 'a.csv' }), 'file')
  assert.equal(fileKind({ name: 'a.txt' }), '')
})

test('accepts supported images when vision is available and within limits', () => {
  assert.deepEqual(validateAttachmentFile(img('a.jpg'), { visionEnabled: true, imageCount: 0 }), { ok: true, kind: 'image' })
  assert.deepEqual(validateAttachmentFile(img('a.webp', 9 * 1024 * 1024), { visionEnabled: true, imageCount: 3 }), { ok: true, kind: 'image' })
})

test('rejects images when no vision model is configured', () => {
  const res = validateAttachmentFile(img('a.png'), { visionEnabled: false })
  assert.equal(res.ok, false)
  assert.equal(res.kind, 'image')
  assert.match(res.error, /多模态模型/)
  assert.match(res.error, /模型管理/)
})

test('rejects oversized images and too many images per message', () => {
  const big = validateAttachmentFile(img('big.png', 10 * 1024 * 1024 + 1), { visionEnabled: true })
  assert.equal(big.ok, false)
  assert.match(big.error, /10MB/)
  const tooMany = validateAttachmentFile(img('fifth.png'), { visionEnabled: true, imageCount: 4 })
  assert.equal(tooMany.ok, false)
  assert.match(tooMany.error, /4 张图片/)
})

test('spreadsheets remain allowed without vision but still enforce 20MB', () => {
  assert.deepEqual(validateAttachmentFile(xlsx(), { visionEnabled: false }), { ok: true, kind: 'file' })
  const oversized = validateAttachmentFile(xlsx(20 * 1024 * 1024 + 1), { visionEnabled: false })
  assert.equal(oversized.ok, false)
  assert.match(oversized.error, /20MB/)
})

test('rejects unsupported extensions with a clear hint', () => {
  const res = validateAttachmentFile({ name: 'a.svg', size: 10, type: 'image/svg+xml' })
  assert.equal(res.ok, false)
  assert.match(res.error, /png、\.jpg/)
})

test('allows image-only messages but still requires text for spreadsheet-only messages', () => {
  assert.equal(canSendComposer('', [{ id: 1, kind: 'image' }]), true)
  assert.equal(canSendComposer('   ', [{ id: 1, kind: 'image' }]), true)
  assert.equal(canSendComposer('', [{ id: 2, kind: 'file', fileName: 'a.xlsx' }]), false)
  assert.equal(canSendComposer('分析数据', [{ id: 2, kind: 'file' }]), true)
  assert.equal(canSendComposer('', []), false)
})

test('detects attachment kind for history items', () => {
  assert.equal(attachmentKind({ contentType: 'image/webp' }), 'image')
  assert.equal(attachmentKind({ parsedMeta: { kind: 'image' } }), 'image')
  assert.equal(attachmentKind({ fileName: 'shot.png' }), 'image')
  assert.equal(attachmentKind({ fileName: 'report.xlsx' }), 'file')
  assert.equal(countImageAttachments([{ kind: 'image' }, { kind: 'file' }, { fileName: 'b.jpg' }]), 2)
})

test('formats screenshot file names and image dimensions', () => {
  const date = new Date(2027, 0, 1, 9, 5, 8)
  assert.equal(screenshotFileName(date), '屏幕截图_20270101_090508.png')
  assert.equal(describeImageDimensions({ width: 1920, height: 1080 }), '1920 × 1080')
  assert.equal(describeImageDimensions({ parsedMeta: { width: 800, height: 600 } }), '800 × 600')
  assert.equal(describeImageDimensions({}), '')
})
