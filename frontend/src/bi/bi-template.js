/** Original BI template export, import, dataset-binding, and 10 built-in presets (zero DataEase assets). */

import { DEFAULT_CANVAS_STYLE, createDefaultQueryConfig, createDefaultStyleConfig } from './bi-chart-model.js'
import { defaultDecorationProps } from './bi-decoration-model.js'
import { BI_THEMES, normalizeThemeId } from './bi-theme.js'
import { defaultScreenConfig, newId, normalizeScreenConfig } from './bi-screen-model.js'

export const TEMPLATE_VERSION = 1

function deepClone(value) {
  return JSON.parse(JSON.stringify(value))
}

function stripQueryFields(queryConfig) {
  return createDefaultQueryConfig(deepClone(queryConfig || {}))
}

/**
 * Exports a saved dashboard or screen detail as a portable template JSON object
 * with dataset IDs stripped cleanly.
 */
export function exportTemplate(kind, detail) {
  if (!detail || typeof detail !== 'object') {
    throw new Error('导出失败：内容为空')
  }
  if (kind === 'dashboard') {
    const rawStyle = deepClone(detail.canvasStyle || { ...DEFAULT_CANVAS_STYLE })
    const themeId = normalizeThemeId(rawStyle.themeId ?? rawStyle.theme)
    const idMap = {}
    const charts = (detail.charts || []).map((c, idx) => {
      const key = `tpl_chart_${idx + 1}`
      if (c.id != null) idMap[String(c.id)] = key
      return {
        tempKey: key,
        name: c.name || `图表 ${idx + 1}`,
        chartType: c.chartType || 'BAR',
        datasetBinding: null,
        queryConfig: stripQueryFields(c.queryConfig),
        styleConfig: deepClone(c.styleConfig || {}),
      }
    })
    const layout = (Array.isArray(detail.layout) ? detail.layout : []).map((it, idx) => {
      const copy = deepClone(it)
      copy.i = copy.i || `w_${idx + 1}`
      if (copy.chartId != null) copy.chartId = idMap[String(copy.chartId)] ?? String(copy.chartId)
      if (copy.widget) {
        copy.widget.datasetId = null
        if (Array.isArray(copy.widget.targetChartIds)) {
          copy.widget.targetChartIds = copy.widget.targetChartIds.map(id => idMap[String(id)] ?? String(id))
        }
      }
      return copy
    })
    if (Array.isArray(rawStyle.linkages)) {
      rawStyle.linkages = rawStyle.linkages.map(l => ({
        sourceChartId: idMap[String(l.sourceChartId)] ?? String(l.sourceChartId),
        targetChartIds: (l.targetChartIds || []).map(id => idMap[String(id)] ?? String(id)),
      }))
    }
    return {
      version: TEMPLATE_VERSION,
      kind: 'dashboard',
      name: detail.name || '未命名仪表板模板',
      description: detail.description || '',
      themeId,
      canvasStyle: { ...rawStyle, themeId },
      layout,
      charts,
      exportedAt: new Date().toISOString(),
    }
  }

  if (kind === 'screen') {
    const cfg = normalizeScreenConfig(deepClone(detail.config || defaultScreenConfig()))
    const pages = (Array.isArray(detail.pages) ? detail.pages : []).map((p, pIdx) => ({
      id: p.id || `page_${pIdx + 1}`,
      name: p.name || `页面 ${pIdx + 1}`,
      guides: deepClone(p.guides || { x: [], y: [] }),
      items: (Array.isArray(p.items) ? p.items : []).map(it => {
        const copy = deepClone(it)
        if (copy.type === 'chart' && copy.chart) {
          copy.chart.id = null
          copy.chart.datasetId = null
          copy.chart.datasetBinding = null
        } else if (copy.type === 'filter' && copy.widget) {
          copy.widget.datasetId = null
        }
        return copy
      }),
    }))
    return {
      version: TEMPLATE_VERSION,
      kind: 'screen',
      name: detail.name || '未命名大屏模板',
      description: detail.description || '',
      themeId: cfg.themeId,
      config: cfg,
      pages,
      exportedAt: new Date().toISOString(),
    }
  }

  throw new Error(`不支持的模板类型: ${kind}`)
}

