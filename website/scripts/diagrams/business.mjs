// 业务架构图：各业务域为泳道，节点是功能能力，箭头表示模块内流程与跨模块数据联动
// 运行：npm run diagrams（输出 docs/public/images/arch/business.png）
import { fileURLToPath } from 'node:url'
import { icon, render, FONT } from './lib.mjs'

const LEFT = 160 // 泳道标题列宽
const COL = 180 // 每列宽度
const COLS = 6
const ROW = 136 // 单行泳道高度
const GAP = 34 // 泳道间距（跨泳道连线走廊）
const PAD = 72
const TITLE_H = 74
const LEGEND_H = 44
const WIDTH = LEFT + COL * COLS + PAD

/** 泳道定义：nodes 为 [列, 名称, 图标] */
const LANES = [
  { key: 'system', name: '系统管理', icon: 'SettingOutlined', nodes: [
    [0, '部门管理', 'ApartmentOutlined'],
    [1, '角色管理', 'TeamOutlined'],
    [2, '用户管理', 'UserOutlined'],
    [3, '菜单管理', 'MenuOutlined'],
    [4, '权限管理', 'SafetyCertificateOutlined'],
    [5, '审计记录', 'AuditOutlined']
  ] },
  { key: 'assets', name: '数据资产', icon: 'DatabaseOutlined', nodes: [
    [0, '驱动管理', 'AppstoreAddOutlined'],
    [1, '数据源', 'DatabaseOutlined'],
    [2, '数据字典', 'BookOutlined'],
    [3, '数据对象', 'TableOutlined'],
    [4, '主数据', 'ClusterOutlined'],
    [5, '数据预览', 'EyeOutlined']
  ] },
  { key: 'processing', name: '数据处理', icon: 'PartitionOutlined', nodes: [
    [0, '任务目录', 'FolderOutlined'],
    [1, '编排画布', 'BranchesOutlined'],
    [2, '校验发布', 'FileDoneOutlined'],
    [3, '定时计划', 'ScheduleOutlined'],
    [4, '执行监控', 'MonitorOutlined'],
    [5, '增量轮询', 'SyncOutlined']
  ] },
  { key: 'service', name: '数据服务', icon: 'ApiOutlined', nodes: [
    [0, '服务定义', 'ApiOutlined'],
    [1, '草稿调试', 'BugOutlined'],
    [2, '发布与文档', 'FileTextOutlined'],
    [3, '服务空间', 'AppstoreOutlined'],
    [4, '密钥与授权', 'KeyOutlined'],
    [5, '网关与限流', 'CloudServerOutlined']
  ] },
  { key: 'bi', name: 'BI 分析', icon: 'BarChartOutlined', nodes: [
    [0, 'BI 数据集', 'FundOutlined'],
    [1, '计算字段', 'CalculatorOutlined'],
    [2, '图表配置', 'PieChartOutlined'],
    [3, '仪表板', 'DashboardOutlined'],
    [4, '数据大屏', 'FundProjectionScreenOutlined'],
    [5, '公开分享', 'ShareAltOutlined']
  ] },
  { key: 'askdata', name: '智能问数', icon: 'RobotOutlined', nodes: [
    [0, '模型管理', 'ControlOutlined'],
    [1, '知识库', 'ReadOutlined'],
    [2, '向量召回', 'RadarChartOutlined'],
    [3, '流式问数', 'MessageOutlined'],
    [4, '图表结论', 'LineChartOutlined'],
    [5, '问答日志', 'HistoryOutlined']
  ] }
]

// 计算泳道与节点坐标
let y = TITLE_H
const laneMap = {}
const nodes = {}
for (const l of LANES) {
  l.top = y
  l.height = ROW
  laneMap[l.key] = l
  for (const [col, name, ic] of l.nodes) {
    const cx = LEFT + col * COL + COL / 2
    const tileTop = l.top + 26
    nodes[`${l.key}.${name}`] = {
      key: l.key,
      name,
      icon: ic,
      col,
      cx,
      tileTop,
      cy: tileTop + 26,
      top: tileTop,
      bottom: tileTop + 52,
      left: cx - 26,
      right: cx + 26,
      labelBottom: tileTop + 92
    }
  }
  y += l.height + GAP
}
const HEIGHT = y - GAP + LEGEND_H

const N = (id) => {
  const n = nodes[id]
  if (!n) throw new Error(`节点不存在：${id}`)
  return n
}
const gapY = (i, offset = 0) => LANES[i].top + LANES[i].height + GAP / 2 + offset

