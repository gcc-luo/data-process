import test from 'node:test'
import assert from 'node:assert/strict'
import {
  BUILTIN_TEMPLATES,
  TEMPLATE_VERSION,
  bindTemplateDataset,
  exportTemplate,
  instantiateScreenFromTemplate,
  parseTemplateJson,
} from '../src/bi/bi-template.js'

test('BUILTIN_TEMPLATES provides 5 dashboard and 5 screen original presets', () => {
  const dashboards = BUILTIN_TEMPLATES.filter(t => t.kind === 'dashboard')
  const screens = BUILTIN_TEMPLATES.filter(t => t.kind === 'screen')
  assert.equal(dashboards.length, 5)
  assert.equal(screens.length, 5)

  const ids = new Set(BUILTIN_TEMPLATES.map(t => t.id))
  assert.equal(ids.size, 10)

  for (const d of dashboards) {
    assert.equal(d.version, TEMPLATE_VERSION)
    assert.ok(Array.isArray(d.layout) && d.layout.length >= 2)
  }
  for (const s of screens) {
    assert.equal(s.version, TEMPLATE_VERSION)
    assert.ok(Array.isArray(s.pages) && s.pages.length >= 1)
    assert.ok(s.pages[0].items.length >= 10)
    assert.equal(s.config.width, 1920)
    assert.equal(s.config.height, 1080)
  }
})

test('exportTemplate strips datasetIds and parseTemplateJson validates structure', () => {
  const dashDetail = {
    name: '销售看板',
    description: '测试',
    canvasStyle: { themeId: 'deep-space', linkages: [{ sourceChartId: 101, targetChartIds: [102] }] },
    charts: [
      { id: 101, dashboardId: 5, datasetId: 88, name: '柱图', chartType: 'BAR', queryConfig: { dimensions: [{ field: '地区' }], measures: [{ field: '金额', aggregation: 'SUM' }] }, styleConfig: {} },
    ],
    layout: [
      { i: 'c1', x: 0, y: 0, w: 6, h: 6, type: 'chart', chartId: 101 },
      { i: 'f1', x: 6, y: 0, w: 4, h: 3, type: 'filter', widget: { datasetId: 88, field: '地区', targetChartIds: [101] } },
    ],
  }
  const exportedDash = exportTemplate('dashboard', dashDetail)
  assert.equal(exportedDash.charts[0].datasetBinding, null)
  assert.equal(exportedDash.charts[0].datasetId, undefined)
  assert.equal(exportedDash.layout[1].widget.datasetId, null)
  assert.equal(exportedDash.layout[0].chartId, 'tpl_chart_1')

  const parsed = parseTemplateJson(JSON.stringify(exportedDash), 'dashboard')
  assert.equal(parsed.kind, 'dashboard')

  assert.throws(() => parseTemplateJson(JSON.stringify(exportedDash), 'screen'), /不匹配/)
  assert.throws(() => parseTemplateJson('{"version":99}'), /版本/)
  assert.throws(() => parseTemplateJson('not-json'), /无法解析/)

  const bound = bindTemplateDataset(parsed, 99, ['地区', '日期'])
  assert.equal(bound.boundCount, 1)
  assert.equal(bound.template.charts[0].datasetId, 99)
  assert.deepEqual(bound.missingFields, ['金额'])
})

test('screen export & instantiate generate fresh item ids and strip chart datasetId', () => {
  const screenDetail = {
    name: '测试大屏',
    config: { width: 1920, height: 1080, theme: 'ocean' },
    pages: [{
      id: 'old_p',
      name: '首页',
      items: [
        { id: 'old_1', type: 'chart', x: 0, y: 0, width: 400, height: 300, chart: { id: 9, datasetId: 55, name: '图', chartType: 'BAR', queryConfig: {} } },
        { id: 'old_2', type: 'filter', x: 0, y: 310, width: 300, height: 80, widget: { datasetId: 55, field: 'region' } },
      ],
    }],
  }
  const tpl = exportTemplate('screen', screenDetail)
  assert.equal(tpl.pages[0].items[0].chart.datasetId, null)
  assert.equal(tpl.pages[0].items[1].widget.datasetId, null)

  const inst = instantiateScreenFromTemplate(tpl, '新大屏')
  assert.equal(inst.name, '新大屏')
  assert.notEqual(inst.pages[0].id, 'old_p')
  assert.notEqual(inst.pages[0].items[0].id, 'old_1')
})
