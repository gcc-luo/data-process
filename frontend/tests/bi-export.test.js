import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import {
  collectDashboardExportSheets,
  collectScreenExportSheets,
  sanitizeExportFilename,
} from '../src/bi/bi-export.js'

describe('BI Phase 4 export sheet collectors', () => {
  it('sanitizes filenames cleanly', () => {
    assert.equal(sanitizeExportFilename('销售/大屏:2026*?'), '销售_大屏_2026__')
    assert.equal(sanitizeExportFilename('  ', 'fallback'), 'fallback')
  })

  it('collects visible charts and dataset-bound decorations on the active screen page', () => {
    const sheets = collectScreenExportSheets({
      activePageId: 'p1',
      filterWidgets: [{ field: 'region', operator: 'EQ', values: ['华东'] }],
      linkageState: [{ sourceChartId: 'c1', targetChartIds: ['c2'], field: 'city', operator: 'EQ', values: ['上海'] }],
      pages: [
        {
          id: 'p1',
          name: '主屏',
          items: [
            {
              id: 'c1',
              type: 'chart',
              name: '订单走势',
              chart: {
                name: '订单走势',
                datasetId: 11,
                queryConfig: { dimensions: [{ field: 'city' }], measures: [{ field: 'amt', aggregation: 'SUM' }] },
              },
            },
            {
              id: 'c2',
              type: 'chart',
              name: '隐藏图表',
              hidden: true,
              chart: {
                name: '隐藏图表',
                datasetId: 11,
                queryConfig: { dimensions: [], measures: [{ field: 'amt', aggregation: 'SUM' }] },
              },
            },
            {
              id: 'd1',
              type: 'kpi-badge',
              name: '指标',
              text: '累计订单总额',
              dataMode: 'dataset',
              datasetId: 12,
              metricField: 'total_amt',
              aggregation: 'SUM',
            },
            {
              id: 'd2',
              type: 'ring',
              name: '静态环',
              dataMode: 'static',
              value: '999',
            },
          ],
        },
      ],
    })

    assert.equal(sheets.length, 2)
    assert.equal(sheets[0].name, '订单走势')
    assert.equal(sheets[0].datasetId, 11)
    assert.deepEqual(sheets[0].extraFilters, [{ field: 'region', operator: 'EQ', values: ['华东'] }])
    assert.equal(sheets[1].name, '累计订单总额')
    assert.equal(sheets[1].datasetId, 12)
    assert.deepEqual(sheets[1].queryConfig.measures, [{ field: 'total_amt', alias: 'total_amt', aggregation: 'SUM' }])
  })

  it('collects dashboard chart sheets with active filter and linkage conditions', () => {
    const sheets = collectDashboardExportSheets({
      layout: [
        { i: 'w1', type: 'chart', chartKey: '101' },
        { i: 'w2', type: 'filter' },
      ],
      charts: {
        101: {
          name: '部门营收',
          datasetId: 21,
          queryConfig: { dimensions: [{ field: 'dept' }], measures: [{ field: 'rev', aggregation: 'SUM' }] },
        },
      },
      filterWidgets: [{ field: 'year', operator: 'EQ', values: ['2026'] }],
      linkageState: [],
    })

    assert.equal(sheets.length, 1)
    assert.equal(sheets[0].name, '部门营收')
    assert.equal(sheets[0].datasetId, 21)
    assert.deepEqual(sheets[0].extraFilters, [{ field: 'year', operator: 'EQ', values: ['2026'] }])
  })
})
