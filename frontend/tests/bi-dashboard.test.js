import { BI_THEMES } from '../src/bi/bi-theme.js'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  CHART_TYPES,
  COLOR_PALETTES,
  DEFAULT_CANVAS_STYLE,
  createDefaultQueryConfig,
  createDefaultStyleConfig,
  buildEChartsOption,
  buildS2Config,
  buildKpiView,
  mergeChartFilters,
} from '../src/bi/bi-chart-model.js'
import { biDashboardApi } from '../src/bi/bi-dashboard-api.js'
import { menuIconPaths, menuIconOptions } from '../src/menu-icons.js'

test('CHART_TYPES, COLOR_PALETTES, DEFAULT_CANVAS_STYLE and default config factories expose expected definitions', () => {
  assert.equal(CHART_TYPES.length, 18)
  const expectedTypes = [
    'BAR', 'STACKED_BAR', 'HORIZONTAL_BAR',
    'LINE', 'AREA',
    'PIE', 'DONUT',
    'SCATTER', 'RADAR', 'FUNNEL', 'GAUGE', 'LIQUID', 'MAP', 'DUAL_AXIS',
    'KPI', 'TABLE', 'SCROLL_TABLE', 'PIVOT',
  ]
  assert.deepEqual(CHART_TYPES.map(c => c.type), expectedTypes)
  for (const item of CHART_TYPES) {
    assert.ok(item.label)
    assert.ok(item.category)
    assert.equal(typeof item.minDims, 'number')
    assert.equal(typeof item.minMeasures, 'number')
    assert.equal(typeof item.supportsSeries, 'boolean')
  }

  assert.ok(COLOR_PALETTES.default.colors.length >= 6)
  assert.ok(COLOR_PALETTES.ocean.colors.length >= 6)
  assert.ok(COLOR_PALETTES.warm.colors.length >= 6)
  assert.deepEqual(DEFAULT_CANVAS_STYLE, {
    theme: 'light',
    backgroundColor: '#f5f7fb',
    colNum: 12,
    rowHeight: 36,
    margin: [12, 12],
  })

  const qc = createDefaultQueryConfig()
  assert.deepEqual(qc.dimensions, [])
  assert.deepEqual(qc.measures, [])
  assert.equal(qc.limit, 1000)

  const lineStyle = createDefaultStyleConfig('LINE')
  assert.equal(lineStyle.smooth, true)
  assert.equal(lineStyle.showLegend, true)
  const kpiStyle = createDefaultStyleConfig('KPI')
  assert.equal(kpiStyle.showLegend, false)
})

