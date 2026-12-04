/** Original tech decoration catalog, text styling helpers, and showcase layout builder for BI screens. */

export const DECORATION_TYPES = Object.freeze({
  header: Object.freeze({
    type: 'header',
    label: '顶部标题栏',
    variants: Object.freeze([
      { id: 'bevel-glow', label: '斜切发光' },
      { id: 'wings', label: '双翼科技' },
      { id: 'trapezoid', label: '梯形霓虹' },
      { id: 'tech-corner', label: '折角机甲' },
      { id: 'gradient-bar', label: '渐变流光' },
      { id: 'minimal-line', label: '极简星线' },
    ]),
  }),
  'section-title': Object.freeze({
    type: 'section-title',
    label: '分区标题',
    variants: Object.freeze([
      { id: 'slash-line', label: '双斜杠底线' },
      { id: 'glow-bar', label: '发光竖条' },
      { id: 'tech-blocks', label: '科技方块' },
      { id: 'chevron', label: '脉冲箭头' },
      { id: 'gradient-pill', label: '渐变胶囊' },
    ]),
  }),
  'screen-border': Object.freeze({
    type: 'screen-border',
    label: '整屏边框',
    variants: Object.freeze([
      { id: 'tech-corners', label: '科技四角' },
      { id: 'side-rails', label: '侧翼护栏' },
      { id: 'top-bottom', label: '上下通栏' },
      { id: 'full-frame', label: '全包机甲' },
    ]),
  }),
  'kpi-badge': Object.freeze({
    type: 'kpi-badge',
    label: '指标标签',
    variants: Object.freeze([
      { id: 'hex', label: '六边形' },
      { id: 'arrow', label: '箭头标' },
      { id: 'chamfer', label: '切角牌' },
    ]),
  }),
  ring: Object.freeze({
    type: 'ring',
    label: '圆环装饰',
    variants: Object.freeze([
      { id: 'concentric-ticks', label: '同心刻度环' },
      { id: 'radar-sweep', label: '雷达扫描环' },
      { id: 'dual-orbit', label: '双轨能量环' },
    ]),
  }),
})

export const FONT_FAMILIES = Object.freeze([
  { id: '', label: '系统默认' },
  { id: 'ui-sans-serif, "PingFang SC", "Microsoft YaHei", sans-serif', label: '现代无衬线' },
  { id: '"DIN Alternate", "Roboto Mono", ui-monospace, monospace', label: '等宽数字' },
  { id: '"Source Han Sans SC", "Microsoft YaHei", "SimHei", sans-serif', label: '稳重黑体' },
  { id: '"STKaiti", "KaiTi", "Noto Serif SC", serif', label: '雅致衬线' },
])

export const DEFAULT_TEXT_STYLE = Object.freeze({
  fontFamily: '',
  fontWeight: 600,
  color: '',
  letterSpacing: 1,
  textAlign: 'left',
  textGlow: false,
})

export function isDecorationType(type) {
  return Boolean(type && DECORATION_TYPES[type])
}

