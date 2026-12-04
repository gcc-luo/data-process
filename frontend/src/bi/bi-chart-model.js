import { themeToChartTokens } from './bi-theme.js'
import { CHINA_MAP_NAME, normalizeChinaProvinceName } from './bi-china-map.js'

/** Pure JS model definitions, ECharts option builders, S2 configs, KPI & filter helpers for BI dashboards. */

export const CHART_TYPES = Object.freeze([
  { type: 'BAR', label: '柱状图', category: 'bar', minDims: 1, minMeasures: 1, supportsSeries: true },
  { type: 'STACKED_BAR', label: '堆叠柱状图', category: 'bar', minDims: 1, minMeasures: 1, supportsSeries: true },
  { type: 'HORIZONTAL_BAR', label: '条形图', category: 'bar', minDims: 1, minMeasures: 1, supportsSeries: true },
  { type: 'LINE', label: '折线图', category: 'line', minDims: 1, minMeasures: 1, supportsSeries: true },
  { type: 'AREA', label: '面积图', category: 'line', minDims: 1, minMeasures: 1, supportsSeries: true },
  { type: 'PIE', label: '饼图', category: 'pie', minDims: 1, minMeasures: 1, supportsSeries: false },
  { type: 'DONUT', label: '环形图', category: 'pie', minDims: 1, minMeasures: 1, supportsSeries: false },
  { type: 'SCATTER', label: '散点图', category: 'scatter', minDims: 0, minMeasures: 2, supportsSeries: true },
  { type: 'RADAR', label: '雷达图', category: 'radar', minDims: 1, minMeasures: 1, supportsSeries: true },
  { type: 'FUNNEL', label: '漏斗图', category: 'funnel', minDims: 1, minMeasures: 1, supportsSeries: false },
  { type: 'GAUGE', label: '仪表盘', category: 'gauge', minDims: 0, minMeasures: 1, supportsSeries: false },
  { type: 'LIQUID', label: '水波图', category: 'gauge', minDims: 0, minMeasures: 1, supportsSeries: false },
  { type: 'MAP', label: '中国地图', category: 'map', minDims: 1, minMeasures: 1, supportsSeries: false },
  { type: 'DUAL_AXIS', label: '双轴图', category: 'combo', minDims: 1, minMeasures: 2, supportsSeries: false },
  { type: 'KPI', label: '指标卡', category: 'kpi', minDims: 0, minMeasures: 1, supportsSeries: false },
  { type: 'TABLE', label: '明细表', category: 'table', minDims: 0, minMeasures: 0, supportsSeries: false },
  { type: 'SCROLL_TABLE', label: '轮播明细表', category: 'table', minDims: 0, minMeasures: 0, supportsSeries: false },
  { type: 'PIVOT', label: '透视表', category: 'table', minDims: 1, minMeasures: 1, supportsSeries: true },
])

export const COLOR_PALETTES = Object.freeze({
  default: Object.freeze({
    key: 'default',
    label: '商务蓝韵',
    colors: ['#3b82f6', '#10b981', '#f59e0b', '#6366f1', '#ec4899', '#14b8a6', '#f97316', '#8b5cf6'],
  }),
  ocean: Object.freeze({
    key: 'ocean',
    label: '深海青绿',
    colors: ['#0284c7', '#0d9488', '#2563eb', '#06b6d4', '#059669', '#38bdf8', '#4f46e5', '#2dd4bf'],
  }),
  warm: Object.freeze({
    key: 'warm',
    label: '暖阳琥珀',
    colors: ['#ea580c', '#d97706', '#e11d48', '#f59e0b', '#dc2626', '#fb7185', '#ca8a04', '#f97316'],
  }),
})

export const DEFAULT_CANVAS_STYLE = Object.freeze({
  theme: 'light',
  backgroundColor: '#f5f7fb',
  colNum: 12,
  rowHeight: 36,
  margin: [12, 12],
})

export function createDefaultQueryConfig(overrides = {}) {
  return {
    dimensions: [],
    seriesFields: [],
    measures: [],
    filters: [],
    sorts: [],
    drillFields: [],
    rawMode: false,
    limit: 1000,
    ...overrides,
  }
}