test('buildEChartsOption builds BAR, STACKED_BAR (with SERIES grouping), HORIZONTAL_BAR, LINE and AREA options', () => {
  const sample = {
    columns: [
      { key: 'month', label: '月份', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'sales', label: '销售额', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [
      { month: '2026-01', sales: 120 },
      { month: '2026-02', sales: 180 },
    ],
  }

  const barOpt = buildEChartsOption('BAR', sample, { palette: 'ocean', xAxisTitle: '月份', yAxisTitle: '金额' }, 'light')
  assert.deepEqual(barOpt.color, COLOR_PALETTES.ocean.colors)
  assert.equal(barOpt.xAxis.type, 'category')
  assert.deepEqual(barOpt.xAxis.data, ['2026-01', '2026-02'])
  assert.equal(barOpt.xAxis.name, '月份')
  assert.equal(barOpt.yAxis.name, '金额')
  assert.equal(barOpt.series[0].type, 'bar')
  assert.deepEqual(barOpt.series[0].data, [120, 180])

  const hBarOpt = buildEChartsOption('HORIZONTAL_BAR', sample)
  assert.equal(hBarOpt.yAxis.type, 'category')
  assert.equal(hBarOpt.xAxis.type, 'value')
  assert.equal(hBarOpt.series[0].type, 'bar')

  const lineOpt = buildEChartsOption('LINE', sample, { smooth: true, legendPosition: 'bottom' }, 'dark')
  assert.equal(lineOpt.series[0].type, 'line')
  assert.equal(lineOpt.series[0].smooth, true)
  assert.equal(lineOpt.legend.bottom, 4)
  assert.equal(lineOpt.xAxis.axisLabel.color, BI_THEMES['deep-space'].subTextColor)

  const areaOpt = buildEChartsOption('AREA', sample)
  assert.equal(areaOpt.series[0].type, 'line')
  assert.ok(areaOpt.series[0].areaStyle)

  const stackedWithSeries = {
    columns: [
      { key: 'month', label: '月份', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'region', label: '区域', dataType: 'TEXT', role: 'SERIES' },
      { key: 'sales', label: '销售额', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [
      { month: '1月', region: '华东', sales: 100 },
      { month: '1月', region: '华南', sales: 80 },
      { month: '2月', region: '华东', sales: 150 },
    ],
  }
  const stackedOpt = buildEChartsOption('STACKED_BAR', stackedWithSeries, { showLabel: true })
  assert.deepEqual(stackedOpt.xAxis.data, ['1月', '2月'])
  assert.equal(stackedOpt.series.length, 2)
  assert.equal(stackedOpt.series[0].name, '华东')
  assert.equal(stackedOpt.series[0].stack, 'total')
  assert.deepEqual(stackedOpt.series[0].data, [100, 150])
  assert.equal(stackedOpt.series[1].name, '华南')
  assert.deepEqual(stackedOpt.series[1].data, [80, null])
  assert.equal(stackedOpt.series[0].label.show, true)
})

test('buildEChartsOption builds PIE, DONUT, DUAL_AXIS, RADAR, FUNNEL, GAUGE and SCATTER options', () => {
  const pieSample = {
    columns: [
      { key: 'cat', label: '品类', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'cnt', label: '数量', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [
      { cat: '手机', cnt: 40 },
      { cat: '电脑', cnt: 60 },
    ],
  }
  const pieOpt = buildEChartsOption('PIE', pieSample)
  assert.equal(pieOpt.series[0].type, 'pie')
  assert.equal(pieOpt.series[0].radius, '65%')
  assert.deepEqual(pieOpt.series[0].data, [{ name: '手机', value: 40 }, { name: '电脑', value: 60 }])

  const donutOpt = buildEChartsOption('DONUT', pieSample)
  assert.deepEqual(donutOpt.series[0].radius, ['42%', '68%'])

  const funnelOpt = buildEChartsOption('FUNNEL', pieSample)
  assert.equal(funnelOpt.series[0].type, 'funnel')
  assert.equal(funnelOpt.series[0].data.length, 2)

  const dualSample = {
    columns: [
      { key: 'month', label: '月份', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'revenue', label: '营收', dataType: 'NUMBER', role: 'MEASURE' },
      { key: 'margin', label: '毛利率', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [
      { month: '1月', revenue: 500, margin: 0.32 },
      { month: '2月', revenue: 620, margin: 0.35 },
    ],
  }
  const dualOpt = buildEChartsOption('DUAL_AXIS', dualSample)
  assert.equal(dualOpt.yAxis.length, 2)
  assert.equal(dualOpt.series[0].type, 'bar')
  assert.equal(dualOpt.series[0].yAxisIndex, 0)
  assert.equal(dualOpt.series[1].type, 'line')
  assert.equal(dualOpt.series[1].yAxisIndex, 1)

  const radarOpt = buildEChartsOption('RADAR', dualSample)
  assert.equal(radarOpt.radar.indicator.length, 2)
  assert.equal(radarOpt.series[0].type, 'radar')
  assert.equal(radarOpt.series[0].data.length, 2)

  const gaugeOpt = buildEChartsOption('GAUGE', {
    columns: [{ key: 'rate', label: '完成率', dataType: 'NUMBER', role: 'MEASURE' }],
    rows: [{ rate: 78.5 }],
  }, { gaugeMax: 100 })
  assert.equal(gaugeOpt.series[0].type, 'gauge')
  assert.equal(gaugeOpt.series[0].max, 100)
  assert.deepEqual(gaugeOpt.series[0].data, [{ value: 78.5, name: '完成率' }])

  const scatterSample = {
    columns: [
      { key: 'name', label: '客户', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'tier', label: '等级', dataType: 'TEXT', role: 'SERIES' },
      { key: 'orders', label: '订单数', dataType: 'NUMBER', role: 'MEASURE' },
      { key: 'amount', label: '消费额', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [
      { name: 'C1', tier: 'VIP', orders: 12, amount: 9000 },
      { name: 'C2', tier: '普通', orders: 3, amount: 800 },
    ],
  }
  const scatterOpt = buildEChartsOption('SCATTER', scatterSample)
  assert.equal(scatterOpt.xAxis.type, 'value')
  assert.equal(scatterOpt.series.length, 2)
  assert.equal(scatterOpt.series[0].type, 'scatter')
  assert.deepEqual(scatterOpt.series[0].data[0].value, [12, 9000])
})

test('buildS2Config generates valid TABLE and PIVOT configurations', () => {
  const dataResult = {
    columns: [
      { key: 'province', label: '省份', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'city', label: '城市', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'quarter', label: '季度', dataType: 'TEXT', role: 'SERIES' },
      { key: 'amount', label: '销售额', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [
      { province: '浙江', city: '杭州', quarter: 'Q1', amount: 1200 },
    ],
  }

  const tableCfg = buildS2Config('TABLE', dataResult, { showRowNumber: true })
  assert.deepEqual(tableCfg.dataCfg.fields.columns, ['province', 'city', 'quarter', 'amount'])
  assert.equal(tableCfg.dataCfg.meta.length, 4)
  assert.equal(tableCfg.dataCfg.data.length, 1)
  assert.equal(tableCfg.options.seriesNumber.enable, true)

  const pivotCfg = buildS2Config('PIVOT', dataResult, {
    showRowTotals: true,
    showColTotals: true,
    showSubTotals: true,
  })
  assert.deepEqual(pivotCfg.dataCfg.fields, {
    rows: ['province', 'city'],
    columns: ['quarter'],
    values: ['amount'],
    valueInCols: true,
  })
  assert.equal(pivotCfg.options.totals.row.showGrandTotals, true)
  assert.equal(pivotCfg.options.totals.row.showSubTotals, true)
  assert.deepEqual(pivotCfg.options.totals.row.subTotalsDimensions, ['province'])
  assert.equal(pivotCfg.options.totals.col.showGrandTotals, true)
})

test('buildKpiView formats primary value, prefix/suffix/decimals and subMetrics', () => {
  const result = {
    columns: [
      { key: 'gmv', label: '总GMV', dataType: 'NUMBER', role: 'MEASURE' },
      { key: 'orders', label: '订单量', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [{ gmv: 123456.789, orders: 4200 }],
  }
  const view = buildKpiView(result, { kpiPrefix: '¥', kpiSuffix: '元', kpiDecimals: 2 })
  assert.equal(view.label, '总GMV')
  assert.equal(view.value, 123456.789)
  assert.equal(view.formattedValue, '¥123,456.79元')
  assert.equal(view.hasData, true)
  assert.equal(view.subMetrics.length, 1)
  assert.equal(view.subMetrics[0].formattedValue, '¥4,200.00元')

  const emptyView = buildKpiView({ columns: result.columns, rows: [] })
  assert.equal(emptyView.hasData, false)
  assert.equal(emptyView.formattedValue, '--')
})

test('mergeChartFilters merges filterWidgets and targeted linkage conditions while excluding self and empty filters', () => {
  const filterWidgets = [
    { id: 'f1', field: 'region', operator: 'IN', values: ['华东', '华北'], targetChartIds: [10, 20] },
    { id: 'f2', field: 'status', operator: 'EQ', value: 'PAID' }, // applies to all
    { id: 'f3', field: 'unused', operator: 'EQ', value: '' }, // empty skipped
    { id: 'f4', field: 'other', operator: 'EQ', value: 'X', targetChartIds: [99] }, // not targeting 10
    { id: 'f5', field: 'created_at', operator: 'BETWEEN', values: ['2026-01-01', '2026-01-31'], targetChartIds: [10] },
  ]

  const linkageState = {
    10: {
      sourceChartId: 10,
      targetChartIds: [20],
      conditions: [{ field: 'category', operator: 'EQ', values: ['手机'] }],
    },
    30: {
      sourceChartId: 30,
      targetChartIds: [10, 20],
      conditions: [{ field: 'brand', operator: 'EQ', values: ['Alpha'] }],
    },
  }

  const mergedFor10 = mergeChartFilters(filterWidgets, 10, linkageState)
  assert.deepEqual(mergedFor10, [
    { field: 'region', operator: 'IN', values: ['华东', '华北'] },
    { field: 'status', operator: 'EQ', values: ['PAID'] },
    { field: 'created_at', operator: 'BETWEEN', values: ['2026-01-01', '2026-01-31'] },
    { field: 'brand', operator: 'EQ', values: ['Alpha'] },
  ])

  const mergedFor20 = mergeChartFilters(filterWidgets, 20, linkageState)
  assert.deepEqual(mergedFor20, [
    { field: 'region', operator: 'IN', values: ['华东', '华北'] },
    { field: 'status', operator: 'EQ', values: ['PAID'] },
    { field: 'category', operator: 'EQ', values: ['手机'] },
    { field: 'brand', operator: 'EQ', values: ['Alpha'] },
  ])
})

test('biDashboardApi exposes all 16 methods and menu icons include biDashboard', () => {
  const expectedMethods = [
    'tree',
    'createFolder',
    'updateFolder',
    'deleteFolder',
    'get',
    'create',
    'update',
    'remove',
    'publish',
    'unpublish',
    'listCharts',
    'createChart',
    'updateChart',
    'deleteChart',
    'queryChartData',
    'queryFieldValues',
  ]
  assert.equal(expectedMethods.length, 16)
  for (const method of expectedMethods) {
    assert.equal(typeof biDashboardApi[method], 'function', `Expected biDashboardApi.${method} to be a function`)
  }
  assert.ok(menuIconPaths.biDashboard)
  assert.equal(menuIconOptions.find(o => o.key === 'biDashboard')?.label, '仪表板')
})

test('buildEChartsOption accepts theme objects, gradients, radius and series colors', () => {
  const data = {
    columns: [
      { key: 'm', label: '月份', dataType: 'TEXT', role: 'DIMENSION' },
      { key: 'v', label: '金额', dataType: 'NUMBER', role: 'MEASURE' },
    ],
    rows: [{ m: 'a', v: 1 }, { m: 'b', v: 2 }],
  }
  const dark = buildEChartsOption('BAR', data, {}, 'deep-space')
  assert.deepEqual(dark.color, BI_THEMES['deep-space'].palette)
  assert.equal(typeof dark.series[0].itemStyle.color, 'object')
  assert.deepEqual(dark.series[0].itemStyle.borderRadius, [4, 4, 0, 0])

  const light = buildEChartsOption('BAR', data, {}, BI_THEMES['business-white'])
  assert.equal(typeof light.series[0].itemStyle.color, 'string')
  assert.equal(light.series[0].itemStyle.borderRadius, undefined)

  const custom = buildEChartsOption('BAR', data, { gradient: false, barRadius: 8, seriesColors: ['#ff0000'] }, 'deep-space')
  assert.equal(custom.series[0].itemStyle.color, '#ff0000')
  assert.deepEqual(custom.series[0].itemStyle.borderRadius, [8, 8, 0, 0])

  const area = buildEChartsOption('AREA', data, {}, 'tech-cyan')
  assert.equal(typeof area.series[0].areaStyle.color, 'object')
  const donut = buildEChartsOption('DONUT', data, {}, 'night-violet')
  assert.equal(donut.series[0].itemStyle.borderRadius, 6)
})