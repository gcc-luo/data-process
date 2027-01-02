// 手册新增章节截图脚本（macOS 适配版）
// 运行：node scripts/capture-manual-home.mjs
// 前置：应用已启动（默认 http://127.0.0.1:5173），已安装 Chrome
// 环境变量：APP_URL / APP_USER / APP_PASS / CHROME_PATH
import puppeteer from 'puppeteer-core'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE_URL = process.env.APP_URL || 'http://127.0.0.1:5173'
const USER = process.env.APP_USER || 'admin'
const PASS = process.env.APP_PASS || 'admin'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const MANUAL_DIR = path.resolve(SCRIPT_DIR, '../docs/public/images/manual')
fs.mkdirSync(MANUAL_DIR, { recursive: true })

const CHROME = process.env.CHROME_PATH || [
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  '/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge',
  '/Applications/Chromium.app/Contents/MacOS/Chromium',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
].find(p => fs.existsSync(p))

const sleep = ms => new Promise(r => setTimeout(r, ms))

async function clearOverlays(page) {
  await page.evaluate(() => {
    document.querySelectorAll('.__manual_overlay__').forEach(el => el.remove())
  })
}

/** 在指定选择器 / 文本上绘制红色圆角框与圆形编号徽标 */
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
        const els = [...container.querySelectorAll(spec.selector || 'button, a, label, .el-button, .el-tabs__item, span, div')]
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
  await sleep(180)
}

async function captureFull(page, outPath, specs = null) {
  if (specs && specs.length) await annotate(page, specs)
  await page.screenshot({ path: outPath })
  if (specs && specs.length) await clearOverlays(page)
  console.log('CAPTURED:', path.basename(outPath))
}