// 模块内蓝色虚线流程
const FLOWS = [
  ['system', '部门管理', '角色管理'],
  ['system', '角色管理', '用户管理'],
  ['system', '用户管理', '菜单管理'],
  ['system', '菜单管理', '权限管理'],
  ['system', '权限管理', '审计记录'],

  ['assets', '驱动管理', '数据源'],
  ['assets', '数据源', '数据字典'],
  ['assets', '数据字典', '数据对象'],
  ['assets', '数据对象', '主数据'],
  ['assets', '主数据', '数据预览'],

  ['processing', '任务目录', '编排画布'],
  ['processing', '编排画布', '校验发布'],
  ['processing', '校验发布', '定时计划'],
  ['processing', '定时计划', '执行监控'],
  ['processing', '执行监控', '增量轮询'],

  ['service', '服务定义', '草稿调试'],
  ['service', '草稿调试', '发布与文档'],
  ['service', '发布与文档', '服务空间'],
  ['service', '服务空间', '密钥与授权'],
  ['service', '密钥与授权', '网关与限流'],

  ['bi', 'BI 数据集', '计算字段'],
  ['bi', '计算字段', '图表配置'],
  ['bi', '图表配置', '仪表板'],
  ['bi', '仪表板', '数据大屏'],
  ['bi', '数据大屏', '公开分享'],

  ['askdata', '模型管理', '知识库'],
  ['askdata', '知识库', '向量召回'],
  ['askdata', '向量召回', '流式问数'],
  ['askdata', '流式问数', '图表结论'],
  ['askdata', '图表结论', '问答日志']
]

// 跨模块灰色虚线联动（走泳道间距与左右空白走廊，避免穿过节点图标）
const LINKS = []
const addLink = (...pts) => LINKS.push(pts)

// 1. 数据资产.数据源 → 数据处理.编排画布（同列直连）
{
  const s = N('assets.数据源'), t = N('processing.编排画布')
  addLink([s.cx, s.labelBottom], [t.cx, t.top])
}
// 2. 数据资产.数据对象 → 数据服务.服务定义（走 col0/col1 之间空白走廊 x=340）
{
  const s = N('assets.数据对象'), t = N('service.服务定义')
  addLink([s.cx, s.labelBottom], [s.cx, gapY(1, -4)], [340, gapY(1, -4)], [340, gapY(2, -4)], [t.cx + 10, gapY(2, -4)], [t.cx + 10, t.top])
}
// 3. 数据资产.数据源 → BI 分析.BI 数据集（走左侧空白走廊 x=166）
{
  const s = N('assets.数据源'), t = N('bi.BI 数据集')
  addLink([s.cx - 12, s.labelBottom], [s.cx - 12, gapY(1, 6)], [166, gapY(1, 6)], [166, gapY(3, -5)], [t.cx - 12, gapY(3, -5)], [t.cx - 12, t.top])
}
// 4. 数据处理.执行监控 → BI 分析.BI 数据集（走右侧空白走廊 x=1242）
{
  const s = N('processing.执行监控'), t = N('bi.BI 数据集')
  addLink([s.cx, s.labelBottom], [s.cx, gapY(2, 6)], [1242, gapY(2, 6)], [1242, gapY(3, 6)], [t.cx + 12, gapY(3, 6)], [t.cx + 12, t.top])
}
// 5. BI 分析.BI 数据集 → 智能问数.流式问数（走泳道间距 gapY(4)）
{
  const s = N('bi.BI 数据集'), t = N('askdata.流式问数')
  addLink([s.cx, s.labelBottom], [s.cx, gapY(4, 0)], [t.cx, gapY(4, 0)], [t.cx, t.top])
}
// 6. 系统管理.权限管理 → 数据服务.密钥与授权（走右侧外走廊 x=1260）
{
  const s = N('system.权限管理'), t = N('service.密钥与授权')
  addLink([s.cx, s.labelBottom], [s.cx, gapY(0, 0)], [1260, gapY(0, 0)], [1260, gapY(2, -7)], [t.cx, gapY(2, -7)], [t.cx, t.top])
}

const toPath = (pts) => 'M' + pts.map(([x, py]) => `${x} ${py}`).join(' L')

const arrowsSvg = FLOWS.map(([k, a, b]) => {
  const s = N(`${k}.${a}`), t = N(`${k}.${b}`)
  return `<path d="${toPath([[s.right + 4, s.cy], [t.left - 8, t.cy]])}" class="flow" marker-end="url(#blue)"/>`
}).join('')

const linksSvg = LINKS.map((pts) => {
  const last = pts.at(-1), prev = pts.at(-2)
  const dx = Math.sign(last[0] - prev[0])
  const dy = Math.sign(last[1] - prev[1])
  const trimmed = pts.slice(0, -1).concat([[last[0] - dx * 6, last[1] - dy * 6]])
  return `<path d="${toPath(trimmed)}" class="link" marker-end="url(#gray)"/>`
}).join('')

