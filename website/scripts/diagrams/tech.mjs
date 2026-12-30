// 技术架构图：访问终端 → 前端层 → 后端服务（业务模块 / 核心引擎与框架 / 技术底座）→ 数据与外部依赖
// 运行：npm run diagrams（输出 docs/public/images/arch/tech.png）
import { fileURLToPath } from 'node:url'
import { icon, render, FONT } from './lib.mjs'

const WIDTH = 1760

const card = (ic, title, desc = '', iconBg = '#eaf2ff', iconColor = '#1677ff') => `
  <div class="card">
    <div class="card-icon" style="background:${iconBg}">${icon(ic, 21, iconColor)}</div>
    <div class="card-text"><div class="card-title">${title}</div>${desc ? `<div class="card-desc">${desc}</div>` : ''}</div>
  </div>`

const chip = (t) => `<span class="chip">${t}</span>`

const layer = (ic, name, sub, body, cls = '') => `
  <div class="layer ${cls}">
    <div class="layer-title">
      <div class="layer-icon">${icon(ic, 26, '#fff')}</div>
      <div class="layer-name">${name}</div>
      <div class="layer-sub">${sub}</div>
    </div>
    <div class="layer-body">${body}</div>
  </div>`

const arrow = (text) => `<div class="arrow"><span>${text}</span></div>`

const MODULES = [
  ['SettingOutlined', '系统与权限', 'organization'],
  ['DatabaseOutlined', '数据资产', 'assets / masterdata'],
  ['PartitionOutlined', '数据处理', 'workflow / realtime'],
  ['ApiOutlined', '数据服务', 'serviceapi / gateway'],
  ['BarChartOutlined', 'BI 分析', 'bi-dataset / dashboard / screen'],
  ['RobotOutlined', '智能问数', 'askdata / rag']
]

const FRAMEWORK = [
  ['BranchesOutlined', 'Apache Camel 4.18', '集成路由、读写、映射'],
  ['NodeIndexOutlined', 'Apache Calcite', '单源 / 联邦 BI 查询'],
  ['SafetyCertificateOutlined', 'Spring Security', '会话认证、RBAC 权限'],
  ['LockOutlined', '凭据加密', '数据源与模型密钥加密'],
  ['ScheduleOutlined', '定时调度', '预设 / Spring 6 段 Cron'],
  ['ThunderboltOutlined', '并发与超时治理', '查询与执行配额控制'],
  ['GatewayOutlined', '网关鉴权与限流', 'Bearer 密钥、每分钟限流'],
  ['RadarChartOutlined', '混合 RAG 与 NL2SQL', '切片向量检索、只读校验']
]