async function captureClip(page, selector, outPath, specs = null, pad = 16) {
  const rect = await page.evaluate((sel) => {
    const els = [...document.querySelectorAll(sel)]
    const el = els.find(e => { const r = e.getBoundingClientRect(); return r.width > 50 && r.height > 50 })
    if (!el) return null
    const r = el.getBoundingClientRect()
    return { x: r.left, y: r.top, width: r.width, height: r.height }
  }, selector)
  if (!rect || rect.width === 0) {
    console.warn('CLIP MISS:', selector)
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
  console.log('CLIPPED:', path.basename(outPath), `${Math.round(clip.width)}x${Math.round(clip.height)}`)
}

async function closeDialogs(page) {
  await page.evaluate(() => {
    document.querySelectorAll('.el-dialog__headerbtn, .el-drawer__close-btn').forEach(b => {
      if (b.getBoundingClientRect().width > 0) b.click()
    })
  })
  await page.keyboard.press('Escape')
  await sleep(400)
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
  await sleep(450)
  if (subName) {
    const clickedSub = await page.evaluate((name) => {
      const items = [...document.querySelectorAll('.submenu > button')]
      const el = items.find(e => (e.textContent || '').trim() === name)
        || items.find(e => (e.textContent || '').trim().includes(name))
      if (el) { el.click(); return true }
      return false
    }, subName)
    if (!clickedSub) console.warn('Sub menu miss:', topName, '->', subName)
    await sleep(1800)
  } else {
    await sleep(1500)
  }
}

async function clickButtonByText(page, text, scope = 'body', exact = true, waitMs = 900) {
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

async function login(page) {
  await page.goto(BASE_URL, { waitUntil: 'networkidle2' })
  await sleep(1200)
  // 已有会话则跳过
  const loggedIn = await page.evaluate(() => Boolean(document.querySelector('.primary-nav, .workspace')))
  if (loggedIn) { console.log('Already logged in'); return }
  await page.type('input[placeholder="用户名"]', USER)
  await page.type('input[placeholder="密码"]', PASS)
  await clickButtonByText(page, '登录', 'body', false, 3000)
}

/** 会话失效时（页面回到登录页）自动重新登录 */
async function ensureSession(page) {
  const onLogin = await page.evaluate(() => Boolean(document.querySelector('input[placeholder="密码"]')) && !document.querySelector('.primary-nav'))
  if (onLogin) {
    console.log('SESSION LOST -> re-login')
    await login(page)
    await sleep(1500)
  }
}

async function main() {
  if (!CHROME) throw new Error('Chrome not found, set CHROME_PATH')
  const browser = await puppeteer.launch({
    executablePath: CHROME,
    headless: true,
    args: ['--no-sandbox', '--disable-setuid-sandbox', '--window-size=1680,1050'],
  })
  const page = await browser.newPage()
  // 视口需 >1440，否则列表工具栏进入窄屏断点，按钮会折叠进「更多」下拉
  await page.setViewport({ width: 1680, height: 1050, deviceScaleFactor: 2 })
  page.setDefaultTimeout(20000)
  page.on('console', m => { if (m.type() === 'error') console.warn('PAGE ERR:', m.text().slice(0, 160)) })

  await login(page)

  // ========== 1. 首页工作台 ==========
  await clickMenu(page, '首页')
  await sleep(2200)
  await captureFull(page, path.join(MANUAL_DIR, 'home-overview.png'), [
    { num: 1, selector: '.summary-bar', pad: 4 },
    { num: 2, selector: '.kpi-grid', pad: 4 },
    { num: 3, selector: '.trend-card', pad: 4 },
    { num: 4, selector: '.dist-card', pad: 4 },
    { num: 5, selector: '.activity-card', pad: 4 },
  ])
  await captureFull(page, path.join(MANUAL_DIR, 'home-summary.png'), [
    { num: 1, selector: '.summary-title', pad: 5 },
    { num: 2, selector: '.summary-role-tag', pad: 4 },
    { num: 3, selector: '.summary-health', pad: 4 },
    { num: 4, selector: '.summary-right .el-btn-group', pad: 4 },
    { num: 5, selector: '.summary-right .el-icon-btn', pad: 4 },
  ])
  await captureClip(page, '.kpi-grid', path.join(MANUAL_DIR, 'home-kpi.png'), [
    { num: 1, selector: '.kpi-card:nth-child(1) .kpi-link', pad: 4 },
    { num: 2, selector: '.kpi-card:nth-child(2) .kpi-sub', pad: 3 },
    { num: 3, selector: '.kpi-card:nth-child(3) .kpi-value', pad: 4 },
  ], 14)
  await captureClip(page, '.trend-card', path.join(MANUAL_DIR, 'home-trend.png'), [
    { num: 1, selector: '.trend-card .el-tabs-nav', pad: 4 },
    { num: 2, selector: '.trend-card .chart-summary-pills', pad: 4 },
    { num: 3, selector: '.trend-card .chart-canvas', pad: 4 },
  ], 14)
  await captureClip(page, '.dist-card', path.join(MANUAL_DIR, 'home-dist.png'), [
    { num: 1, selector: '.dist-item:nth-child(1) .seg-bar', pad: 4 },
    { num: 2, selector: '.dist-item:nth-child(1) .dist-legend', pad: 4 },
  ], 14)
  await captureClip(page, '.activity-card', path.join(MANUAL_DIR, 'home-activity.png'), [
    { num: 1, selector: '.activity-card .el-tabs-nav', pad: 4 },
    { num: 2, selector: '.activity-card .panel-header .kpi-link', pad: 5 },
    { num: 3, selector: '.activity-card .ds-table', pad: 4 },
  ], 14)
  // 待关注事项（可能为空，仍截图记录空态或列表）
  await captureClip(page, '.right-stack .ds-card', path.join(MANUAL_DIR, 'home-attention.png'), [
    { num: 1, selector: '.right-stack .panel-title', pad: 5 },
    { num: 2, selector: '.right-stack .attention-list', pad: 4 },
  ], 14)

  // 切到近 30 天后回到 7 天，验证时间范围切换
  await clickButtonByText(page, '近 30 天', '.summary-right', true, 1600)
  await clickButtonByText(page, '近 7 天', '.summary-right', true, 1600)

  // ========== 2. 数据对象：在线建表 / 待处理操作 ==========
  await clickMenu(page, '数据资产', '数据对象')
  await sleep(1500)
  if (await clickButtonByText(page, '待处理操作', '.workspace', true, 1800)) {
    await captureClip(page, '.el-dialog', path.join(MANUAL_DIR, 'obj-pending-operations.png'), [
      { num: 1, selector: '.pending-heading', pad: 4 },
      { num: 2, selector: '.el-dialog .el-table', pad: 4 },
    ], 16)
    await closeDialogs(page)
  }
  if (await clickButtonByText(page, '新增', '.workspace', true, 1500)) {
    await captureClip(page, '.el-dialog', path.join(MANUAL_DIR, 'obj-create-table.png'), [
      { num: 1, scope: '.el-dialog', text: '数据源', selector: '.el-form-item__label', exact: true, pad: 4 },
      { num: 2, scope: '.el-dialog', text: '从字典选择', selector: 'button', exact: true, pad: 4 },
      { num: 3, scope: '.el-dialog', text: '预览建表', selector: 'button', exact: true, pad: 4 },
    ], 16)
    await closeDialogs(page)
  }

  // ========== 3. 处理任务：复制 / 版本历史 / 运行下拉 ==========
  await clickMenu(page, '数据处理', '处理任务')
  await sleep(1500)
  await captureFull(page, path.join(MANUAL_DIR, 'task-list-actions.png'), [
    { num: 1, scope: '.workspace', text: '启动', selector: 'button', exact: true, pad: 4 },
    { num: 2, scope: '.workspace', text: '复制', selector: 'button', exact: true, pad: 4 },
    { num: 3, scope: '.workspace', text: '运行记录', selector: 'button', exact: true, pad: 4 },
  ])
  // 打开某个任务的画布，截运行下拉与版本历史
  const openedEditor = await page.evaluate(() => {
    const btns = [...document.querySelectorAll('.workspace .el-table__body-wrapper button, .workspace button')]
    const b = btns.find(x => (x.textContent || '').trim() === '编辑' && x.getBoundingClientRect().width > 0)
    if (b) { b.click(); return true }
    return false
  })
  if (openedEditor) {
    await sleep(3200)
    await captureFull(page, path.join(MANUAL_DIR, 'task-run-menu.png'), [
      { num: 1, selector: '.run-split .run-main', pad: 5 },
      { num: 2, selector: '.run-split .run-caret', pad: 5 },
      { num: 3, selector: '.console-btn', pad: 5 },
      { num: 4, selector: '.more-btn', pad: 5 },
    ])
    // 展开运行下拉
    const caret = await page.$('.run-split .run-caret')
    if (caret) {
      await caret.click()
      await sleep(900)
      await captureFull(page, path.join(MANUAL_DIR, 'task-run-dropdown.png'))
      await page.keyboard.press('Escape')
      await sleep(500)
    }
    // 版本历史
    const moreBtn = await page.$('.more-btn')
    if (moreBtn) {
      await moreBtn.click()
      await sleep(700)
      const clickedVer = await page.evaluate(() => {
        const items = [...document.querySelectorAll('.el-dropdown-menu__item')]
        const el = items.find(e => (e.textContent || '').includes('版本历史'))
        if (el) { el.click(); return true }
        return false
      })
      await sleep(1600)
      if (clickedVer) {
        await captureClip(page, '.el-dialog', path.join(MANUAL_DIR, 'task-versions.png'), [
          { num: 1, selector: '.el-dialog .el-table', pad: 4 },
          { num: 2, scope: '.el-dialog', text: '载入草稿', selector: 'button', exact: true, pad: 4 },
        ], 16)
      }
      await closeDialogs(page)
    }
    // 退出画布：只点画布内的 .back-btn（title=返回任务列表），避免误点顶栏「退出」导致登出
    await page.evaluate(() => {
      const b = document.querySelector('.workspace .back-btn, .back-btn')
      if (b) b.click()
    })
    await sleep(1800)
    await ensureSession(page)
  } else {
    console.warn('未能打开任务画布')
  }

  // ========== 4. 数据服务：更多菜单 / 外部验证 ==========
  await ensureSession(page)
  await clickMenu(page, '数据服务', '服务管理')
  await sleep(1800)
  await captureFull(page, path.join(MANUAL_DIR, 'svc-actions.png'), [
    { num: 1, scope: '.workspace', text: '编辑', selector: 'button', exact: true, pad: 4 },
    { num: 2, scope: '.workspace', text: '调试', selector: 'button', exact: true, pad: 4 },
    { num: 3, scope: '.workspace', text: '更多', selector: 'button', exact: false, pad: 4 },
  ])
  // 展开更多菜单
  const moreSvc = await page.evaluate(() => {
    const btns = [...document.querySelectorAll('.workspace button')]
    const b = btns.find(x => (x.textContent || '').includes('更多') && x.getBoundingClientRect().width > 0)
    if (b) { b.click(); return true }
    return false
  })
  if (moreSvc) {
    await sleep(900)
    await captureFull(page, path.join(MANUAL_DIR, 'svc-more-menu.png'))
    await page.keyboard.press('Escape')
    await sleep(500)
  }

  await browser.close()
  console.log('HOME/MANUAL CAPTURES DONE!')
}

main().catch(err => { console.error(err); process.exit(1) })