/** Parses and validates imported template JSON text. */
export function parseTemplateJson(rawText, expectedKind = null) {
  let obj
  try {
    obj = typeof rawText === 'string' ? JSON.parse(rawText) : deepClone(rawText)
  } catch {
    throw new Error('模板 JSON 格式无效，无法解析')
  }
  if (!obj || typeof obj !== 'object') throw new Error('模板内容必须是 JSON 对象')
  if (obj.version !== TEMPLATE_VERSION) {
    throw new Error(`模板版本不受支持（仅支持 v${TEMPLATE_VERSION}）`)
  }
  if (!['dashboard', 'screen'].includes(obj.kind)) {
    throw new Error('模板缺少有效的 kind 字段（dashboard/screen）')
  }
  if (expectedKind && obj.kind !== expectedKind) {
    throw new Error(`模板类型为「${obj.kind === 'screen' ? '数据大屏' : '仪表板'}」，与当前模块不匹配`)
  }
  if (!obj.name || typeof obj.name !== 'string') throw new Error('模板缺少名称')
  if (obj.kind === 'dashboard') {
    if (!Array.isArray(obj.layout)) throw new Error('仪表板模板缺少 layout 数组')
    if (!Array.isArray(obj.charts)) obj.charts = []
  } else {
    if (!obj.config || typeof obj.config !== 'object') throw new Error('大屏模板缺少 config 配置')
    if (!Array.isArray(obj.pages) || obj.pages.length === 0) throw new Error('大屏模板至少需要一个页面')
  }
  return obj
}

/** Binds a dataset ID to unbound template charts/filters and reports unmatched field names. */
export function bindTemplateDataset(template, datasetId, availableFields = []) {
  const copy = deepClone(template)
  const fieldSet = new Set(availableFields.filter(Boolean))
  const missing = new Set()
  let boundCount = 0

  const inspectQuery = qc => {
    if (!fieldSet.size || !qc) return
    for (const d of qc.dimensions || []) if (d.field && !fieldSet.has(d.field)) missing.add(d.field)
    for (const s of qc.seriesFields || []) if (s.field && !fieldSet.has(s.field)) missing.add(s.field)
    for (const m of qc.measures || []) if (m.field && !fieldSet.has(m.field)) missing.add(m.field)
  }

  if (copy.kind === 'dashboard') {
    for (const c of copy.charts || []) {
      c.datasetId = datasetId ?? null
      boundCount++
      inspectQuery(c.queryConfig)
    }
    for (const it of copy.layout || []) {
      if (it.widget) {
        it.widget.datasetId = datasetId ?? null
        if (fieldSet.size && it.widget.field && !fieldSet.has(it.widget.field)) missing.add(it.widget.field)
      }
    }
  } else {
    for (const p of copy.pages || []) {
      for (const it of p.items || []) {
        if (it.type === 'chart' && it.chart) {
          it.chart.datasetId = datasetId ?? null
          boundCount++
          inspectQuery(it.chart.queryConfig)
        } else if (it.type === 'filter' && it.widget) {
          it.widget.datasetId = datasetId ?? null
          if (fieldSet.size && it.widget.field && !fieldSet.has(it.widget.field)) missing.add(it.widget.field)
        }
      }
    }
  }
  return { template: copy, boundCount, missingFields: [...missing] }
}

/** Rebuilds fresh IDs for creating a screen from a template. */
export function instantiateScreenFromTemplate(template, customName) {
  const cfg = normalizeScreenConfig(deepClone(template.config || defaultScreenConfig()))
  const pages = (template.pages || []).map((p, idx) => ({
    id: newId(),
    name: p.name || `页面 ${idx + 1}`,
    guides: deepClone(p.guides || { x: [], y: [] }),
    items: (p.items || []).map(it => ({ ...deepClone(it), id: newId() })),
  }))
  return {
    name: customName || template.name,
    description: template.description || '',
    config: cfg,
    pages,
  }
}

// ============================================================
// 10 Original Built-in Templates (5 Dashboards + 5 Screens)
// ============================================================