export function createDefaultStyleConfig(chartType = 'BAR', overrides = {}) {
  const isLineLike = chartType === 'LINE' || chartType === 'AREA'
  const noLegendDefault = ['KPI', 'GAUGE', 'LIQUID', 'MAP', 'TABLE', 'SCROLL_TABLE'].includes(chartType)
  return {
    palette: 'default',
    showTitle: true,
    showLegend: !noLegendDefault,
    legendPosition: 'top',
    showLabel: chartType === 'PIE' || chartType === 'DONUT' || chartType === 'FUNNEL',
    smooth: isLineLike,
    xAxisTitle: '',
    yAxisTitle: '',
    yAxisRightTitle: '',
    kpiPrefix: '',
    kpiSuffix: '',
    kpiDecimals: 0,
    gaugeMax: 100,
    liquidMax: 100,
    liquidShape: 'circle',
    scrollSpeed: 28,
    scrollRowHeight: 36,
    scrollVisibleRows: 6,
    mapRoam: true,
    mapShowLabel: false,
    showRowTotals: chartType === 'PIVOT',
    showColTotals: false,
    showSubTotals: false,
    showRowNumber: false,
    ...overrides,
  }
}

function resolvePalette(paletteKey) {
  if (Array.isArray(paletteKey) && paletteKey.length > 0) return paletteKey
  return (COLOR_PALETTES[paletteKey] || COLOR_PALETTES.default).colors
}

function resolveChartColors(paletteKey, tokens) {
  if (Array.isArray(paletteKey) && paletteKey.length > 0) return paletteKey
  if (paletteKey && paletteKey !== 'default' && COLOR_PALETTES[paletteKey]) return COLOR_PALETTES[paletteKey].colors
  return tokens.palette || resolvePalette(paletteKey)
}

function resolveThemeTokens(theme) {
  return themeToChartTokens(theme)
}

