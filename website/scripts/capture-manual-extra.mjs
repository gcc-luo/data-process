// 补充截图脚本：新版界面下剩余的手册标注截图、README 全量干净截图、运行记录与 AI 助手截图
// 运行：node scripts/capture-manual-extra.mjs
// 前置：应用已启动（默认 http://127.0.0.1:5173，管理员 admin/admin），已安装 Chrome/Edge 与 puppeteer-core
import puppeteer from 'puppeteer-core'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE_URL = process.env.APP_URL || 'http://127.0.0.1:5173'
const USER = process.env.APP_USER || 'admin'
const PASS = process.env.APP_PASS || 'admin'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const PUBLIC_IMAGES = path.resolve(SCRIPT_DIR, '../docs/public/images')
const MANUAL_DIR = path.join(PUBLIC_IMAGES, 'manual')
const ROOT_DOCS_IMAGES = path.resolve(SCRIPT_DIR, '../../docs/images')
fs.mkdirSync(MANUAL_DIR, { recursive: true })

const CHROME = process.env.CHROME_PATH || [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
].find(p => fs.existsSync(p))

const sleep = ms => new Promise(r => setTimeout(r, ms))

async function clearOverlays(page) {
  await page.evaluate(() => {
    document.querySelectorAll('.__manual_overlay__').forEach(el => el.remove())
  })
}

/** 在指定选择器 / 文本 / 矩形上绘制红色圆角框与圆形编号徽标 */
async function annotate(page, specs) {
  await clearOverlays(page)
  await page.evaluate((items) => {
    const root = document.createElement('div')
    root.className = '__manual_overlay__'
    root.style.cssText = 'position:fixed;inset:0;pointer-events:none;z-index:99999;'
    document.body.appendChild(root)

    function findTarget(spec) {
      if (spec.rect) return spec.rect
      const container = spec.scope ? (document.querySelector(spec.scope) || document) : document
      if (spec.text) {
        const els = [...container.querySelectorAll(spec.selector || 'button, a, label, .el-button, .el-tabs__item, .el-form-item__label, span, div')]
        const hit = els.find(el => {
          const t = (el.textContent || '').trim().replace(/\s+/g, ' ')
          const r = el.getBoundingClientRect()
          return r.width > 0 && r.height > 0 && (spec.exact ? t === spec.text : t.includes(spec.text)) && r.width < (spec.maxW || 900) && r.height < (spec.maxH || 400)
        })
        if (hit) {
          const targetEl = spec.closest ? (hit.closest(spec.closest) || hit) : hit
          return targetEl.getBoundingClientRect()
        }
        return null
      }
      if (spec.selector) {
        const el = container.querySelector(spec.selector)
        if (!el) return null
        const targetEl = spec.closest ? (el.closest(spec.closest) || el) : el
        const r = targetEl.getBoundingClientRect()
        return r.width > 0 && r.height > 0 ? r : null
      }
      return null
    }

    for (const spec of items) {
      const r = findTarget(spec)
      if (!r) { console.warn('annotate miss:', JSON.stringify(spec)); continue }
      const pad = spec.pad ?? 4
      const left = Math.max(2, r.left - pad)
      const top = Math.max(2, r.top - pad)
      const width = Math.min(window.innerWidth - left - 2, r.width + pad * 2)
      const height = Math.min(window.innerHeight - top - 2, r.height + pad * 2)

      const box = document.createElement('div')
      box.style.cssText = `
        position:fixed;
        left:${left}px;top:${top}px;width:${width}px;height:${height}px;
        border:2.5px solid #ef4444;
        background:rgba(239,68,68,0.06);
        border-radius:7px;
        box-shadow:0 0 0 1px rgba(255,255,255,0.65), 0 4px 12px rgba(239,68,68,0.22);
      `
      root.appendChild(box)

      if (spec.num != null) {
        const badge = document.createElement('div')
        badge.textContent = String(spec.num)
        const bx = spec.badgePos === 'right' ? left + width - 11 : Math.max(2, left - 10)
        const by = spec.badgePos === 'bottom' ? top + height - 11 : Math.max(2, top - 11)
        badge.style.cssText = `
          position:fixed;left:${bx}px;top:${by}px;
          width:22px;height:22px;border-radius:50%;
          background:#ef4444;color:#fff;font-size:12.5px;font-weight:700;
          display:flex;align-items:center;justify-content:center;
          border:2px solid #fff;
          box-shadow:0 2px 6px rgba(15,23,42,0.3);
          font-family:-apple-system,BlinkMacSystemFont,"Microsoft YaHei",sans-serif;
        `
        root.appendChild(badge)
      }
    }
  }, specs)
  await sleep(150)
}