function makeDashboardPreset(id, name, description, themeId, frameId, textBlocks) {
  const th = BI_THEMES[themeId]
  return {
    id,
    version: TEMPLATE_VERSION,
    kind: 'dashboard',
    name,
    description,
    themeId,
    previewPalette: th.palette.slice(0, 4),
    previewBg: th.canvasBackground,
    canvasStyle: {
      themeId,
      theme: th.chartDark ? 'dark' : 'light',
      frameId,
      background: { mode: 'theme' },
      colNum: 12,
      rowHeight: 36,
      linkages: [],
    },
    charts: [],
    layout: textBlocks.map((b, idx) => ({
      i: `tb_${idx + 1}`,
      x: b.x,
      y: b.y,
      w: b.w,
      h: b.h,
      type: 'text',
      chartId: null,
      widget: null,
      text: b.text,
    })),
  }
}

function makeScreenItem(type, bounds, overrides = {}) {
  return {
    id: newId(),
    type,
    name: overrides.name || type,
    ...bounds,
    ...defaultDecorationProps(type),
    ...overrides,
  }
}

function makeScreenPreset({ id, name, description, themeId, frameId, headerVariant, headerTitle, subtitle, borderVariant, ringVariant, kpis, panels }) {
  const th = BI_THEMES[themeId]
  const items = [
    makeScreenItem('screen-border', { x: 0, y: 0, width: 1920, height: 1080 }, { name: '全屏科技边框', variant: borderVariant }),
    makeScreenItem('header', { x: 0, y: 0, width: 1920, height: 96 }, {
      name: '顶部监控标题',
      variant: headerVariant,
      text: headerTitle,
      subtitle,
    }),
    makeScreenItem('clock', { x: 1540, y: 26, width: 340, height: 44 }, {
      name: '实时时钟',
      format: 'YYYY-MM-DD HH:mm:ss',
      showWeekday: true,
      fontSize: 20,
      fontWeight: 600,
      letterSpacing: 1,
      textAlign: 'right',
      color: '',
      textGlow: true,
    }),
    makeScreenItem('ring', { x: 770, y: 148, width: 380, height: 380 }, {
      name: '中心核心指标环',
      variant: ringVariant,
      text: kpis.centerTitle,
      value: kpis.centerValue,
      unit: kpis.centerUnit || '',
      fontSize: 20,
      valueSize: 42,
    }),
  ]

  const badgeCoords = [
    { x: 540, y: 132, width: 214, height: 116 },
    { x: 1166, y: 132, width: 214, height: 116 },
    { x: 540, y: 452, width: 214, height: 116 },
    { x: 1166, y: 452, width: 214, height: 116 },
  ]
  kpis.items.forEach((k, idx) => {
    items.push(makeScreenItem('kpi-badge', badgeCoords[idx], {
      name: `指标：${k.label}`,
      variant: k.variant || 'hex',
      text: k.label,
      value: k.value,
      unit: k.unit || '',
      fontSize: 15,
      valueSize: 30,
    }))
  })

  panels.forEach(p => {
    items.push({
      id: newId(),
      type: 'frame',
      name: `区域：${p.title}`,
      x: p.x,
      y: p.y,
      width: p.width,
      height: p.height,
      frameId: p.frameId || frameId,
      opacity: 1,
    })
    items.push(makeScreenItem('section-title', { x: p.x + 16, y: p.y + 12, width: p.width - 32, height: 40 }, {
      name: `标题：${p.title}`,
      variant: p.titleVariant || 'slash-line',
      text: p.title,
      fontSize: 18,
    }))
  })

  return {
    id,
    version: TEMPLATE_VERSION,
    kind: 'screen',
    name,
    description,
    themeId,
    previewPalette: th.palette.slice(0, 4),
    previewBg: th.canvasBackground,
    config: {
      width: 1920,
      height: 1080,
      themeId,
      frameId,
      background: { mode: 'theme' },
      carouselSeconds: 0,
      refreshSeconds: 60,
      enableLinkage: true,
    },
    pages: [{ id: newId(), name: '主监控页', guides: { x: [], y: [] }, items }],
  }
}

