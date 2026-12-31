import test from 'node:test'
import assert from 'node:assert/strict'
import { renderSafeMarkdown } from '../src/agent/agent-markdown.js'

test('renders GFM table with alignment, code and bold', () => {
  const md = '| ID | 名称 | 数量 |\n|---|:--:|--:|\n| 1 | `a|b` | **3** |\n| 2 | x | 4 |'
  const html = renderSafeMarkdown(md)
  assert.match(html, /<div class="md-table-wrap"><table class="md-table"><thead><tr><th class="is-num">ID<\/th><th style="text-align:center">名称<\/th><th class="is-num" style="text-align:right">数量<\/th>/)
  assert.match(html, /<tbody><tr><td class="is-num">1<\/td><td style="text-align:center"><code class="md-inline-code">a\|b<\/code><\/td><td class="is-num" style="text-align:right"><strong>3<\/strong><\/td><\/tr>/)
  assert.equal((html.match(/<tr>/g) || []).length, 3)
  assert.ok(!html.includes('| ID'))
})

test('escapes script and event handler input', () => {
  const html = renderSafeMarkdown('<script>alert(1)</script> <img src=x onerror=alert(1)>\n\n| <b>h</b> |\n|---|\n| <img onerror=x> |')
  assert.ok(!html.includes('<script'))
  assert.ok(!html.includes('<img'))
  assert.ok(!html.includes('<b>'))
  assert.match(html, /&lt;script&gt;/)
})

test('pipes inside fenced code are not tables', () => {
  const html = renderSafeMarkdown('```\n| a | b |\n|---|---|\n| 1 | 2 |\n```')
  assert.ok(!html.includes('<table'))
  assert.match(html, /<pre class="md-code-block"><code>\| a \| b \|/)
})

test('unclosed fence does not hang and is escaped', () => {
  const input = '```js\n' + 'x'.repeat(200000) + '| a |'
  const start = Date.now()
  const html = renderSafeMarkdown(input)
  assert.ok(Date.now() - start < 1000)
  assert.ok(html.includes('```js'))
})

test('strips NUL bytes and does not leak placeholders', () => {
  const html = renderSafeMarkdown('a\u0000b `c`\u0000')
  assert.ok(!html.includes('\u0000'))
  assert.match(html, /ab <code class="md-inline-code">c<\/code>/)
})

test('plain pipes without separator row stay as paragraph', () => {
  const html = renderSafeMarkdown('a | b\nc | d')
  assert.ok(!html.includes('<table'))
})
test('renders headings, ordered and nested lists, task lists and hr', () => {
  const md = [
    '## 排查步骤',
    '',
    '1. 检查数据源连接',
    '2. 查看任务日志',
    '   - 定位失败节点',
    '   - 核对字段映射',
    '3. 重新运行',
    '',
    '- [x] 已完成项',
    '- [ ] 待办项',
    '',
    '---',
  ].join('\n')
  const html = renderSafeMarkdown(md)
  assert.match(html, /<h4 class="md-heading">排查步骤<\/h4>/)
  assert.match(html, /<ol class="md-list md-ol"><li class="md-li">检查数据源连接<\/li>/)
  assert.match(html, /<li class="md-li">查看任务日志<ul class="md-list md-ul md-list-nested"><li class="md-li">定位失败节点<\/li>/)
  assert.match(html, /<li class="md-li md-task"><span class="md-check is-on" aria-hidden="true"><\/span>已完成项<\/li>/)
  assert.match(html, /<li class="md-li md-task"><span class="md-check" aria-hidden="true"><\/span>待办项<\/li>/)
  assert.match(html, /<hr class="md-hr">/)
})

test('preserves ordered list start number and nested numbering', () => {
  const html = renderSafeMarkdown('3. 第三步\n4. 第四步\n   1. 子项')
  assert.match(html, /<ol class="md-list md-ol" start="3" style="counter-reset: md-ol 2">/)
  assert.match(html, /<ol class="md-list md-ol md-list-nested"><li class="md-li">子项<\/li><\/ol>/)
})

test('numeric columns are right aligned except dates and mixed columns', () => {
  const md = '| 日期 | 任务 | 耗时 | 成功率 |\n|---|---|---|---|\n| 2026-12-30 | 订单同步 | 1.4 秒 | 96.9% |\n| 2026-12-31 | 客户同步 | 12 秒 | 100% |'
  const html = renderSafeMarkdown(md)
  assert.match(html, /<th>日期<\/th>/)
  assert.match(html, /<th>任务<\/th>/)
  assert.match(html, /<th class="is-num">耗时<\/th>/)
  assert.match(html, /<th class="is-num">成功率<\/th>/)
  assert.match(html, /<td>2026-12-30<\/td>/)
  assert.match(html, /<td class="is-num">96.9%<\/td>/)
})

test('multi-line blockquote and code block copy bar', () => {
  const html = renderSafeMarkdown('> 提示一\n> 提示二\n\n```sql\nselect 1\n```')
  assert.match(html, /<blockquote class="md-quote"><p class="md-quote-p">提示一<\/p><p class="md-quote-p">提示二<\/p><\/blockquote>/)
  assert.match(html, /<div class="md-code-wrap"><div class="md-code-bar"><span class="md-code-lang">sql<\/span><button type="button" class="md-code-copy">复制<\/button><\/div><pre class="md-code-block"><code>select 1<\/code><\/pre><\/div>/)
})

test('strikethrough and multi-line paragraphs', () => {
  const html = renderSafeMarkdown('第一行\n第二行 **重点** ~~废弃~~')
  assert.match(html, /<p class="md-p">第一行<br>第二行 <strong>重点<\/strong> <del>废弃<\/del><\/p>/)
})