const html = `<!doctype html><html><head><meta charset="utf-8"><style>
  * { box-sizing: border-box; margin: 0; }
  body { background: #fff; font-family: ${FONT}; }
  #canvas { width: ${WIDTH}px; padding: 28px 30px 30px; background: #fff; display: flex; flex-direction: column; }
  .header { display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 22px; }
  .header h1 { font-size: 22px; font-weight: 700; color: #1f2937; letter-spacing: .5px; }
  .header span { font-size: 13px; color: #6b7280; }
  .layer { display: flex; gap: 20px; align-items: stretch; }
  .layer-title { flex: none; width: 158px; min-height: 92px; border-radius: 14px; padding: 14px 12px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; background: linear-gradient(160deg, #4b9bff, #1668e8); color: #fff; box-shadow: 0 8px 18px rgba(22, 104, 232, .22); }
  .layer-icon { width: 40px; height: 40px; border-radius: 12px; display: grid; place-items: center; background: rgba(255,255,255,.18); }
  .layer-name { font-size: 17px; font-weight: 600; }
  .layer-sub { font-size: 11.5px; opacity: .88; text-align: center; line-height: 1.35; }
  .layer-body { flex: 1; border-radius: 14px; background: #f6f8fb; padding: 16px 18px; display: flex; flex-direction: column; justify-content: center; gap: 13px; }
  .row { display: grid; gap: 12px; }
  .card { display: flex; align-items: center; gap: 12px; padding: 11px 14px; border-radius: 10px; background: #fff; border: 1px solid #e6ebf2; min-width: 0; }
  .card-icon { flex: none; width: 38px; height: 38px; border-radius: 10px; display: grid; place-items: center; }
  .card-text { min-width: 0; }
  .card-title { font-size: 14.5px; font-weight: 600; color: #1f2937; white-space: nowrap; }
  .card-desc { margin-top: 2px; font-size: 12px; color: #6b7280; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .chips { display: flex; flex-wrap: wrap; gap: 10px; }
  .chip { padding: 7px 15px; border-radius: 8px; background: #fff; border: 1px solid #e6ebf2; font-size: 13.5px; color: #374151; font-weight: 500; }
  .group { border-radius: 12px; border: 1px dashed #b9c7da; padding: 13px 14px; background: rgba(255,255,255,.68); }
  .group-title { display: flex; align-items: baseline; gap: 10px; margin-bottom: 11px; }
  .group-title b { font-size: 14.5px; color: #1668e8; }
  .group-title span { font-size: 12px; color: #6b7280; }
  .arrow { position: relative; height: 34px; margin-left: 178px; display: flex; align-items: center; justify-content: center; }
  .arrow::before { content: ''; position: absolute; left: 50%; top: 3px; bottom: 5px; border-left: 2px dashed #9aa5b4; }
  .arrow::after { content: ''; position: absolute; left: calc(50% - 6px); bottom: 0; border: 6px solid transparent; border-top: 8px solid #9aa5b4; border-bottom: 0; }
  .arrow span { position: relative; left: 135px; font-size: 12px; color: #6b7280; background: #fff; padding: 0 8px; white-space: nowrap; }
  .backend .layer-title { background: linear-gradient(160deg, #36b37e, #1f9d6a); box-shadow: 0 8px 18px rgba(31, 157, 106, .22); }
  .backend .group-title b { color: #1f9d6a; }
  .data .layer-title { background: linear-gradient(160deg, #fab005, #f08c00); box-shadow: 0 8px 18px rgba(240, 140, 0, .22); }
</style></head><body>
<div id="canvas">
  <div class="header">
    <h1>数据治理平台 · 技术架构图</h1>
    <span>前后端同端口单实例部署 · Spring Boot 3.5 + Apache Camel 4.18 + Vue 3.5</span>
  </div>
  ${layer('TeamOutlined', '访问终端', '浏览器与 API 调用', `<div class="row" style="grid-template-columns: repeat(4, 1fr)">
    ${card('DesktopOutlined', 'PC 管理端浏览器', '资产、任务、服务、BI、问数与系统管理')}
    ${card('ShareAltOutlined', 'BI 公开分享页', '仪表板与多页面数据大屏只读访问')}
    ${card('ApiOutlined', '数据服务外部调用方', 'Bearer 密钥无状态调用已发布 API')}
    ${card('ContainerOutlined', '运维与部署入口', 'Docker Compose / Java 单机部署')}
  </div>`)}
  ${arrow('HTTPS / HTTP（同端口统一入口）')}
  ${layer('AppstoreOutlined', '前端层', 'frontend', `<div class="chips">
    ${['Vue 3.5', 'Vite 7', 'Element Plus 2.14', 'Pinia', 'Vue Router', 'Vue Flow 1.48（DAG 画布）', 'ECharts 6（18 类图表与大屏）', 'Monaco Editor 0.52（SQL 懒加载）', '细粒度按钮权限', 'SSE 流式问数'].map(chip).join('')}
  </div>`)}
  ${arrow('REST API / SSE 流式响应')}
  ${layer('CloudServerOutlined', '后端服务', 'Spring Boot 3.5.8<br/>Java 17', `
    <div class="group">
      <div class="group-title"><b>业务模块</b><span>模块化单体，按业务域拆分</span></div>
      <div class="row" style="grid-template-columns: repeat(3, 1fr)">
        ${MODULES.map(([ic, t, d]) => card(ic, t, d, '#e8f7f0', '#1f9d6a')).join('')}
      </div>
    </div>
    <div class="group">
      <div class="group-title"><b>核心引擎与框架能力</b><span>统一安全、集成、查询、调度与 AI 能力底座</span></div>
      <div class="row" style="grid-template-columns: repeat(4, 1fr)">
        ${FRAMEWORK.map(([ic, t, d]) => card(ic, t, d, '#e8f7f0', '#1f9d6a')).join('')}
      </div>
    </div>
    <div class="group">
      <div class="group-title"><b>技术底座</b><span>运行与交付基础设施</span></div>
      <div class="chips">
        ${['Java 17', 'Spring Boot 3.5.8', 'Apache Camel 4.18.5', 'Flyway（V1–V55 自动迁移）', 'JDBC 动态驱动加载', 'Maven', 'Docker Compose'].map(chip).join('')}
      </div>
    </div>
  `, 'backend')}
  ${arrow('JDBC / HTTP / OpenAI 兼容协议')}
  ${layer('DatabaseOutlined', '数据与外部依赖', '私有化存储与外部服务', `<div class="row" style="grid-template-columns: repeat(5, 1fr)">
    ${card('DatabaseOutlined', 'MySQL 8.0 元数据库', '平台配置、权限、任务与 BI 元数据', '#fff4e0', '#f08c00')}
    ${card('HddOutlined', '业务源 / 目标数据库', 'MySQL / PG / Oracle / SQL Server', '#fff4e0', '#f08c00')}
    ${card('FolderOpenOutlined', '驱动与文件目录', 'GOVERNANCE_DRIVER_DIR', '#fff4e0', '#f08c00')}
    ${card('GlobalOutlined', 'HTTP 数据源 / 目标', 'REST 接口集成读写', '#fff4e0', '#f08c00')}
    ${card('RobotOutlined', '外部大模型服务', '对话 / Embedding / Rerank', '#fff4e0', '#f08c00')}
  </div>`, 'data')}
</div></body></html>`

const out = fileURLToPath(new URL('../../docs/public/images/arch/tech.png', import.meta.url))
await render(html, out)