async function captureFull(page, outPath, specs = null) {
  if (specs && specs.length) await annotate(page, specs)
  await page.screenshot({ path: outPath })
  if (specs && specs.length) await clearOverlays(page)
  console.log('CAPTURED:', path.relative(path.resolve(PUBLIC_IMAGES, '..'), outPath))
}

/** 同时写入在线手册图片目录与仓库根 docs/images（README 使用），返回主路径 */
async function capturePair(page, name, specs = null) {
  const pubPath = path.join(PUBLIC_IMAGES, name)
  await captureFull(page, pubPath, specs)
  fs.mkdirSync(ROOT_DOCS_IMAGES, { recursive: true })
  fs.copyFileSync(pubPath, path.join(ROOT_DOCS_IMAGES, name))
  return pubPath
}

async function captureClip(page, selector, outPath, specs = null, pad = 18) {
  const rect = await page.evaluate((sel) => {
    const els = [...document.querySelectorAll(sel)]
    const el = els.find(e => { const r = e.getBoundingClientRect(); return r.width > 50 && r.height > 50 })
    if (!el) return null
    const r = el.getBoundingClientRect()
    return { x: r.left, y: r.top, width: r.width, height: r.height }
  }, selector)
  if (!rect || rect.width === 0) {
    console.warn('CLIP MISS:', selector, 'falling back to full for', outPath)
    await captureFull(page, outPath, specs)
    return
  }
  if (specs && specs.length) await annotate(page, specs)
  const x = Math.max(0, rect.x - pad)
  const y = Math.max(0, rect.y - pad)
  const clip = {
    x, y,
    width: Math.min(1440 - x, rect.width + pad * 2),
    height: Math.min(900 - y, rect.height + pad * 2),
  }
  await page.screenshot({ path: outPath, clip })
  if (specs && specs.length) await clearOverlays(page)
  console.log('CLIPPED:', path.relative(PUBLIC_IMAGES, outPath), `${Math.round(clip.width)}x${Math.round(clip.height)}`)
}

async function closeDialogs(page) {
  await page.evaluate(() => {
    document.querySelectorAll('.el-dialog__headerbtn, .el-drawer__close-btn').forEach(b => {
      if (b.getBoundingClientRect().width > 0) b.click()
    })
  })
  await page.keyboard.press('Escape')
  await sleep(350)
}

async function clickMenu(page, topName, subName = null) {
  await clearOverlays(page)
  await closeDialogs(page)
  const clickedTop = await page.evaluate((name, wantSub) => {
    const groups = [...document.querySelectorAll('.primary-nav .nav-group > button')]
    const el = groups.find(e => {
      const t = (e.textContent || '').trim()
      return t === name || t.includes(name)
    })
    if (!el) return false
    const isExpanded = el.getAttribute('aria-expanded') === 'true'
    if (wantSub && !isExpanded) el.click()
    else if (!wantSub) el.click()
    return true
  }, topName, Boolean(subName))
  if (!clickedTop) console.warn('Top menu miss:', topName)
  await sleep(400)
  if (subName) {
    const clickedSub = await page.evaluate((name) => {
      const items = [...document.querySelectorAll('.submenu > button')]
      const el = items.find(e => (e.textContent || '').trim() === name)
        || items.find(e => (e.textContent || '').trim().includes(name))
      if (el) { el.click(); return true }
      return false
    }, subName)
    if (!clickedSub) console.warn('Sub menu miss:', topName, '->', subName)
    await sleep(1400)
  } else {
    await sleep(1000)
  }
}

async function clickButtonByText(page, text, scope = 'body', exact = true, waitMs = 800) {
  const ok = await page.evaluate((t, s, ex) => {
    const root = document.querySelector(s) || document.body
    const btns = [...root.querySelectorAll('button, .el-button')]
    const el = btns.find(b => {
      const r = b.getBoundingClientRect()
      const txt = (b.textContent || '').trim().replace(/\s+/g, ' ')
      return r.width > 0 && r.height > 0 && (ex ? txt === t : txt.includes(t))
    })
    if (el) { el.click(); return true }
    return false
  }, text, scope, exact)
  if (!ok) console.warn('Button miss:', text, 'in', scope)
  await sleep(waitMs)
  return ok
}

async function closeAgentIfOpen(page) {
  const closeBtn = await page.$('button[title="关闭（Ctrl+K）"]')
  if (closeBtn) { await closeBtn.click(); await sleep(450) }
}

