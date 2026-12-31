import test from 'node:test'
import assert from 'node:assert/strict'
import {
  buildChartModel,
  formatStepDuration,
  normalizeRichBlock,
  parseRichFence,
  splitAnswerSegments,
  stripAnswerUi,
} from '../src/agent/agent-rich.js'

test('parses JSONL answer-ui blocks and drops invalid ones', () => {
  const body = [
    '{"type":"stats","items":[{"label":"运行总数","value":"128","unit":"次","delta":"较上周 +12.3%","tone":"up"}]}',
    'not json',
    '{"type":"unknown","foo":1}',
    '{"type":"choices","caption":"下一步你可以","items":["查看失败任务详情","重新运行失败任务"]}',
  ].join('\n')
  const blocks = parseRichFence(body)
  assert.equal(blocks.length, 2)
  assert.equal(blocks[0].type, 'stats')
  assert.equal(blocks[0].items[0].value, '128')
  assert.equal(blocks[0].items[0].tone, 'up')
  assert.equal(blocks[1].type, 'choices')
  assert.equal(blocks[1].items[0].send, '查看失败任务详情')
  assert.equal(blocks[1].caption, '下一步你可以')
})

test('supports array payload and caps oversized stats/choices', () => {
  const blocks = parseRichFence(JSON.stringify([
    {
      type: 'stats',
      items: [
        { label: 'A', value: 1 }, { label: 'B', value: 2 }, { label: 'C', value: 3 },
        { label: 'D', value: 4 }, { label: 'E', value: 5 },
      ],
    },
    {
      type: 'choices',
      items: ['一', '二', '三', '四', '五'],
    },
  ]))
  assert.equal(blocks.length, 2)
  assert.equal(blocks[0].items.length, 4)
  assert.equal(blocks[1].items.length, 4)
})

test('normalizes table columns alignment and cell tones', () => {
  const block = normalizeRichBlock({
    type: 'table',
    title: '运行异常任务',
    note: '共 2 个',
    columns: ['任务名称', { label: '失败次数', align: 'center' }, '最近运行'],
    rows: [
      [{ text: '订单汇总同步', tone: 'danger' }, '3 次', '12-30 14:20'],
      ['', '', ''],
    ],
  })
  assert.equal(block.columns.length, 3)
  assert.deepEqual(block.columns.map(col => col.align), ['left', 'center', 'right'])
  assert.equal(block.rows.length, 1)
  assert.equal(block.rows[0][0].tone, 'danger')
  assert.equal(block.rows[0][1].text, '3 次')
})

test('rejects chart blocks without finite values', () => {
  assert.equal(normalizeRichBlock({ type: 'chart', data: [{ label: 'a', value: 'x' }] }), null)
  assert.equal(normalizeRichBlock({ type: 'chart', data: [] }), null)
  assert.equal(normalizeRichBlock({ type: 'table', columns: ['a'], rows: [] }), null)
})

test('splits markdown and answer-ui fences without leaking raw json', () => {
  const content = [
    '近 7 天共运行 **128 次**。',
    '',
    '```answer-ui',
    '{"type":"stats","items":[{"label":"运行总数","value":"128","unit":"次"}]}',
    '```',
    '',
    '```js',
    'const a = 1',
    '```',
    '',
    '继续 ```answer-ui 未闭合',
  ].join('\n')
  const segments = splitAnswerSegments(content)
  assert.equal(segments.length, 3)
  assert.equal(segments[0].kind, 'markdown')
  assert.match(segments[0].content, /128 次/)
  assert.equal(segments[1].kind, 'rich')
  assert.equal(segments[1].blocks[0].type, 'stats')
  assert.equal(segments[2].kind, 'markdown')
  assert.match(segments[2].content, /```js/)
  assert.ok(!segments[2].content.includes('"type":"stats"'))
})

test('drops an unclosed answer-ui fence while streaming', () => {
  const content = '正在整理结果\n\n```answer-ui\n{"type":"stats","items":[{"label":"A","value":"1"}]}'
  const segments = splitAnswerSegments(content, true)
  assert.equal(segments.length, 1)
  assert.equal(segments[0].kind, 'markdown')
  assert.equal(segments[0].content, '正在整理结果')
  assert.ok(!segments[0].content.includes('answer-ui'))
})

test('stripAnswerUi removes only rich fences', () => {
  const content = [
    '结论如下。',
    '',
    '```answer-ui',
    '{"type":"choices","items":["继续"]}',
    '```',
    '',
    '```json',
    '{"a":1}',
    '```',
  ].join('\n')
  const text = stripAnswerUi(content)
  assert.ok(!text.includes('answer-ui'))
  assert.ok(!text.includes('"type":"choices"'))
  assert.ok(text.includes('```json'))
  assert.ok(text.startsWith('结论如下。'))
})

test('builds line chart geometry with nice ticks and point positions', () => {
  const model = buildChartModel({
    type: 'chart',
    variant: 'line',
    data: [
      { label: '12-25', value: 14 },
      { label: '12-26', value: 17 },
      { label: '12-27', value: 15 },
      { label: '12-28', value: 24 },
      { label: '12-29', value: 21 },
      { label: '12-30', value: 20 },
      { label: '12-31', value: 17 },
    ],
  })
  assert.deepEqual(model.ticks.map(tick => tick.label), ['0', '10', '20', '30'])
  assert.equal(model.points.length, 7)
  assert.equal(model.points[0].x, 30)
  assert.equal(model.points[6].x, 360)
  const peak = model.points[3]
  assert.ok(peak.y < model.points[0].y)
  assert.equal(peak.display, '24')
  assert.equal(model.xLabels.length, 7)
  assert.equal(model.showValues, true)
  assert.equal(model.linePoints.split(' ').length, 7)
})

test('builds bar chart geometry and keeps zero baseline', () => {
  const model = buildChartModel({
    type: 'chart',
    variant: 'bar',
    data: [{ label: 'A', value: 5 }, { label: 'B', value: 10 }],
  })
  assert.equal(model.variant, 'bar')
  assert.equal(model.points.length, 2)
  assert.ok(model.barWidth > 0)
  assert.ok(model.points[1].height > model.points[0].height)
  assert.equal(model.points[1].y, model.plot.top)
})

test('supports negative values in chart scale', () => {
  const model = buildChartModel({
    type: 'chart',
    data: [{ label: 'A', value: -4 }, { label: 'B', value: 6 }],
  })
  assert.ok(model.ticks[0].value < 0)
  assert.ok(model.ticks[model.ticks.length - 1].value >= 6)
})

test('formats step duration in ms and seconds', () => {
  assert.equal(formatStepDuration(45), '45 毫秒')
  assert.equal(formatStepDuration(1200), '1.2 秒')
  assert.equal(formatStepDuration(0), '0 毫秒')
  assert.equal(formatStepDuration(null), '')
})
