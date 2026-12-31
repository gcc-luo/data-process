import test from 'node:test'
import assert from 'node:assert/strict'
import { renderSafeMarkdown } from '../src/agent/agent-markdown.js'

test('renders GFM table with alignment, code and bold', () => {
  const md = '| ID | 名称 | 数量 |\n|---|:--:|--:|\n| 1 | `a|b` | **3** |\n| 2 | x | 4 |'
  const html = renderSafeMarkdown(md)
  assert.match(html, /<div class="md-table-wrap"><table class="md-table"><thead><tr><th>ID<\/th><th style="text-align:center">名称<\/th><th style="text-align:right">数量<\/th>/)
  assert.match(html, /<tbody><tr><td>1<\/td><td style="text-align:center"><code class="md-inline-code">a\|b<\/code><\/td><td style="text-align:right"><strong>3<\/strong><\/td><\/tr>/)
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