export const BUILTIN_TEMPLATES = Object.freeze([
  // 5 Dashboard Templates
  makeDashboardPreset('dash-ops-executive', '企业经营概览看板', '浅色商务白主题，适合日/月度核心营收与增长分析', 'business-white', 'plain', [
    { x: 0, y: 0, w: 12, h: 2, text: '【企业经营概览】请点击顶部「编辑」后「添加图表」绑定您的业务数据集' },
    { x: 0, y: 2, w: 3, h: 4, text: '核心指标 1（可替换为 KPI 指标卡）' },
    { x: 3, y: 2, w: 3, h: 4, text: '核心指标 2（可替换为 KPI 指标卡）' },
    { x: 6, y: 2, w: 3, h: 4, text: '核心指标 3（可替换为 KPI 指标卡）' },
    { x: 9, y: 2, w: 3, h: 4, text: '核心指标 4（可替换为 KPI 指标卡）' },
    { x: 0, y: 6, w: 8, h: 8, text: '月度趋势对比区（建议添加双轴图或折线图）' },
    { x: 8, y: 6, w: 4, h: 8, text: '结构占比区（建议添加环形图或柱状图）' },
  ]),
  makeDashboardPreset('dash-sales-funnel', '销售转化分析看板', '暖阳橙渐变风格，突出线索漏斗、区域贡献与客户筛选', 'warm-orange', 'plain', [
    { x: 0, y: 0, w: 12, h: 2, text: '【销售转化分析】建议添加 1 个时间/区域过滤组件作用于下方全页图表' },
    { x: 0, y: 2, w: 5, h: 9, text: '商机转化漏斗区（建议添加漏斗图）' },
    { x: 5, y: 2, w: 7, h: 9, text: '区域业绩排行区（建议添加条形图）' },
  ]),
  makeDashboardPreset('dash-supply-chain', '供应链仓储分析', '清新绿柔和圆角卡片，用于入库、出库与周转明细洞察', 'fresh-green', 'plain', [
    { x: 0, y: 0, w: 6, h: 8, text: '品类库存分布（建议添加堆叠柱状图）' },
    { x: 6, y: 0, w: 6, h: 8, text: '多维库存透视（建议添加 @antv/s2 透视表）' },
    { x: 0, y: 8, w: 12, h: 8, text: '仓库出入库明细流水（建议添加明细表）' },
  ]),
  makeDashboardPreset('dash-quality-monitor', '质量与服务评估看板', '极简灰高精度排版，用于多维雷达评分与告警率监控', 'minimal-gray', 'plain', [
    { x: 0, y: 0, w: 4, h: 8, text: '综合达标率（建议添加仪表盘）' },
    { x: 4, y: 0, w: 4, h: 8, text: '分项指标雷达（建议添加雷达图）' },
    { x: 8, y: 0, w: 4, h: 8, text: '异常分布散点（建议添加散点图）' },
    { x: 0, y: 8, w: 12, h: 7, text: '近 30 日质检趋势（建议添加面积图）' },
  ]),
  makeDashboardPreset('dash-dark-command', '夜间实时运维看板', '深空蓝主题 + 发光描边卡片，适合值班大屏日常巡检', 'deep-space', 'glow', [
    { x: 0, y: 0, w: 12, h: 2, text: '【夜间运维监控台】深色高对比护眼视图' },
    { x: 0, y: 2, w: 6, h: 8, text: '任务吞吐与耗时趋势（建议添加双轴图）' },
    { x: 6, y: 2, w: 6, h: 8, text: '节点资源占用对比（建议添加柱状图）' },
  ]),

  // 5 Screen Templates (1920x1080 Tech Layouts)
  makeScreenPreset({
    id: 'screen-ops-center',
    name: '全域数据运行监控大屏',
    description: '深空蓝科技指挥中心布局，含斜切标题栏、核心圆环、四角外框及实时时钟',
    themeId: 'deep-space',
    frameId: 'corner',
    headerVariant: 'bevel-glow',
    headerTitle: '全域数据运行监控中心',
    subtitle: 'REAL-TIME DATA OPERATIONS CENTER',
    borderVariant: 'full-frame',
    ringVariant: 'concentric-ticks',
    kpis: {
      centerTitle: '累计接入总量',
      centerValue: '8,710,000',
      items: [
        { label: '今日订单数', value: '116', unit: '单', variant: 'hex' },
        { label: '待交付任务', value: '36', unit: '项', variant: 'hex' },
        { label: '平均响应周期', value: '11', unit: '天', variant: 'hex' },
        { label: '综合合格率', value: '95.34', unit: '%', variant: 'hex' },
      ],
    },
    panels: [
      { title: '品类分布概览', x: 32, y: 112, width: 480, height: 430, frameId: 'corner', titleVariant: 'slash-line' },
      { title: '实时明细流水', x: 32, y: 562, width: 480, height: 484, frameId: 'glow', titleVariant: 'slash-line' },
      { title: '月度运行趋势', x: 536, y: 616, width: 848, height: 430, frameId: 'notch', titleVariant: 'slash-line' },
      { title: '节点效能排行', x: 1408, y: 112, width: 480, height: 430, frameId: 'corner', titleVariant: 'slash-line' },
      { title: '平均处理周期', x: 1408, y: 562, width: 480, height: 484, frameId: 'glow', titleVariant: 'slash-line' },
    ],
  }),
  makeScreenPreset({
    id: 'screen-tech-supply',
    name: '智能供应链指挥大屏',
    description: '科技青荧光色调，搭配双翼标题栏与脉冲箭头指标，适合采购与库存展厅',
    themeId: 'tech-cyan',
    frameId: 'glow',
    headerVariant: 'wings',
    headerTitle: '供应链智慧协同驾驶舱',
    subtitle: 'SUPPLY CHAIN COMMAND SYSTEM',
    borderVariant: 'tech-corners',
    ringVariant: 'dual-orbit',
    kpis: {
      centerTitle: '年度采购总额',
      centerValue: '14,820',
      centerUnit: '万元',
      items: [
        { label: '活跃供应商', value: '248', unit: '家', variant: 'arrow' },
        { label: '准时交付率', value: '97.8', unit: '%', variant: 'arrow' },
        { label: '在途批次', value: '64', unit: '批', variant: 'arrow' },
        { label: '库存周转', value: '18.4', unit: '天', variant: 'arrow' },
      ],
    },
    panels: [
      { title: '物料采购结构', x: 32, y: 112, width: 480, height: 430, frameId: 'glow', titleVariant: 'chevron' },
      { title: '待验收清单', x: 32, y: 562, width: 480, height: 484, frameId: 'corner', titleVariant: 'chevron' },
      { title: '近十二月履约趋势', x: 536, y: 616, width: 848, height: 430, frameId: 'glass', titleVariant: 'chevron' },
      { title: '供应商评分 TOP10', x: 1408, y: 112, width: 480, height: 430, frameId: 'glow', titleVariant: 'chevron' },
      { title: '区域仓库产能', x: 1408, y: 562, width: 480, height: 484, frameId: 'corner', titleVariant: 'chevron' },
    ],
  }),
  makeScreenPreset({
    id: 'screen-night-risk',
    name: '实时风控与态势大屏',
    description: '暗夜紫渐变 + 雷达扫描圆环与梯形霓虹标题，适合安全与异常监控场景',
    themeId: 'night-violet',
    frameId: 'notch',
    headerVariant: 'trapezoid',
    headerTitle: '数字资产安全态势感知',
    subtitle: 'SECURITY & RISK SITUATION',
    borderVariant: 'side-rails',
    ringVariant: 'radar-sweep',
    kpis: {
      centerTitle: '累计校验事件',
      centerValue: '3,940,512',
      items: [
        { label: '高危拦截', value: '12', unit: '次', variant: 'chamfer' },
        { label: '风险告警', value: '47', unit: '条', variant: 'chamfer' },
        { label: '阻断率', value: '99.6', unit: '%', variant: 'chamfer' },
        { label: '合规规则数', value: '320', unit: '条', variant: 'chamfer' },
      ],
    },
    panels: [
      { title: '告警级别分布', x: 32, y: 112, width: 480, height: 430, frameId: 'notch', titleVariant: 'glow-bar' },
      { title: '最新拦截记录', x: 32, y: 562, width: 480, height: 484, frameId: 'glow', titleVariant: 'glow-bar' },
      { title: '24 小时风险波形', x: 536, y: 616, width: 848, height: 430, frameId: 'corner', titleVariant: 'glow-bar' },
      { title: '重点系统暴露面', x: 1408, y: 112, width: 480, height: 430, frameId: 'notch', titleVariant: 'glow-bar' },
      { title: '规则命中排行', x: 1408, y: 562, width: 480, height: 484, frameId: 'glow', titleVariant: 'glow-bar' },
    ],
  }),
  makeScreenPreset({
    id: 'screen-gold-finance',
    name: '黑金财务经营驾驶舱',
    description: '石墨金沉稳高端视觉，搭配折角机甲标题与上下通栏边框，适合管理层汇报',
    themeId: 'graphite-gold',
    frameId: 'double',
    headerVariant: 'tech-corner',
    headerTitle: '集团财务经营驾驶舱',
    subtitle: 'EXECUTIVE FINANCE DASHBOARD',
    borderVariant: 'top-bottom',
    ringVariant: 'concentric-ticks',
    kpis: {
      centerTitle: '本年累计营收',
      centerValue: '62,480',
      centerUnit: '万元',
      items: [
        { label: '毛利率', value: '38.6', unit: '%', variant: 'chamfer' },
        { label: '回款达成率', value: '94.2', unit: '%', variant: 'chamfer' },
        { label: '现金储备', value: '18,900', unit: '万', variant: 'chamfer' },
        { label: '同比增速', value: '+16.4', unit: '%', variant: 'chamfer' },
      ],
    },
    panels: [
      { title: '业务板块营收贡献', x: 32, y: 112, width: 480, height: 430, frameId: 'double', titleVariant: 'tech-blocks' },
      { title: '费用科目构成', x: 32, y: 562, width: 480, height: 484, frameId: 'corner', titleVariant: 'tech-blocks' },
      { title: '季度利润增长曲线', x: 536, y: 616, width: 848, height: 430, frameId: 'titlebar', titleVariant: 'tech-blocks' },
      { title: '区域回款进度', x: 1408, y: 112, width: 480, height: 430, frameId: 'double', titleVariant: 'tech-blocks' },
      { title: '重点项目 ROI', x: 1408, y: 562, width: 480, height: 484, frameId: 'corner', titleVariant: 'tech-blocks' },
    ],
  }),
  makeScreenPreset({
    id: 'screen-daylight-hall',
    name: '园区服务政务大厅屏',
    description: '商务白明亮清晰风格，适合办公大厅公共展示与日常服务排队/办结监督',
    themeId: 'business-white',
    frameId: 'plain',
    headerVariant: 'gradient-bar',
    headerTitle: '数据服务运行公示大屏',
    subtitle: 'PUBLIC DATA SERVICE PORTAL',
    borderVariant: 'tech-corners',
    ringVariant: 'dual-orbit',
    kpis: {
      centerTitle: '累计开放服务调用',
      centerValue: '1,248,600',
      items: [
        { label: '今日调用量', value: '8,420', unit: '次', variant: 'hex' },
        { label: '在线 API', value: '186', unit: '个', variant: 'hex' },
        { label: '平均耗时', value: '32', unit: 'ms', variant: 'hex' },
        { label: '可用性', value: '99.98', unit: '%', variant: 'hex' },
      ],
    },
    panels: [
      { title: '调用方部门分布', x: 32, y: 112, width: 480, height: 430, frameId: 'plain', titleVariant: 'gradient-pill' },
      { title: '高频服务清单', x: 32, y: 562, width: 480, height: 484, frameId: 'plain', titleVariant: 'gradient-pill' },
      { title: '近 7 日调用量变化', x: 536, y: 616, width: 848, height: 430, frameId: 'plain', titleVariant: 'gradient-pill' },
      { title: '热门接口 TOP10', x: 1408, y: 112, width: 480, height: 430, frameId: 'plain', titleVariant: 'gradient-pill' },
      { title: '服务空间配额使用', x: 1408, y: 562, width: 480, height: 484, frameId: 'plain', titleVariant: 'gradient-pill' },
    ],
  }),
])
