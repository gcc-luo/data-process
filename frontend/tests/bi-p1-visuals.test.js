import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import {
  CHART_TYPES,
  buildEChartsOption,
  buildLiquidView,
  buildScrollTableView,
  createDefaultStyleConfig,
} from '../src/bi/bi-chart-model.js'
import {
  CHINA_GEO_JSON,
  CHINA_MAP_NAME,
  normalizeChinaProvinceName,
  registerChinaMap,
} from '../src/bi/bi-china-map.js'
import {
  buildDecorationQueryConfig,
  defaultDecorationProps,
  formatDecorationNumericValue,
} from '../src/bi/bi-decoration-model.js'

describe('BI P1 decoration dataset binding & visuals', () => {
  it('builds scalar dataset query config only when kpi-badge/ring is bound to dataset', () => {
    const staticItem = { type: 'kpi-badge', ...defaultDecorationProps('kpi-badge') }
    assert.equal(staticItem.dataMode, 'static')
    assert.equal(buildDecorationQueryConfig(staticItem), null)

    const boundItem = {
      type: 'ring',
      ...defaultDecorationProps('ring'),
      dataMode: 'dataset',
      datasetId: 42,
      metricField: 'revenue',
      aggregation: 'AVG',
    }
    const q = buildDecorationQueryConfig(boundItem)
    assert.equal(q.limit, 1)
    assert.equal(q.rawMode, false)
    assert.deepEqual(q.measures, [{ field: 'revenue', alias: 'revenue', aggregation: 'AVG' }])
  })

  it('formats dynamic decoration numeric values with decimals and separator toggles', () => {
    assert.equal(formatDecorationNumericValue(null, {}), '0')
    assert.equal(formatDecorationNumericValue(12345.678, { decimals: 2, thousandsSep: true }), '12,345.68')
    assert.equal(formatDecorationNumericValue(12345.678, { decimals: 1, thousandsSep: false }), '12345.7')
  })

  it('includes SCROLL_TABLE, LIQUID, MAP in CHART_TYPES and defaults', () => {
    const types = CHART_TYPES.map(t => t.type)
    assert.ok(types.includes('SCROLL_TABLE'))
    assert.ok(types.includes('LIQUID'))
    assert.ok(types.includes('MAP'))

    const stStyle = createDefaultStyleConfig('SCROLL_TABLE')
    assert.equal(stStyle.scrollSpeed, 28)
    assert.equal(stStyle.scrollRowHeight, 36)

    const liqStyle = createDefaultStyleConfig('LIQUID')
    assert.equal(liqStyle.liquidMax, 100)
    assert.equal(liqStyle.liquidShape, 'circle')
  })

  it('computes liquid view ratio clamped between 0 and 1 and scroll table view', () => {
    const liq = buildLiquidView(
      {
        columns: [{ key: 'rate', label: '完成率', role: 'MEASURE', dataType: 'NUMBER' }],
        rows: [{ rate: 78.5 }],
      },
      { liquidMax: 100, liquidShape: 'diamond' },
    )
    assert.equal(liq.percent, 78.5)
    assert.equal(liq.ratio, 0.785)
    assert.equal(liq.shape, 'diamond')
    assert.equal(liq.formattedValue, '78.5%')

    const over = buildLiquidView(
      {
        columns: [{ key: 'rate', label: '完成率', role: 'MEASURE', dataType: 'NUMBER' }],
        rows: [{ rate: 250 }],
      },
      { liquidMax: 100 },
    )
    assert.equal(over.ratio, 1)

    const st = buildScrollTableView(
      {
        columns: [
          { key: 'city', label: '城市', role: 'DIMENSION', dataType: 'TEXT' },
          { key: 'amt', label: '金额', role: 'MEASURE', dataType: 'NUMBER' },
        ],
        rows: [{ city: '深圳', amt: 100 }, { city: '杭州', amt: 80 }],
      },
      { scrollSpeed: 40, scrollRowHeight: 42, scrollVisibleRows: 5, showRowNumber: true },
    )
    assert.equal(st.columns.length, 2)
    assert.equal(st.rows.length, 2)
    assert.equal(st.speed, 40)
    assert.equal(st.rowHeight, 42)
    assert.equal(st.visibleRows, 5)
    assert.equal(st.showRowNumber, true)
  })

  it('normalizes China province names, provides 34 provinces, and builds MAP option', () => {
    assert.equal(CHINA_GEO_JSON.features.length, 34)
    assert.equal(normalizeChinaProvinceName('广东'), '广东省')
    assert.equal(normalizeChinaProvinceName('广东省'), '广东省')
    assert.equal(normalizeChinaProvinceName('广西'), '广西壮族自治区')
    assert.equal(normalizeChinaProvinceName('内蒙古自治区'), '内蒙古自治区')
    assert.equal(normalizeChinaProvinceName('北京'), '北京市')

    const calls = []
    const mockEcharts = {
      getMap: () => null,
      registerMap: (name, geo) => calls.push({ name, count: geo.features.length }),
    }
    assert.equal(registerChinaMap(mockEcharts), true)
    assert.deepEqual(calls, [{ name: CHINA_MAP_NAME, count: 34 }])

    const option = buildEChartsOption(
      'MAP',
      {
        columns: [
          { key: 'prov', label: '省份', role: 'DIMENSION', dataType: 'TEXT' },
          { key: 'val', label: '销售额', role: 'MEASURE', dataType: 'NUMBER' },
        ],
        rows: [
          { prov: '广东', val: 120 },
          { prov: '广东省', val: 80 },
          { prov: '浙江', val: 150 },
        ],
      },
      { mapRoam: false, mapShowLabel: true },
      'dark',
    )
    assert.equal(option.series[0].type, 'map')
    assert.equal(option.series[0].map, CHINA_MAP_NAME)
    assert.equal(option.series[0].roam, false)
    assert.equal(option.series[0].label.show, true)
    assert.deepEqual(option.series[0].data, [
      { name: '广东省', value: 200 },
      { name: '浙江省', value: 150 },
    ])
  })
})