export function defaultDecorationProps(type) {
  switch (type) {
    case 'header':
      return {
        variant: 'bevel-glow',
        text: '数据实时监控中心',
        subtitle: '',
        fontSize: 34,
        fontWeight: 700,
        letterSpacing: 6,
        textAlign: 'center',
        color: '',
        fontFamily: '',
        textGlow: true,
        accent: '',
        glow: 0.85,
        strokeWidth: 2,
        animate: true,
        animSpeed: 6,
      }
    case 'section-title':
      return {
        variant: 'slash-line',
        text: '核心指标概览',
        fontSize: 18,
        fontWeight: 600,
        letterSpacing: 1,
        textAlign: 'left',
        color: '',
        fontFamily: '',
        textGlow: true,
        accent: '',
        glow: 0.7,
        animate: true,
      }
    case 'screen-border':
      return {
        variant: 'full-frame',
        accent: '',
        strokeWidth: 2,
        glow: 0.8,
        animate: true,
        animSpeed: 8,
      }
    case 'kpi-badge':
      return {
        variant: 'hex',
        text: '实时订单数',
        value: '1,286',
        unit: '单',
        dataMode: 'static',
        datasetId: null,
        metricField: '',
        aggregation: 'SUM',
        decimals: 0,
        thousandsSep: true,
        fontSize: 16,
        valueSize: 30,
        fontWeight: 700,
        color: '',
        fontFamily: '',
        textGlow: true,
        accent: '',
        glow: 0.75,
        animate: true,
      }
    case 'ring':
      return {
        variant: 'concentric-ticks',
        text: '监控总量',
        value: '8,710,000',
        unit: '',
        dataMode: 'static',
        datasetId: null,
        metricField: '',
        aggregation: 'SUM',
        decimals: 0,
        thousandsSep: true,
        fontSize: 20,
        valueSize: 44,
        fontWeight: 700,
        color: '',
        fontFamily: '',
        textGlow: true,
        accent: '',
        glow: 0.9,
        strokeWidth: 2,
        animate: true,
        animSpeed: 18,
      }
    default:
      return {}
  }
}

/** Builds clean inline CSS typography styles for text and decoration title elements. */
export function buildTextStyle(item = {}) {
  const style = {}
  if (Number.isFinite(Number(item.fontSize))) style.fontSize = `${Number(item.fontSize)}px`
  if (item.fontWeight) style.fontWeight = Number(item.fontWeight)
  if (item.fontFamily) style.fontFamily = item.fontFamily
  if (item.color) style.color = item.color
  if (Number.isFinite(Number(item.letterSpacing))) style.letterSpacing = `${Number(item.letterSpacing)}px`
  if (item.textAlign) style.textAlign = item.textAlign
  if (item.textGlow) {
    const glowColor = item.accent || 'var(--bi-accent, #3ea8ff)'
    style.textShadow = `0 0 12px ${glowColor}, 0 0 2px ${glowColor}`
  }
  return style
}

/** Builds a scalar aggregation ChartQueryConfig for dynamic KPI-badge or Ring decoration components. */
export function buildDecorationQueryConfig(item) {
  if (!item || item.dataMode !== 'dataset' || !item.datasetId || !item.metricField) return null
  return {
    dimensions: [],
    seriesFields: [],
    measures: [
      {
        field: item.metricField,
        alias: item.metricField,
        aggregation: item.aggregation || 'SUM',
      },
    ],
    filters: [],
    sorts: [],
    drillFields: [],
    rawMode: false,
    limit: 1,
  }
}

/** Formats a numeric scalar returned by dataset aggregation according to decoration decimals and separator settings. */
export function formatDecorationNumericValue(rawVal, item = {}) {
  if (rawVal === null || rawVal === undefined || rawVal === '') return '0'
  const num = Number(rawVal)
  if (!Number.isFinite(num)) return String(rawVal)
  const rawDec = Number(item.decimals)
  const decimals = Number.isInteger(rawDec) && rawDec >= 0 && rawDec <= 6 ? rawDec : 0
  if (item.thousandsSep === false) {
    return num.toFixed(decimals)
  }
  return num.toLocaleString('en-US', {
    minimumFractionDigits: decimals,
    maximumFractionDigits: decimals,
  })
}

function defaultIdGenerator() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
}

/**
 * Generates an original 1920x1080-proportioned showcase layout demonstrating the
 * screen border, header banner, section titles, KPI badges, center ring, and framed panels.
 */
