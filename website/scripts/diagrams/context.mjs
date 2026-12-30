// 系统上下文图：与业务架构图保持一致的视觉风格（圆角分区、蓝色渐变图标瓷砖、地面柔影、虚线正交连线）
// 运行：npm run diagrams（输出 docs/public/images/arch/context.png）
import { fileURLToPath } from 'node:url'
import { icon, render, FONT } from './lib.mjs'

const WIDTH = 1280
const HEIGHT = 632

const tileNode = ({ x, y, size = 50, iconName, iconSize = 24, title, sub, width = 200, focal = false }) => `
  <div class="node${focal ? ' focal' : ''}" style="left:${x - width / 2}px;top:${y - size / 2}px;width:${width}px">
    <div class="tile" style="width:${size}px;height:${size}px;border-radius:${focal ? 16 : 14}px">${icon(iconName, iconSize)}</div>
    <div class="base" style="width:${size + 18}px"></div>
    <div class="label">${title}</div>
    ${sub ? `<div class="sub">${sub}</div>` : ''}
  </div>`

const pill = (x, y, text) => `<div class="pill" style="left:${x}px;top:${y}px">${text}</div>`

// 关键坐标
const P_USER = { x: 332, y: 204, r: 25 }
const P_CALLER = { x: 118, y: 408, r: 25 }
const P_GW = { x: 332, y: 408, r: 25 }
const P_CORE = { x: 640, y: 306, r: 32 }

const R_CX = 1122
const R_META = { x: R_CX, y: 146, r: 23 }
const R_BIZ = { x: R_CX, y: 258, r: 23 }
const R_HTTP = { x: R_CX, y: 370, r: 23 }
const R_LLM = { x: R_CX, y: 482, r: 23 }

const toPath = (pts) => 'M' + pts.map(([x, y]) => `${x} ${y}`).join(' L')

const inboundLines = [
  // 服务空间调用方 → 数据服务网关
  toPath([[P_CALLER.x + P_CALLER.r + 4, P_CALLER.y], [P_GW.x - P_GW.r - 8, P_GW.y]]),
  // 平台用户 → 数据治理平台
  toPath([[P_USER.x + P_USER.r + 4, P_USER.y], [492, P_USER.y], [492, P_CORE.y - 12], [P_CORE.x - P_CORE.r - 8, P_CORE.y - 12]]),
  // 数据服务网关 → 数据治理平台
  toPath([[P_GW.x + P_GW.r + 4, P_GW.y], [492, P_GW.y], [492, P_CORE.y + 12], [P_CORE.x - P_CORE.r - 8, P_CORE.y + 12]])
]

const outboundLines = [
  // 数据治理平台 → MySQL 元数据库
  toPath([[P_CORE.x + P_CORE.r + 4, P_CORE.y - 15], [790, P_CORE.y - 15], [790, R_META.y], [R_META.x - R_META.r - 8, R_META.y]]),
  // 数据治理平台 → 配置的业务数据库
  toPath([[P_CORE.x + P_CORE.r + 4, P_CORE.y - 5], [808, P_CORE.y - 5], [808, R_BIZ.y], [R_BIZ.x - R_BIZ.r - 8, R_BIZ.y]]),
  // 数据治理平台 → 配置的 HTTP 服务
  toPath([[P_CORE.x + P_CORE.r + 4, P_CORE.y + 5], [808, P_CORE.y + 5], [808, R_HTTP.y], [R_HTTP.x - R_HTTP.r - 8, R_HTTP.y]]),
  // 数据治理平台 → 外部模型服务
  toPath([[P_CORE.x + P_CORE.r + 4, P_CORE.y + 15], [790, P_CORE.y + 15], [790, R_LLM.y], [R_LLM.x - R_LLM.r - 8, R_LLM.y]])
]