async function ensureDrawer(page) {
  if (!(await page.$('.agent-panel'))) {
    const fab = await page.$('.agent-fab')
    if (fab) { await fab.click(); await sleep(650) }
  }
  const toDrawer = await page.$('button[title="切换为抽屉模式"]')
  if (toDrawer) { await toDrawer.click(); await sleep(500) }
}

async function ensureDemoSessions(page) {
  const result = await page.evaluate(async (titles) => {
    const tokenRes = await fetch('/api/csrf', { credentials: 'include' })
    const token = await tokenRes.json()
    const headers = { 'Content-Type': 'application/json', [token.headerName]: token.token }
    const listRes = await fetch('/api/agent/sessions?page=1&size=100', { credentials: 'include' })
    const list = await listRes.json()
    const existing = list.items || []
    const out = {}
    for (const title of titles) {
      let s = existing.find(x => x.title === title)
      if (!s) {
        const r = await fetch('/api/agent/sessions', {
          method: 'POST',
          headers,
          credentials: 'include',
          body: JSON.stringify({ title }),
        })
        s = await r.json()
      }
      out[title] = s
    }
    const pinned = out['数据源巡检']
    if (pinned && !pinned.pinned) {
      await fetch('/api/agent/sessions/' + pinned.id, {
        method: 'PATCH',
        headers,
        credentials: 'include',
        body: JSON.stringify({ pinned: true }),
      })
    }
    return out
  }, ['数据源巡检', '大屏发布前检查', '审计日志排查', '字典 Excel 导入'])
  console.log('AI demo sessions ready:', Object.values(result).map(s => `${s.id}:${s.title}${s.pinned ? '(置顶)' : ''}`).join(', '))
}

async function openSessionByTitle(page, title) {
  const sidebarOpen = await page.$('.agent-session-sidebar')
  if (!sidebarOpen) {
    const btn = await page.$('button[title="个人会话列表"]')
    if (btn) { await btn.click(); await sleep(550) }
  }
  const ok = await page.evaluate((t) => {
    const items = [...document.querySelectorAll('.agent-session-sidebar .session-item')]
    const hit = items.find(e => (e.textContent || '').includes(t))
    if (hit) { hit.click(); return true }
    return false
  }, title)
  if (!ok) console.warn('Session not found:', title)
  await sleep(900)
  // 关闭侧栏：用 JS 触发遮罩点击（避免被侧栏本身遮挡），必要时再点列表按钮
  await page.evaluate(() => {
    const scrim = document.querySelector('.sidebar-overlay-scrim')
    if (scrim) scrim.click()
  })
  await sleep(500)
  const stillOpen = await page.evaluate(() => Boolean(document.querySelector('.agent-session-sidebar')))
  if (stillOpen) {
    await page.evaluate(() => {
      const btn = document.querySelector('button[title="个人会话列表"]')
      if (btn) btn.click()
    })
    await sleep(500)
  }
}