function withAlpha(color, alpha) {
  const m = /^#([0-9a-f]{6})$/i.exec(color || '')
  if (!m) return color
  const n = parseInt(m[1], 16)
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`
}

function verticalGradient(color, from = 1, to = 0.35) {
  return {
    type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
    colorStops: [{ offset: 0, color: withAlpha(color, from) }, { offset: 1, color: withAlpha(color, to) }],
  }
}

function useGradient(style, tokens) {
  return style.gradient === undefined || style.gradient === null ? Boolean(tokens.gradient) : Boolean(style.gradient)
}

function seriesColor(colors, style, index) {
  const custom = Array.isArray(style.seriesColors) ? style.seriesColors[index] : null
  return custom || colors[index % colors.length]
}

function partitionColumns(columns) {
  const cols = Array.isArray(columns) ? columns : []
  const dims = []
  const series = []
  const measures = []
  const untyped = []

  for (const col of cols) {
    if (!col || !col.key) continue
    if (col.role === 'DIMENSION') dims.push(col)
    else if (col.role === 'SERIES') series.push(col)
    else if (col.role === 'MEASURE') measures.push(col)
    else untyped.push(col)
  }

  for (const col of untyped) {
    if (col.dataType === 'NUMBER') measures.push(col)
    else dims.push(col)
  }

  return { dims, series, measures, all: cols }
}

function formatDimValue(value) {
  if (value === null || value === undefined || value === '') return '(空)'
  return String(value)
}

function toNumeric(value) {
  if (value === null || value === undefined || value === '') return null
  const num = Number(value)
  return Number.isFinite(num) ? num : null
}

function colLabel(col) {
  return col?.label || col?.key || ''
}

function buildLegendConfig(style, tokens, dataNames = null) {
  const show = style.showLegend !== false
  const pos = style.legendPosition || 'top'
  const base = {
    show,
    type: 'scroll',
    textStyle: { color: tokens.subTextColor, fontSize: 12 },
  }
  if (Array.isArray(dataNames)) {
    base.data = dataNames
  }
  if (pos === 'bottom') return { ...base, bottom: 4, left: 'center', orient: 'horizontal' }
  if (pos === 'left') return { ...base, left: 6, top: 'middle', orient: 'vertical' }
  if (pos === 'right') return { ...base, right: 6, top: 'middle', orient: 'vertical' }
  return { ...base, top: 4, left: 'center', orient: 'horizontal' }
}

function buildGridConfig(style) {
  const showLegend = style.showLegend !== false
  const pos = style.legendPosition || 'top'
  return {
    top: showLegend && pos === 'top' ? 42 : 24,
    bottom: showLegend && pos === 'bottom' ? 44 : 24,
    left: showLegend && pos === 'left' ? 110 : 18,
    right: showLegend && pos === 'right' ? 110 : 18,
    containLabel: true,
  }
}

function buildCartesianAxisStyles(tokens) {
  return {
    axisLine: { lineStyle: { color: tokens.axisLineColor } },
    axisTick: { lineStyle: { color: tokens.axisLineColor } },
    axisLabel: { color: tokens.subTextColor, fontSize: 11 },
    splitLine: { lineStyle: { color: tokens.splitLineColor, type: 'dashed' } },
    nameTextStyle: { color: tokens.subTextColor, fontSize: 11 },
  }
}

function buildCategoryKey(row, dims) {
  if (!dims.length) return '总计'
  return dims.map(d => formatDimValue(row?.[d.key])).join(' / ')
}

function buildSeriesKey(row, seriesCols) {
  return seriesCols.map(s => formatDimValue(row?.[s.key])).join(' / ')
}

function extractCategoriesAndSeries(rows, dims, seriesCols, measures) {
  const categories = []
  const categorySet = new Set()
  for (const row of rows) {
    const cat = buildCategoryKey(row, dims)
    if (!categorySet.has(cat)) {
      categorySet.add(cat)
      categories.push(cat)
    }
  }

  if (seriesCols.length === 0) {
    const rowByCat = new Map()
    for (const row of rows) {
      const cat = buildCategoryKey(row, dims)
      if (!rowByCat.has(cat)) rowByCat.set(cat, row)
    }
    const items = measures.map(m => ({
      name: colLabel(m),
      measure: m,
      data: categories.map(cat => toNumeric(rowByCat.get(cat)?.[m.key])),
    }))
    return { categories, items }
  }

  const seriesKeys = []
  const seriesKeySet = new Set()
  const cellMap = new Map()

  for (const row of rows) {
    const cat = buildCategoryKey(row, dims)
    const sKey = buildSeriesKey(row, seriesCols)
    if (!seriesKeySet.has(sKey)) {
      seriesKeySet.add(sKey)
      seriesKeys.push(sKey)
    }
    cellMap.set(`${cat}\0${sKey}`, row)
  }

  const items = []
  for (const sKey of seriesKeys) {
    for (const m of measures) {
      const name = measures.length === 1 ? sKey : `${sKey} - ${colLabel(m)}`
      items.push({
        name,
        measure: m,
        data: categories.map(cat => {
          const row = cellMap.get(`${cat}\0${sKey}`)
          return row ? toNumeric(row[m.key]) : null
        }),
      })
    }
  }
  return { categories, items }
}

function buildTooltip(trigger, tokens) {
  return {
    trigger,
    confine: true,
    backgroundColor: tokens.tooltipBg,
    borderColor: tokens.tooltipBorder,
    textStyle: { color: tokens.textColor, fontSize: 12 },
  }
}

function buildCartesianChart(chartType, rows, dims, seriesCols, measures, style, tokens, colors) {
  const { categories, items } = extractCategoriesAndSeries(rows, dims, seriesCols, measures)
  const axisStyles = buildCartesianAxisStyles(tokens)
  const isHorizontal = chartType === 'HORIZONTAL_BAR'
  const isStacked = chartType === 'STACKED_BAR'
  const isLine = chartType === 'LINE' || chartType === 'AREA'
  const isArea = chartType === 'AREA'
  const labelPosition = isHorizontal ? 'right' : 'top'

  const categoryAxis = {
    type: 'category',
    data: categories,
    boundaryGap: !isArea,
    name: isHorizontal ? (style.yAxisTitle || '') : (style.xAxisTitle || ''),
    ...axisStyles,
  }
  const valueAxis = {
    type: 'value',
    name: isHorizontal ? (style.xAxisTitle || '') : (style.yAxisTitle || ''),
    ...axisStyles,
  }

  const grad = useGradient(style, tokens)
  const series = items.map((item, index) => {
    const base = {
      name: item.name,
      type: isLine ? 'line' : 'bar',
      data: item.data,
      label: {
        show: Boolean(style.showLabel),
        position: labelPosition,
        color: tokens.textColor,
      },
    }
    if (isStacked) base.stack = 'total'
    if (isLine) base.smooth = Boolean(style.smooth)
    const color = seriesColor(colors, style, index)
    base.itemStyle = { color: grad && !isLine ? verticalGradient(color) : color }
    if (isLine) base.lineStyle = { color }
    if (isArea) base.areaStyle = { color: grad ? verticalGradient(color, 0.45, 0.02) : color, opacity: grad ? 1 : 0.25 }
    if (!isLine) {
      base.barMaxWidth = 44
      const radius = Number.isFinite(Number(style.barRadius)) ? Number(style.barRadius) : (grad ? 4 : 0)
      if (radius > 0) base.itemStyle.borderRadius = isHorizontal ? [0, radius, radius, 0] : [radius, radius, 0, 0]
    }
    return base
  })

  return {
    color: colors,
    tooltip: buildTooltip('axis', tokens),
    legend: buildLegendConfig(style, tokens, items.map(i => i.name)),
    grid: buildGridConfig(style),
    xAxis: isHorizontal ? valueAxis : categoryAxis,
    yAxis: isHorizontal ? categoryAxis : valueAxis,
    series,
  }
}

function buildDualAxisChart(rows, dims, measures, style, tokens, colors) {
  const { categories, items } = extractCategoriesAndSeries(rows, dims, [], measures)
  const axisStyles = buildCartesianAxisStyles(tokens)
  const leftName = style.yAxisTitle || colLabel(measures[0]) || ''
  const rightName = style.yAxisRightTitle || colLabel(measures[1]) || ''

  const series = items.map((item, idx) => {
    const isPrimary = idx === 0
    return {
      name: item.name,
      type: isPrimary ? 'bar' : 'line',
      yAxisIndex: isPrimary ? 0 : 1,
      smooth: !isPrimary && Boolean(style.smooth),
      barMaxWidth: isPrimary ? 40 : undefined,
      data: item.data,
      label: {
        show: Boolean(style.showLabel),
        position: 'top',
        color: tokens.textColor,
      },
    }
  })

  return {
    color: colors,
    tooltip: buildTooltip('axis', tokens),
    legend: buildLegendConfig(style, tokens, items.map(i => i.name)),
    grid: buildGridConfig(style),
    xAxis: {
      type: 'category',
      data: categories,
      name: style.xAxisTitle || '',
      ...axisStyles,
    },
    yAxis: [
      {
        type: 'value',
        name: leftName,
        ...axisStyles,
      },
      {
        type: 'value',
        name: rightName,
        ...axisStyles,
        splitLine: { show: false },
      },
    ],
    series,
  }
}

function buildPieOrFunnelChart(chartType, rows, dims, measures, style, tokens, colors) {
  const m0 = measures[0]
  const data = rows.map(row => ({
    name: buildCategoryKey(row, dims),
    value: m0 ? (toNumeric(row[m0.key]) ?? 0) : 0,
  }))
  const showLegend = style.showLegend !== false
  const pos = style.legendPosition || 'top'
  const isDonut = chartType === 'DONUT'
  const isFunnel = chartType === 'FUNNEL'

  const center = pos === 'left'
    ? ['58%', '52%']
    : pos === 'right'
      ? ['42%', '52%']
      : pos === 'bottom'
        ? ['50%', '46%']
        : ['50%', showLegend ? '55%' : '50%']

  const seriesItem = isFunnel
    ? {
        name: colLabel(m0) || '漏斗',
        type: 'funnel',
        left: pos === 'left' ? '26%' : '12%',
        right: pos === 'right' ? '26%' : '12%',
        top: showLegend && pos === 'top' ? 46 : 20,
        bottom: showLegend && pos === 'bottom' ? 46 : 20,
        sort: 'descending',
        gap: 2,
        label: {
          show: style.showLabel !== false,
          position: 'inside',
          color: '#ffffff',
        },
        data,
      }
    : {
        name: colLabel(m0) || '占比',
        type: 'pie',
        radius: isDonut ? ['42%', '68%'] : '65%',
        center,
        itemStyle: useGradient(style, tokens) ? { borderRadius: 6, borderWidth: 2, borderColor: tokens.isDark ? 'rgba(7, 20, 43, 0.9)' : '#ffffff' } : undefined,
        label: {
          show: style.showLabel !== false,
          color: tokens.textColor,
          formatter: '{b}: {d}%',
        },
        data,
      }

  return {
    color: colors,
    tooltip: { ...buildTooltip('item', tokens), formatter: '{b}: {c} ({d}%)' },
    legend: buildLegendConfig(style, tokens),
    series: [seriesItem],
  }
}

function buildScatterChart(rows, dims, seriesCols, measures, style, tokens, colors) {
  const axisStyles = buildCartesianAxisStyles(tokens)
  const useTwoMeasures = measures.length >= 2
  const xCol = useTwoMeasures ? measures[0] : dims[0]
  const yCol = useTwoMeasures ? measures[1] : measures[0]
  const sizeCol = useTwoMeasures ? measures[2] : null

  const buildPoint = row => {
    const xVal = useTwoMeasures ? toNumeric(row?.[xCol?.key]) : formatDimValue(row?.[xCol?.key])
    const yVal = toNumeric(row?.[yCol?.key])
    const coords = sizeCol ? [xVal, yVal, toNumeric(row?.[sizeCol.key])] : [xVal, yVal]
    const name = dims.length > 0 ? buildCategoryKey(row, dims) : undefined
    return name ? { name, value: coords } : coords
  }

  let series
  if (seriesCols.length > 0) {
    const groups = new Map()
    for (const row of rows) {
      const sKey = buildSeriesKey(row, seriesCols)
      if (!groups.has(sKey)) groups.set(sKey, [])
      groups.get(sKey).push(buildPoint(row))
    }
    series = Array.from(groups.entries()).map(([name, data]) => ({
      name,
      type: 'scatter',
      symbolSize: 10,
      data,
      label: { show: Boolean(style.showLabel), position: 'top', color: tokens.textColor },
    }))
  } else {
    series = [
      {
        name: colLabel(yCol) || '散点',
        type: 'scatter',
        symbolSize: 10,
        data: rows.map(buildPoint),
        label: { show: Boolean(style.showLabel), position: 'top', color: tokens.textColor },
      },
    ]
  }

  const xAxis = useTwoMeasures
    ? { type: 'value', name: style.xAxisTitle || colLabel(xCol) || '', ...axisStyles }
    : {
        type: 'category',
        data: [...new Set(rows.map(r => formatDimValue(r?.[xCol?.key])))],
        name: style.xAxisTitle || colLabel(xCol) || '',
        ...axisStyles,
      }

  return {
    color: colors,
    tooltip: buildTooltip('item', tokens),
    legend: buildLegendConfig(style, tokens, series.map(s => s.name)),
    grid: buildGridConfig(style),
    xAxis,
    yAxis: {
      type: 'value',
      name: style.yAxisTitle || colLabel(yCol) || '',
      ...axisStyles,
    },
    series,
  }
}

function buildRadarChart(rows, dims, seriesCols, measures, style, tokens, colors) {
  let indicator = []
  let radarData = []

  if (seriesCols.length === 0 && measures.length > 1) {
    indicator = measures.map(m => {
      const maxVal = rows.reduce((acc, r) => Math.max(acc, toNumeric(r?.[m.key]) ?? 0), 0)
      return { name: colLabel(m), max: maxVal > 0 ? Math.ceil(maxVal * 1.2) : 100 }
    })
    radarData = rows.map(row => ({
      name: dims.length > 0 ? buildCategoryKey(row, dims) : '指标',
      value: measures.map(m => toNumeric(row?.[m.key]) ?? 0),
    }))
  } else {
    const { categories, items } = extractCategoriesAndSeries(rows, dims, seriesCols, measures)
    const maxVal = items.reduce(
      (acc, item) => Math.max(acc, ...item.data.map(v => v ?? 0)),
      0
    )
    const ceiling = maxVal > 0 ? Math.ceil(maxVal * 1.2) : 100
    indicator = (categories.length ? categories : ['暂无']).map(name => ({ name, max: ceiling }))
    radarData = items.map(item => ({
      name: item.name,
      value: categories.length ? item.data.map(v => v ?? 0) : [0],
    }))
  }

  return {
    color: colors,
    tooltip: buildTooltip('item', tokens),
    legend: buildLegendConfig(style, tokens, radarData.map(d => d.name)),
    radar: {
      indicator,
      center: ['50%', style.showLegend !== false && (style.legendPosition || 'top') === 'top' ? '56%' : '50%'],
      radius: '62%',
      axisName: { color: tokens.subTextColor },
      splitLine: { lineStyle: { color: tokens.splitLineColor } },
      splitArea: { show: false },
      axisLine: { lineStyle: { color: tokens.axisLineColor } },
    },
    series: [
      {
        type: 'radar',
        data: radarData,
        areaStyle: { opacity: 0.16 },
        label: { show: Boolean(style.showLabel), color: tokens.textColor },
      },
    ],
  }
}

function buildGaugeChart(rows, measures, style, tokens, colors) {
  const m0 = measures[0]
  const raw = rows[0] && m0 ? toNumeric(rows[0][m0.key]) : 0
  const value = raw ?? 0
  const configuredMax = Number(style.gaugeMax)
  const max = Number.isFinite(configuredMax) && configuredMax > 0
    ? configuredMax
    : Math.max(100, Math.ceil(Math.abs(value) * 1.2) || 100)

  return {
    color: colors,
    tooltip: buildTooltip('item', tokens),
    series: [
      {
        name: colLabel(m0) || '指标',
        type: 'gauge',
        min: 0,
        max,
        progress: { show: true, width: 12 },
        axisLine: { lineStyle: { width: 12, color: [[1, tokens.splitLineColor]] } },
        axisTick: { show: false },
        splitLine: { length: 8, lineStyle: { width: 2, color: tokens.axisLineColor } },
        axisLabel: { distance: 18, color: tokens.subTextColor, fontSize: 11 },
        title: { color: tokens.subTextColor, fontSize: 13, offsetCenter: [0, '72%'] },
        detail: {
          valueAnimation: true,
          fontSize: 22,
          fontWeight: 600,
          color: tokens.textColor,
          offsetCenter: [0, '44%'],
        },
        data: [{ value, name: colLabel(m0) || '指标' }],
      },
    ],
  }
}

function buildMapChart(rows, dims, measures, style, tokens, colors) {
  const d0 = dims[0]
  const m0 = measures[0]
  const aggregated = new Map()
  for (const row of rows) {
    const rawName = d0 ? row?.[d0.key] : ''
    const province = normalizeChinaProvinceName(rawName)
    if (!province) continue
    const val = m0 ? (toNumeric(row?.[m0.key]) ?? 0) : 0
    aggregated.set(province, (aggregated.get(province) ?? 0) + val)
  }
  const data = Array.from(aggregated.entries()).map(([name, value]) => ({ name, value }))
  const values = data.map(d => d.value)
  const minVal = values.length ? Math.min(0, ...values) : 0
  const maxVal = values.length ? Math.max(100, ...values) : 100
  const baseColor = colors[0] || '#3b82f6'
  const highColor = colors[1] || baseColor

  return {
    color: colors,
    tooltip: {
      ...buildTooltip('item', tokens),
      formatter: params => {
        const val = Number.isFinite(params?.value) ? params.value.toLocaleString('en-US') : '暂无数据'
        return `${params?.name || ''}<br/>${colLabel(m0) || '数值'}：${val}`
      },
    },
    visualMap: {
      min: minVal,
      max: maxVal === minVal ? minVal + 1 : maxVal,
      left: 14,
      bottom: 14,
      calculable: true,
      text: ['高', '低'],
      textStyle: { color: tokens.subTextColor, fontSize: 11 },
      inRange: {
        color: [withAlpha(baseColor, 0.25), baseColor, highColor],
      },
    },
    series: [
      {
        name: colLabel(m0) || '数值',
        type: 'map',
        map: CHINA_MAP_NAME,
        roam: style.mapRoam !== false,
        label: {
          show: Boolean(style.mapShowLabel),
          color: tokens.textColor,
          fontSize: 10,
        },
        emphasis: {
          label: { show: true, color: '#ffffff' },
          itemStyle: { areaColor: highColor },
        },
        itemStyle: {
          areaColor: tokens.chartDark ? 'rgba(30, 58, 95, 0.48)' : '#eef2f6',
          borderColor: tokens.chartDark ? 'rgba(96, 165, 250, 0.45)' : '#cbd5e1',
          borderWidth: 1,
        },
        data,
      },
    ],
  }
}

/**
 * Generates an ECharts 6 option object for ECharts-backed BI chart types (including MAP).
 */
export function buildEChartsOption(chartType, dataResult, styleConfig = {}, theme = 'light') {
  const style = createDefaultStyleConfig(chartType, styleConfig)
  const tokens = resolveThemeTokens(theme)
  const colors = resolveChartColors(style.palette, tokens)
  const { dims, series: seriesCols, measures } = partitionColumns(dataResult?.columns)
  const rows = Array.isArray(dataResult?.rows) ? dataResult.rows : []

  switch (chartType) {
    case 'BAR':
    case 'STACKED_BAR':
    case 'HORIZONTAL_BAR':
    case 'LINE':
    case 'AREA':
      return buildCartesianChart(chartType, rows, dims, seriesCols, measures, style, tokens, colors)
    case 'DUAL_AXIS':
      return buildDualAxisChart(rows, dims, measures, style, tokens, colors)
    case 'PIE':
    case 'DONUT':
    case 'FUNNEL':
      return buildPieOrFunnelChart(chartType, rows, dims, measures, style, tokens, colors)
    case 'SCATTER':
      return buildScatterChart(rows, dims, seriesCols, measures, style, tokens, colors)
    case 'RADAR':
      return buildRadarChart(rows, dims, seriesCols, measures, style, tokens, colors)
    case 'GAUGE':
      return buildGaugeChart(rows, measures, style, tokens, colors)
    case 'MAP':
      return buildMapChart(rows, dims, measures, style, tokens, colors)
    default:
      return buildCartesianChart('BAR', rows, dims, seriesCols, measures, style, tokens, colors)
  }
}

/**
 * Generates `@antv/s2` `dataCfg` and `options` for TABLE (TableSheet) or PIVOT (PivotSheet).
 */
export function buildS2Config(chartType, dataResult, styleConfig = {}) {
  const style = createDefaultStyleConfig(chartType, styleConfig)
  const { dims, series: seriesCols, measures, all } = partitionColumns(dataResult?.columns)
  const rows = Array.isArray(dataResult?.rows) ? dataResult.rows : []
  const meta = all.map(c => ({ field: c.key, name: colLabel(c) }))

  if (chartType === 'PIVOT') {
    const rowFields = dims.map(c => c.key)
    const colFields = seriesCols.map(c => c.key)
    const valueFields = measures.map(c => c.key)
    return {
      dataCfg: {
        fields: {
          rows: rowFields,
          columns: colFields,
          values: valueFields,
          valueInCols: true,
        },
        meta,
        data: rows,
      },
      options: {
        hierarchyType: 'grid',
        totals: {
          row: {
            showGrandTotals: Boolean(style.showRowTotals),
            showSubTotals: Boolean(style.showSubTotals) && rowFields.length > 1,
            calcGrandTotals: { aggregation: 'SUM' },
            calcSubTotals: { aggregation: 'SUM' },
            subTotalsDimensions: rowFields.slice(0, -1),
          },
          col: {
            showGrandTotals: Boolean(style.showColTotals),
            showSubTotals: Boolean(style.showSubTotals) && colFields.length > 1,
            calcGrandTotals: { aggregation: 'SUM' },
            calcSubTotals: { aggregation: 'SUM' },
            subTotalsDimensions: colFields.slice(0, -1),
          },
        },
      },
    }
  }

  return {
    dataCfg: {
      fields: {
        columns: all.map(c => c.key),
      },
      meta,
      data: rows,
    },
    options: {
      seriesNumber: {
        enable: Boolean(style.showRowNumber),
        text: '序号',
      },
    },
  }
}

function formatKpiNumber(rawValue, prefix, suffix, decimals) {
  if (rawValue === null || rawValue === undefined || rawValue === '') return '--'
  const num = Number(rawValue)
  if (!Number.isFinite(num)) return `${prefix}${String(rawValue)}${suffix}`
  const safeDecimals = Number.isInteger(Number(decimals)) && Number(decimals) >= 0 ? Number(decimals) : 0
  const formatted = num.toLocaleString('en-US', {
    minimumFractionDigits: safeDecimals,
    maximumFractionDigits: safeDecimals,
  })
  return `${prefix}${formatted}${suffix}`
}

/**
 * Extracts primary KPI metric, formatted display value, and secondary sub-metrics.
 */
export function buildKpiView(dataResult, styleConfig = {}) {
  const style = createDefaultStyleConfig('KPI', styleConfig)
  const { measures, all } = partitionColumns(dataResult?.columns)
  const rows = Array.isArray(dataResult?.rows) ? dataResult.rows : []
  const firstRow = rows[0] || null
  const metricCols = measures.length > 0 ? measures : all
  const primaryCol = metricCols[0] || null
  const prefix = style.kpiPrefix ?? ''
  const suffix = style.kpiSuffix ?? ''
  const decimals = style.kpiDecimals ?? 0

  const rawPrimary = firstRow && primaryCol ? firstRow[primaryCol.key] : null
  const numPrimary = toNumeric(rawPrimary)
  const primaryValue = numPrimary !== null ? numPrimary : rawPrimary

  const subMetrics = metricCols.slice(1).map(col => {
    const raw = firstRow ? firstRow[col.key] : null
    const num = toNumeric(raw)
    return {
      key: col.key,
      label: colLabel(col),
      value: num !== null ? num : raw,
      formattedValue: formatKpiNumber(raw, prefix, suffix, decimals),
    }
  })

  return {
    key: primaryCol?.key || null,
    label: colLabel(primaryCol) || '指标',
    value: primaryValue ?? null,
    formattedValue: formatKpiNumber(rawPrimary, prefix, suffix, decimals),
    hasData: firstRow !== null && rawPrimary !== null && rawPrimary !== undefined && rawPrimary !== '',
    subMetrics,
  }
}

/** Extracts normalized progress ratio and formatted display metadata for SVG liquid fill charts. */
export function buildLiquidView(dataResult, styleConfig = {}) {
  const style = createDefaultStyleConfig('LIQUID', styleConfig)
  const { measures, all } = partitionColumns(dataResult?.columns)
  const rows = Array.isArray(dataResult?.rows) ? dataResult.rows : []
  const firstRow = rows[0] || null
  const primaryCol = measures[0] || all[0] || null
  const raw = firstRow && primaryCol ? toNumeric(firstRow[primaryCol.key]) : null
  const configuredMax = Number(style.liquidMax)
  const max = Number.isFinite(configuredMax) && configuredMax > 0 ? configuredMax : 100
  const numeric = raw ?? 0
  const ratio = Math.max(0, Math.min(1, numeric / max))
  const percent = +(ratio * 100).toFixed(1)
  return {
    label: colLabel(primaryCol) || '完成率',
    value: raw,
    max,
    ratio,
    percent,
    formattedValue: raw === null ? '--' : `${percent}%`,
    hasData: raw !== null,
    shape: ['circle', 'rect', 'diamond'].includes(style.liquidShape) ? style.liquidShape : 'circle',
  }
}

/** Builds structured columns, rows, and animation parameters for auto-scrolling detail tables. */
export function buildScrollTableView(dataResult, styleConfig = {}) {
  const style = createDefaultStyleConfig('SCROLL_TABLE', styleConfig)
  const { all } = partitionColumns(dataResult?.columns)
  const rows = Array.isArray(dataResult?.rows) ? dataResult.rows : []
  const rowHeight = Math.max(24, Math.min(72, Number(style.scrollRowHeight) || 36))
  const speed = Math.max(8, Math.min(120, Number(style.scrollSpeed) || 28))
  const visibleRows = Math.max(2, Math.min(30, Number(style.scrollVisibleRows) || 6))
  return {
    columns: all.map(col => ({ key: col.key, label: colLabel(col), role: col.role })),
    rows,
    rowHeight,
    speed,
    visibleRows,
    showRowNumber: Boolean(style.showRowNumber),
  }
}

function normalizeConditionValues(values) {
  if (Array.isArray(values)) {
    return values
      .filter(v => v !== null && v !== undefined && String(v).trim() !== '')
      .map(v => String(v))
  }
  if (values !== null && values !== undefined && String(values).trim() !== '') {
    return [String(values)]
  }
  return []
}

function targetsChart(targetChartIds, chartId) {
  if (!Array.isArray(targetChartIds) || targetChartIds.length === 0) return true
  if (chartId === null || chartId === undefined) return false
  const target = String(chartId)
  return targetChartIds.some(id => String(id) === target)
}

function pushCondition(out, seen, field, operator, values) {
  const cleanField = typeof field === 'string' ? field.trim() : ''
  if (!cleanField) return
  const op = String(operator || 'EQ').trim().toUpperCase()
  const isUnary = op === 'IS_NULL' || op === 'IS_NOT_NULL'
  const cleanValues = isUnary ? [] : normalizeConditionValues(values)
  if (!isUnary && cleanValues.length === 0) return
  if (op === 'BETWEEN' && cleanValues.length < 2) return

  const sig = `${cleanField}\0${op}\0${cleanValues.join('\0')}`
  if (seen.has(sig)) return
  seen.add(sig)
  out.push({ field: cleanField, operator: op, values: cleanValues })
}

/**
 * Merges active dashboard FilterWidgets and chart linkage conditions targeted at `chartId`
 * into a `FilterCondition[]` list for `/api/bi/charts/data`.
 */
export function mergeChartFilters(filterWidgets = [], chartId, linkageState = null) {
  const merged = []
  const seen = new Set()

  if (Array.isArray(filterWidgets)) {
    for (const widget of filterWidgets) {
      if (!widget || widget.enabled === false || !widget.field) continue
      if (!targetsChart(widget.targetChartIds, chartId)) continue
      const rawValues = widget.values !== undefined ? widget.values : widget.value
      let op = widget.operator
      if (!op) {
        op = Array.isArray(rawValues) && rawValues.length > 1 ? 'IN' : 'EQ'
      }
      if ((op === 'IS_NULL' || op === 'IS_NOT_NULL') && widget.value === false) continue
      pushCondition(merged, seen, widget.field, op, rawValues)
    }
  }

  const collectLinkageEntry = entry => {
    if (!entry) return
    if (entry.sourceChartId != null && chartId != null && String(entry.sourceChartId) === String(chartId)) {
      return
    }
    const targetIds = Array.isArray(entry.targetChartIds)
      ? entry.targetChartIds
      : entry.targetChartId != null
        ? [entry.targetChartId]
        : null
    if (!targetsChart(targetIds, chartId)) return

    if (Array.isArray(entry.conditions)) {
      for (const cond of entry.conditions) {
        if (cond) pushCondition(merged, seen, cond.field, cond.operator, cond.values ?? cond.value)
      }
    } else if (entry.field) {
      pushCondition(merged, seen, entry.field, entry.operator, entry.values ?? entry.value)
    }
  }

  if (Array.isArray(linkageState)) {
    for (const entry of linkageState) collectLinkageEntry(entry)
  } else if (linkageState && typeof linkageState === 'object') {
    if (Array.isArray(linkageState.conditions) || linkageState.field) {
      collectLinkageEntry(linkageState)
    } else {
      for (const [key, value] of Object.entries(linkageState)) {
        if (Array.isArray(value)) {
          if (chartId != null && String(key) === String(chartId)) {
            for (const cond of value) {
              if (cond) pushCondition(merged, seen, cond.field, cond.operator, cond.values ?? cond.value)
            }
          }
        } else if (value && typeof value === 'object') {
          collectLinkageEntry({ sourceChartId: value.sourceChartId ?? key, ...value })
        }
      }
    }
  }

  return merged
}