const html = `<!doctype html><html><head><meta charset="utf-8"><style>
  * { box-sizing: border-box; margin: 0; }
  body { background: #fff; font-family: ${FONT}; }
  #canvas { position: relative; width: ${WIDTH}px; height: ${HEIGHT}px; background: #fff; }
  .header { position: absolute; left: 28px; top: 22px; right: 28px; display: flex; align-items: baseline; justify-content: space-between; }
  .header h1 { font-size: 22px; font-weight: 700; color: #1f2937; letter-spacing: .5px; }
  .header span { font-size: 13px; color: #6b7280; }

  .zone { position: absolute; top: 76px; height: 492px; background: #f6f8fb; border-radius: 14px; border: 1px solid #edf1f7; }
  .zone-title { position: absolute; top: 16px; left: 20px; display: flex; align-items: center; gap: 8px; font-size: 13.5px; font-weight: 600; color: #4b5563; }
  .zone-dot { width: 8px; height: 8px; border-radius: 50%; background: #4b9bff; box-shadow: 0 0 0 3px rgba(75,155,255,.18); }

  .node { position: absolute; display: flex; flex-direction: column; align-items: center; z-index: 3; }
  .tile { position: relative; z-index: 2; display: grid; place-items: center; background: linear-gradient(145deg, #4b9bff, #1668e8); box-shadow: 0 8px 16px rgba(22, 104, 232, .26); }
  .focal .tile { background: linear-gradient(145deg, #3b8eff, #0f56d1); box-shadow: 0 12px 24px rgba(15, 86, 209, .32); }
  .base { height: 14px; margin-top: -7px; border-radius: 50%; background: radial-gradient(ellipse at center, #dce3ec 0%, #edf1f6 62%, rgba(237,241,246,0) 74%); }
  .label { margin-top: 5px; font-size: 14px; font-weight: 600; color: #1f2937; white-space: nowrap; }
  .focal .label { font-size: 15.5px; }
  .sub { margin-top: 2px; font-size: 11.5px; color: #6b7280; white-space: nowrap; }

  svg.lines { position: absolute; inset: 0; z-index: 2; }
  .flow { fill: none; stroke: #5b9dff; stroke-width: 1.8; stroke-dasharray: 5 4; }
  .link { fill: none; stroke: #9aa5b4; stroke-width: 1.6; stroke-dasharray: 5 4; }

  .pill { position: absolute; transform: translate(-50%, -50%); z-index: 4; padding: 3px 10px; border-radius: 999px; background: #fff; border: 1px solid #dbe4f0; font-size: 11.5px; font-weight: 500; color: #475569; white-space: nowrap; box-shadow: 0 2px 6px rgba(15, 23, 42, .05); }

  .legend { position: absolute; right: 28px; bottom: 18px; font-size: 12.5px; color: #6b7280; display: flex; gap: 26px; }
  .legend span { display: flex; align-items: center; gap: 8px; }
  .legend i { display: inline-block; width: 32px; border-top: 2px dashed; }
  .legend .l-flow { border-color: #5b9dff; }
  .legend .l-link { border-color: #9aa5b4; }
</style></head><body>
<div id="canvas">
  <div class="header">
    <h1>数据治理平台 · 系统上下文图</h1>
    <span>用户、服务网关与元数据库、业务库及外部服务的交互边界</span>
  </div>

  <div class="zone" style="left:28px;width:414px">
    <div class="zone-title"><i class="zone-dot"></i>访问与调用方</div>
  </div>
  <div class="zone" style="left:542px;width:196px">
    <div class="zone-title"><i class="zone-dot"></i>核心平台</div>
  </div>
  <div class="zone" style="left:838px;width:414px">
    <div class="zone-title"><i class="zone-dot"></i>存储与外部依赖</div>
  </div>

  <svg class="lines" width="${WIDTH}" height="${HEIGHT}">
    <defs>
      <marker id="blue" viewBox="0 0 10 10" refX="7" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0 0 L10 5 L0 10 z" fill="#5b9dff"/></marker>
      <marker id="gray" viewBox="0 0 10 10" refX="7" refY="5" markerWidth="7" markerHeight="7" orient="auto"><path d="M0 0 L10 5 L0 10 z" fill="#9aa5b4"/></marker>
    </defs>
    ${outboundLines.map((d) => `<path d="${d}" class="link" marker-end="url(#gray)"/>`).join('')}
    ${inboundLines.map((d) => `<path d="${d}" class="flow" marker-end="url(#blue)"/>`).join('')}
  </svg>

  ${tileNode({ x: P_USER.x, y: P_USER.y, iconName: 'TeamOutlined', title: '平台用户', sub: '浏览器登录 / RBAC', width: 170 })}
  ${tileNode({ x: P_CALLER.x, y: P_CALLER.y, iconName: 'ApiOutlined', title: '服务空间调用方', sub: '外部应用 / 业务系统', width: 164 })}
  ${tileNode({ x: P_GW.x, y: P_GW.y, iconName: 'GatewayOutlined', title: '数据服务网关', sub: '鉴权 / 限流 / 统计', width: 164 })}

  ${tileNode({ x: P_CORE.x, y: P_CORE.y, size: 64, iconName: 'CloudServerOutlined', iconSize: 30, title: '数据治理平台', sub: '资产 · 处理 · 服务 · BI · 问数', width: 186, focal: true })}

  ${tileNode({ x: R_META.x, y: R_META.y, size: 46, iconSize: 22, iconName: 'DatabaseOutlined', title: 'MySQL 元数据库', sub: '平台元数据 / 加密凭据', width: 204 })}
  ${tileNode({ x: R_BIZ.x, y: R_BIZ.y, size: 46, iconSize: 22, iconName: 'HddOutlined', title: '配置的业务数据库', sub: 'MySQL / PG / Oracle / SQL Server', width: 214 })}
  ${tileNode({ x: R_HTTP.x, y: R_HTTP.y, size: 46, iconSize: 22, iconName: 'GlobalOutlined', title: '配置的 HTTP 服务', sub: '外部 REST 接口集成', width: 204 })}
  ${tileNode({ x: R_LLM.x, y: R_LLM.y, size: 46, iconSize: 22, iconName: 'RobotOutlined', title: '外部模型服务', sub: 'LLM / Embedding / Rerank', width: 204 })}

  ${pill(225, 408, 'Bearer 密钥')}
  ${pill(492, 240, 'HTTPS / 会话')}
  ${pill(492, 368, '只读代理')}
  ${pill(926, R_META.y, 'JDBC / 元数据读写')}
  ${pill(926, R_BIZ.y, 'JDBC / 加密连接')}
  ${pill(926, R_HTTP.y, 'HTTP / REST')}
  ${pill(926, R_LLM.y, 'OpenAI 兼容协议')}

  <div class="legend">
    <span><i class="l-flow"></i>平台访问与网关调用链路</span>
    <span><i class="l-link"></i>元数据库、业务库及外部服务集成</span>
  </div>
</div></body></html>`

const out = fileURLToPath(new URL('../../docs/public/images/arch/context.png', import.meta.url))
await render(html, out)