const laneHtml = LANES.map((l) => `
  <div class="lane" style="top:${l.top}px;height:${l.height}px"></div>
  <div class="lane-title" style="top:${l.top + l.height / 2 - 46}px">
    <div class="lane-icon">${icon(l.icon, 28, '#1677ff')}</div>
    <div class="lane-name">${l.name}</div>
  </div>`).join('')

const nodeHtml = Object.values(nodes).map((n) => `
  <div class="node" style="left:${n.cx - 60}px;top:${n.tileTop}px">
    <div class="tile">${icon(n.icon, 25)}</div>
    <div class="base"></div>
    <div class="label">${n.name}</div>
  </div>`).join('')

const html = `<!doctype html><html><head><meta charset="utf-8"><style>
  * { box-sizing: border-box; margin: 0; }
  body { background: #fff; font-family: ${FONT}; }
  #canvas { position: relative; width: ${WIDTH}px; height: ${HEIGHT}px; background: #fff; }
  .header { position: absolute; left: 28px; top: 20px; right: 28px; display: flex; align-items: baseline; justify-content: space-between; }
  .header h1 { font-size: 22px; font-weight: 700; color: #1f2937; letter-spacing: .5px; }
  .header span { font-size: 13px; color: #6b7280; }
  .lane { position: absolute; left: ${LEFT - 12}px; right: 24px; background: #f6f8fb; border-radius: 12px; }
  .lane-title { position: absolute; left: 0; width: ${LEFT - 24}px; display: flex; flex-direction: column; align-items: center; gap: 9px; }
  .lane-icon { width: 58px; height: 58px; border-radius: 16px; display: grid; place-items: center; background: linear-gradient(145deg, #e8f1ff, #d4e5ff); box-shadow: 0 6px 14px rgba(22, 119, 255, .16); }
  .lane-name { font-size: 15px; font-weight: 600; color: #1f2937; }
  .node { position: absolute; width: 120px; display: flex; flex-direction: column; align-items: center; z-index: 2; }
  .tile { position: relative; z-index: 2; width: 52px; height: 52px; border-radius: 14px; display: grid; place-items: center; background: linear-gradient(145deg, #4b9bff, #1668e8); box-shadow: 0 8px 16px rgba(22, 104, 232, .26); }
  .base { width: 68px; height: 15px; margin-top: -7px; border-radius: 50%; background: radial-gradient(ellipse at center, #dce3ec 0%, #edf1f6 62%, rgba(237,241,246,0) 74%); }
  .label { margin-top: 6px; font-size: 13.5px; color: #374151; font-weight: 500; white-space: nowrap; }
  svg.lines { position: absolute; inset: 0; z-index: 1; }
  .flow { fill: none; stroke: #5b9dff; stroke-width: 1.7; stroke-dasharray: 5 4; }
  .link { fill: none; stroke: #9aa5b4; stroke-width: 1.5; stroke-dasharray: 5 4; }
  .legend { position: absolute; right: 28px; bottom: 12px; font-size: 12.5px; color: #6b7280; display: flex; gap: 26px; }
  .legend span { display: flex; align-items: center; gap: 8px; }
  .legend i { display: inline-block; width: 32px; border-top: 2px dashed; }
  .legend .l-flow { border-color: #5b9dff; }
  .legend .l-link { border-color: #9aa5b4; }
</style></head><body>
<div id="canvas">
  <div class="header">
    <h1>数据治理平台 · 业务架构图</h1>
    <span>6 大核心业务域 · 端到端数据资产纳管、加工、服务与智能消费闭环</span>
  </div>
  ${laneHtml}
  <svg class="lines" width="${WIDTH}" height="${HEIGHT}">
    <defs>
      <marker id="blue" viewBox="0 0 10 10" refX="7" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0 0 L10 5 L0 10 z" fill="#5b9dff"/></marker>
      <marker id="gray" viewBox="0 0 10 10" refX="7" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0 0 L10 5 L0 10 z" fill="#9aa5b4"/></marker>
    </defs>
    ${linksSvg}${arrowsSvg}
  </svg>
  ${nodeHtml}
  <div class="legend">
    <span><i class="l-flow"></i>模块内业务流程</span>
    <span><i class="l-link"></i>跨模块数据与能力联动（资产引用、加工输出、服务发布、BI 与 AI 消费）</span>
  </div>
</div></body></html>`

const out = fileURLToPath(new URL('../../docs/public/images/arch/business.png', import.meta.url))
await render(html, out)