async function main() {
  if (!CHROME) throw new Error('Chrome/Edge not found')
  const browser = await puppeteer.launch({
    executablePath: CHROME,
    headless: true,
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--window-size=1440,900'],
  })
  const page = await browser.newPage()
  await page.setViewport({ width: 1440, height: 900, deviceScaleFactor: 2 })
  page.setDefaultTimeout(15000)

  // 登录
  await page.goto(BASE_URL, { waitUntil: 'networkidle2' })
  await sleep(1000)
  await page.type('input[placeholder="用户名"]', USER)
  await page.type('input[placeholder="密码"]', PASS)
  await clickButtonByText(page, '登录', 'body', false, 2500)

  if (!process.env.ONLY_AGENT) {
  // ============ 一、补齐手册中仍为旧样式的手册标注截图 ============
  await clickMenu(page, '数据资产', '数据字典')
  if (await clickButtonByText(page, '新增', '.workspace', true)) {
    await captureClip(page, '.el-dialog', path.join(MANUAL_DIR, 'dict-create-dialog.png'), [
      { num: 1, scope: '.el-dialog', text: '保存', selector: 'button', exact: true, pad: 4 },
    ], 16)
    await closeDialogs(page)
  }

  await clickMenu(page, '数据服务', '服务管理')
  if (await clickButtonByText(page, '新增', '.workspace', true)) {
    await captureClip(page, '.el-dialog', path.join(MANUAL_DIR, 'svc-create-dialog.png'), null, 16)
    await closeDialogs(page)
  }

  await clickMenu(page, '系统管理', '部门管理')
  await captureFull(page, path.join(MANUAL_DIR, 'sys-dept.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: true, pad: 5 },
  ])
  await clickMenu(page, '系统管理', '角色管理')
  await captureFull(page, path.join(MANUAL_DIR, 'sys-roles.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: true, pad: 5 },
  ])
  await clickMenu(page, '系统管理', '用户管理')
  await captureFull(page, path.join(MANUAL_DIR, 'sys-users.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: true, pad: 5 },
  ])
  if (await clickButtonByText(page, '新增', '.workspace', true)) {
    await captureClip(page, '.el-dialog', path.join(MANUAL_DIR, 'sys-users-dialog.png'), null, 16)
    await closeDialogs(page)
  }
  await clickMenu(page, '系统管理', '菜单管理')
  await captureFull(page, path.join(MANUAL_DIR, 'sys-menus.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: true, pad: 5 },
  ])
  await clickMenu(page, '系统管理', '权限管理')
  await captureFull(page, path.join(MANUAL_DIR, 'sys-perms.png'))
  await clickMenu(page, '系统管理', '审计记录')
  await captureFull(page, path.join(MANUAL_DIR, 'sys-audit.png'), [
    { num: 1, scope: '.workspace', text: '查询', selector: 'button', exact: true, pad: 5 },
  ])

  // 智能问数对话 / 模型管理 / 问答日志
  await clickMenu(page, '智能问数', '智能问数')
  await sleep(900)
  // 若有「新建」会话入口，打开一个空白欢迎态
  await page.evaluate(() => {
    const btns = [...document.querySelectorAll('button')]
    const b = btns.find(x => x.getBoundingClientRect().width > 0 && /^\+\s*新建/.test((x.textContent || '').trim()))
    if (b) b.click()
  })
  await sleep(900)
  await captureFull(page, path.join(MANUAL_DIR, 'ask-chat.png'))
  await capturePair(page, '18-askdata.png')

  await clickMenu(page, '智能问数', '模型管理')
  await captureFull(page, path.join(MANUAL_DIR, 'ask-models.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: true, pad: 5 },
    { num: 2, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])
  await capturePair(page, '24-askdata-models.png')

  await clickMenu(page, '智能问数', '问答日志')
  await captureFull(page, path.join(MANUAL_DIR, 'ask-logs.png'))
  await capturePair(page, '25-askdata-logs.png')

  // ============ 二、README 干净整页截图（同步 docs/images 与网站 public） ============
  const cleanPages = [
    ['数据资产', '数据源', '02-datasources.png'],
    ['数据资产', '驱动管理', '04-drivers.png'],
    ['数据资产', '数据字典', '11-dictionary.png'],
    ['数据资产', '数据对象', '12-data-objects.png'],
    ['数据资产', '主数据', '13-master-data.png'],
    ['数据处理', '处理任务', '14-processing-tasks.png'],
    ['数据服务', '服务管理', '16-services.png'],
    ['数据服务', '服务空间', '21-service-spaces.png'],
    ['数据大屏', '数据集', '03-datasets.png'],
    ['数据大屏', '仪表板', '20-bi-dashboard.png'],
    ['数据大屏', '数据大屏', '17-bi-screens.png'],
    ['智能问数', '知识库', '23-askdata-knowledge.png'],
  ]
  for (const [top, sub, name] of cleanPages) {
    await clickMenu(page, top, sub)
    await sleep(1300)
    await capturePair(page, name)
  }

  // 处理任务 - 运行记录弹框（替代旧版「实时同步」页面截图）
  await clickMenu(page, '数据处理', '处理任务')
  await sleep(900)
  const openedRuns = await page.evaluate(() => {
    const btns = [...document.querySelectorAll('.workspace button, .el-table__body-wrapper button')]
    const b = btns.find(x => (x.textContent || '').trim() === '运行记录' && x.getBoundingClientRect().width > 0)
    if (b) { b.click(); return true }
    return false
  })
  if (openedRuns) {
    await sleep(1500)
    await capturePair(page, '15-processing-runs.png')
    await closeDialogs(page)
  } else {
    console.warn('未找到「运行记录」按钮')
  }

  // 同步主流程已重新截取的整页图到仓库根 docs/images
  for (const f of ['00-home.png', '01-login.png', '19-task-studio.png', '22-bi-datasets.png']) {
    const src = path.join(PUBLIC_IMAGES, f)
    if (fs.existsSync(src)) fs.copyFileSync(src, path.join(ROOT_DOCS_IMAGES, f))
  }

  }

  // ============ 三、AI 助手截图 ============
  await ensureDemoSessions(page)

  // 3.1 入口截图：首页 + 顶栏按钮 + 悬浮按钮
  await closeAgentIfOpen(page)
  await clickMenu(page, '首页')
  await sleep(700)
  await captureFull(page, path.join(MANUAL_DIR, 'ai-assistant-entry.png'), [
    { num: 1, selector: 'header button, .top-bar button, button', text: 'AI 助手', maxW: 320, pad: 4 },
    { num: 2, selector: '.agent-fab', pad: 5 },
  ])

  // 3.2 在「数据源」页打开助手，选中「数据源巡检」并确保有一轮真实对话
  await clickMenu(page, '数据资产', '数据源')
  await ensureDrawer(page)
  await openSessionByTitle(page, '数据源巡检')
  await sleep(600)
  const msgCount = await page.evaluate(() => document.querySelectorAll('.agent-panel .message-row').length)
  if (msgCount === 0) {
    await page.evaluate(() => {
      const chip = [...document.querySelectorAll('.quick-chip')].find(c => (c.textContent || '').includes('查看当前数据源'))
      if (chip) chip.click()
    })
    for (let i = 0; i < 60; i++) {
      await sleep(1000)
      const state = await page.evaluate(() => ({
        streaming: Boolean(document.querySelector('.send-btn.stop')),
        hasReply: Boolean(document.querySelector('.agent-panel .markdown-body')),
        tools: document.querySelectorAll('.tool-trace-item').length,
      }))
      if (!state.streaming && state.hasReply && state.tools > 0 && i > 1) break
    }
    await sleep(900)
  }
  console.log('AI chat messages:', await page.evaluate(() => document.querySelectorAll('.agent-panel .message-row').length))
  await capturePair(page, '26-ai-assistant.png')
  await captureFull(page, path.join(MANUAL_DIR, 'ai-assistant-chat.png'), [
    { num: 1, selector: '.context-pill', pad: 4 },
    { num: 2, selector: '.tool-trace-list', pad: 4 },
    { num: 3, selector: '.agent-panel .markdown-body', pad: 4 },
    { num: 4, selector: '.composer-area', pad: 4 },
  ])

  // 3.3 空白会话欢迎态：标注界面主要区域
  await openSessionByTitle(page, '字典 Excel 导入')
  await sleep(500)
  await captureFull(page, path.join(MANUAL_DIR, 'ai-assistant-panel.png'), [
    { num: 1, selector: '.agent-panel-header .header-tools', pad: 5 },
    { num: 2, selector: '.context-pill', pad: 4 },
    { num: 3, selector: '.quick-chips', pad: 4 },
    { num: 4, selector: '.composer-box', pad: 4 },
  ])

  // 3.4 会话列表截图
  const sidebarBtn = await page.$('button[title="个人会话列表"]')
  if (sidebarBtn) { await sidebarBtn.click(); await sleep(650) }
  await captureFull(page, path.join(MANUAL_DIR, 'ai-assistant-sessions.png'), [
    { num: 1, scope: '.agent-session-sidebar', selector: '.new-chat-btn', pad: 4 },
    { num: 2, scope: '.agent-session-sidebar', selector: '.session-search', pad: 4 },
    { num: 3, selector: '.agent-session-sidebar .session-item:nth-child(2) .session-actions', pad: 4 },
  ])
  await page.evaluate(() => {
    const scrim = document.querySelector('.sidebar-overlay-scrim')
    if (scrim) scrim.click()
  })
  await sleep(500)

  // 3.5 分屏模式截图
  const toSplit = await page.$('button[title="切换为分屏模式"]')
  if (toSplit) {
    await toSplit.click()
    await sleep(650)
    await openSessionByTitle(page, '数据源巡检')
    await sleep(500)
    await captureFull(page, path.join(MANUAL_DIR, 'ai-assistant-split.png'), [
      { num: 1, selector: '.agent-resize-handle', pad: 4 },
      { num: 2, selector: 'button[title="切换为抽屉模式"]', pad: 5 },
    ])
  }

  // 3.6 高风险确认卡片截图（来自真实会话操作：删除字典条目确认）
  const confirmSrc = path.resolve(SCRIPT_DIR, '../../scratch/ai-confirm-2x.png')
  if (fs.existsSync(confirmSrc)) {
    fs.copyFileSync(confirmSrc, path.join(MANUAL_DIR, 'ai-assistant-confirm.png'))
    console.log('COPIED: manual/ai-assistant-confirm.png')
  }

  await browser.close()
  console.log('ALL EXTRA CAPTURES DONE!')
}

main().catch(err => { console.error(err); process.exit(1) })