export function buildShowcasePageItems(config = { width: 1920, height: 1080 }, makeId = defaultIdGenerator) {
  const w = Math.max(320, Number(config?.width) || 1920)
  const h = Math.max(320, Number(config?.height) || 1080)
  const sx = w / 1920
  const sy = h / 1080
  const minScale = Math.min(sx, sy)

  const rect = (x, y, width, height) => ({
    x: Math.max(0, Math.min(w - 1, Math.round(x * sx))),
    y: Math.max(0, Math.min(h - 1, Math.round(y * sy))),
    width: Math.max(1, Math.min(w - Math.round(x * sx), Math.round(width * sx))),
    height: Math.max(1, Math.min(h - Math.round(y * sy), Math.round(height * sy))),
  })

  const makeDecoration = (type, name, bounds, overrides = {}) => ({
    id: makeId(),
    type,
    name,
    ...bounds,
    ...defaultDecorationProps(type),
    ...overrides,
  })

  const makeFrame = (name, frameId, bounds) => ({
    id: makeId(),
    type: 'frame',
    name,
    ...bounds,
    frameId,
    opacity: 1,
  })

  const fontScale = (px) => Math.max(10, Math.round(px * minScale))

  return [
    makeDecoration('screen-border', '全屏科技边框', { x: 0, y: 0, width: w, height: h }, { variant: 'full-frame' }),
    makeDecoration('header', '顶部监控标题栏', rect(0, 0, 1920, 96), {
      variant: 'bevel-glow',
      text: '全域数据运行监控中心',
      subtitle: 'REAL-TIME DATA OPERATIONS CENTER',
      fontSize: fontScale(34),
    }),
    makeFrame('左上分布区框', 'corner', rect(32, 112, 480, 430)),
    makeDecoration('section-title', '标题：品类分布概览', rect(48, 124, 448, 40), {
      variant: 'slash-line',
      text: '品类分布概览',
      fontSize: fontScale(18),
    }),
    makeFrame('左下明细区框', 'glow', rect(32, 562, 480, 484)),
    makeDecoration('section-title', '标题：实时明细监控', rect(48, 574, 448, 40), {
      variant: 'slash-line',
      text: '实时明细监控',
      fontSize: fontScale(18),
    }),
    makeDecoration('kpi-badge', '指标：今日订单量', rect(540, 132, 214, 116), {
      variant: 'hex',
      text: '今日订单量',
      value: '116',
      unit: '单',
      fontSize: fontScale(15),
      valueSize: fontScale(30),
    }),
    makeDecoration('kpi-badge', '指标：待交付数', rect(1166, 132, 214, 116), {
      variant: 'hex',
      text: '待交付数',
      value: '36',
      unit: '笔',
      fontSize: fontScale(15),
      valueSize: fontScale(30),
    }),
    makeDecoration('ring', '中心指标圆环', rect(770, 148, 380, 380), {
      variant: 'concentric-ticks',
      text: '核心指标总量',
      value: '8,710,000',
      unit: '',
      fontSize: fontScale(20),
      valueSize: fontScale(42),
    }),
    makeDecoration('kpi-badge', '指标：平均周期', rect(540, 452, 214, 116), {
      variant: 'hex',
      text: '平均周期',
      value: '11',
      unit: '天',
      fontSize: fontScale(15),
      valueSize: fontScale(30),
    }),
    makeDecoration('kpi-badge', '指标：综合合格率', rect(1166, 452, 214, 116), {
      variant: 'hex',
      text: '综合合格率',
      value: '95.34',
      unit: '%',
      fontSize: fontScale(15),
      valueSize: fontScale(30),
    }),
    makeFrame('中下趋势区框', 'notch', rect(536, 616, 848, 430)),
    makeDecoration('section-title', '标题：月度趋势分析', rect(552, 628, 816, 40), {
      variant: 'slash-line',
      text: '月度趋势分析',
      fontSize: fontScale(18),
    }),
    makeFrame('右上排行区框', 'corner', rect(1408, 112, 480, 430)),
    makeDecoration('section-title', '标题：节点效能排行', rect(1424, 124, 448, 40), {
      variant: 'slash-line',
      text: '节点效能排行',
      fontSize: fontScale(18),
    }),
    makeFrame('右下响应区框', 'glow', rect(1408, 562, 480, 484)),
    makeDecoration('section-title', '标题：平均响应周期', rect(1424, 574, 448, 40), {
      variant: 'slash-line',
      text: '平均响应周期',
      fontSize: fontScale(18),
    }),
  ]
}
