import { test } from 'node:test'
import assert from 'node:assert/strict'
import { buildServiceMarkdown, createServiceDocument } from './service-documentation.js'

test('documents published interface examples, limits and parameters', () => {
  const doc = buildServiceMarkdown('客户空间', [{ name: '订单', description: '查询订单', method: 'POST', path: 'orders', version: 2, parameters: [{ name: 'cert_no', type: 'STRING', required: true }], maxPageSize: 10, outputFields: ['order_id'], limitPerMinute: 60 }])
  for (const value of ['/api/data-service/orders', 'v2', 'cert_no', 'order_id', '60 次/分钟', 'Bearer <访问密钥>', '"size":10', 'INVALID_PARAMETERS']) assert.ok(doc.includes(value), value)
  for (const value of ['### 响应参数', '| data | Array<Object>', '| page.total | INTEGER / null', '| data[].order_id | 以实际值为准']) assert.ok(doc.includes(value), value)
})

test('documents GET query parameters and disabled empty spaces', () => {
  const doc = buildServiceMarkdown('测试', [{ name: '查询', method: 'GET', path: 'query', version: 1, parameters: [{ name: 'amount', type: 'DECIMAL', required: false }], maxPageSize: 100 }])
  assert.match(doc, /--data-urlencode 'amount=1\.5'/)
  assert.match(buildServiceMarkdown('空', [], false), /当前已停用/)
  assert.match(buildServiceMarkdown('空', []), /没有已授权且已发布/)
})

test('exports markdown, standalone HTML and a valid DOCX package', async () => {
  const markdown = buildServiceMarkdown('客户', [{ name: '订单', method: 'POST', path: 'orders', version: 1, parameters: [], maxPageSize: 20 }])
  assert.equal(await (await createServiceDocument(markdown, 'md')).text(), markdown)
  const html = await (await createServiceDocument(markdown, 'html')).text()
  assert.match(html, /<table>/)
  assert.match(html, /\/api\/data-service\/orders/)
  assert.match(html, /响应参数/)
  assert.match(html, /&lt;访问密钥&gt;/)
  const docx = new Uint8Array(await (await createServiceDocument(markdown, 'docx')).arrayBuffer())
  assert.equal(String.fromCharCode(...docx.slice(0, 2)), 'PK')
  const { unzipSync, strFromU8 } = await import('fflate')
  const xml = strFromU8(unzipSync(docx)['word/document.xml'])
  assert.match(xml, /订单/)
  assert.match(xml, /响应参数/)
  assert.match(xml, /\/api\/data-service\/orders/)
  assert.match(xml, /<w:tbl>/)
})
