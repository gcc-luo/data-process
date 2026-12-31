// 高清用户手册截图脚本：2 倍分辨率（1440x900 @2x = 2880x1800）+ 红框编号标注 + 局部弹框裁剪
// 运行：node scripts/capture-manual.mjs
import puppeteer from 'puppeteer-core'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE_URL = process.env.APP_URL || 'http://127.0.0.1:5173'
const USER = process.env.APP_USER || 'admin'
const PASS = process.env.APP_PASS || 'admin'

const PUBLIC_IMAGES = fileURLToPath(new URL('../docs/public/images', import.meta.url))
const MANUAL_DIR = path.join(PUBLIC_IMAGES, 'manual')
const ROOT_DOCS_IMAGES = fileURLToPath(new URL('../../../data-process/docs/images', import.meta.url))
// Fix robustly relative to script directory: website/scripts -> website -> repo root -> docs/images
const SAFE_ROOT_IMAGES = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..', 'docs', 'images')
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

/** 在指定选择器或矩形上绘制红色圆角框与圆形编号徽标 */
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
  await sleep(120)
}

async function captureFull(page, outPath, specs = null) {
  if (specs) await annotate(page, specs)
  await page.screenshot({ path: outPath })
  if (specs) await clearOverlays(page)
  console.log('CAPTURED:', path.relative(PUBLIC_IMAGES, outPath))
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
  if (specs) await annotate(page, specs)
  const x = Math.max(0, rect.x - pad)
  const y = Math.max(0, rect.y - pad)
  const clip = {
    x, y,
    width: Math.min(1440 - x, rect.width + pad * 2),
    height: Math.min(900 - y, rect.height + pad * 2),
  }
  await page.screenshot({ path: outPath, clip })
  if (specs) await clearOverlays(page)
  console.log('CLIPPED:', path.relative(PUBLIC_IMAGES, outPath), `${Math.round(clip.width)}x${Math.round(clip.height)}`)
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
    await sleep(900)
  }
}

async function clickButtonByText(page, text, scope = 'body', exact = true) {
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
  await sleep(800)
  return ok
}

async function clickTreeExpandAndItem(page, folderName, itemName) {
  // Expand folder node if collapsed
  await page.evaluate((fname) => {
    const rows = [...document.querySelectorAll('.el-tree-node__content, .catalog-item, li, div[role="treeitem"]')]
    const hit = rows.find(n => {
      const r = n.getBoundingClientRect()
      return r.width > 0 && r.height > 0 && r.height < 56 && (n.textContent || '').trim().includes(fname)
    })
    if (hit) {
      const icon = hit.querySelector('.el-tree-node__expand-icon:not(.is-leaf), .caret')
      const caret = (icon && typeof icon.click === 'function') ? icon : (hit.querySelector('svg') || hit)
      if (caret && typeof caret.click === 'function' && !hit.parentElement?.classList?.contains('is-expanded')) caret.click()
      else hit.click()
    }
  }, folderName)
  await sleep(700)
  // Click child item
  const ok = await page.evaluate((iname) => {
    const candidates = [...document.querySelectorAll('.el-tree-node__label, .tree-label, .node-name, .node-title, .el-tree-node__content, button, span')]
    const hit = candidates.find(n => {
      const r = n.getBoundingClientRect()
      const t = (n.textContent || '').trim()
      return r.width > 0 && r.height > 0 && r.height < 48 && r.width < 320 && (t === iname || t.includes(iname))
    })
    if (hit) { hit.click(); return true }
    return false
  }, itemName)
  if (!ok) {
    // Try clicking folder once more in case expand icon didn't toggle
    await page.evaluate((fname) => {
      const nodes = [...document.querySelectorAll('.el-tree-node__label, span')]
      const f = nodes.find(n => (n.textContent || '').trim() === fname && n.getBoundingClientRect().width > 0)
      if (f) f.click()
    }, folderName)
    await sleep(600)
    await page.evaluate((iname) => {
      const nodes = [...document.querySelectorAll('.el-tree-node__label, span')]
      const hit = nodes.find(n => (n.textContent || '').trim().includes(iname) && n.getBoundingClientRect().width > 0)
      if (hit) hit.click()
    }, itemName)
  }
  await sleep(2200)
}

async function dismissGuideIfPresent(page) {
  const closed = await page.evaluate(() => {
    const all = [...document.querySelectorAll('.el-dialog, .guide-dialog, [role="dialog"]')]
    const guide = all.find(d => d.getBoundingClientRect().width > 0 && (d.textContent || '').includes('欢迎使用'))
    if (!guide) return false
    const cb = guide.querySelector('.el-checkbox, input[type="checkbox"]')
    if (cb) cb.click()
    const closeBtn = guide.querySelector('.el-dialog__headerbtn, button[aria-label="Close"], .close-btn')
    if (closeBtn) closeBtn.click()
    return true
  })
  if (closed) await sleep(500)
}

async function closeDialogs(page) {
  await page.evaluate(() => {
    document.querySelectorAll('.el-dialog__headerbtn').forEach(b => {
      if (b.getBoundingClientRect().width > 0) b.click()
    })
  })
  await page.keyboard.press('Escape')
  await sleep(300)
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

  // Login
  await page.goto(BASE_URL, { waitUntil: 'networkidle2' })
  await sleep(1000)
  await captureFull(page, path.join(PUBLIC_IMAGES, '01-login.png'))
  await page.type('input[type="text"], input[placeholder*="用户"], input[placeholder*="账号"]', USER)
  await page.type('input[type="password"]', PASS)
  await clickButtonByText(page, '登录', 'body', false)
  await sleep(2500)

  // 0. Home Overview (clean HD)
  await captureFull(page, path.join(PUBLIC_IMAGES, '00-home.png'))

  // 1a. 数据源
  await clickMenu(page, '数据资产', '数据源')
  await captureFull(page, path.join(MANUAL_DIR, 'ds-list.png'), [
    { num: 1, selector: '.workspace input[placeholder*="搜索"]', closest: '.el-input', pad: 4 },
    { num: 2, text: '新增', scope: '.workspace', selector: 'button', exact: true, pad: 5 },
    { num: 3, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])
  if (await clickButtonByText(page, '新增', '.workspace', true)) {
    await captureClip(page, '.el-dialog', path.join(MANUAL_DIR, 'ds-create-dialog.png'), [
      { num: 1, scope: '.el-dialog', text: '名称', selector: '.el-form-item__label', closest: '.el-form-item', pad: 3 },
      { num: 2, scope: '.el-dialog', text: '测试连接', selector: 'button', exact: false, pad: 4 },
      { num: 3, scope: '.el-dialog', text: '保存', selector: 'button', exact: false, pad: 4 },
    ], 16)
    await closeDialogs(page)
  }

  // 1b. 驱动管理
  await clickMenu(page, '数据资产', '驱动管理')
  await captureFull(page, path.join(MANUAL_DIR, 'drivers-list.png'), [
    { num: 1, scope: '.workspace', text: '上传驱动', selector: 'button', exact: false, pad: 5 },
    { num: 2, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])

  // 1c. 数据字典
  await clickMenu(page, '数据资产', '数据字典')
  await captureFull(page, path.join(MANUAL_DIR, 'dict-list.png'), [
    { num: 1, scope: '.workspace', selector: 'aside, .directory-panel, .tree-panel', pad: 2 },
    { num: 2, scope: '.workspace', text: '新增', selector: 'button', exact: true, pad: 5 },
    { num: 3, scope: '.workspace', text: '导入', selector: 'button', exact: true, pad: 5 },
    { num: 4, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])

  // 1d. 数据对象
  await clickMenu(page, '数据资产', '数据对象')
  await captureFull(page, path.join(MANUAL_DIR, 'obj-list.png'), [
    { num: 1, scope: '.workspace', text: '登记', selector: 'button', exact: false, pad: 5 },
    { num: 2, scope: '.workspace', text: '新建', selector: 'button', exact: false, pad: 5 },
    { num: 3, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])

  // 1e. 主数据
  await clickMenu(page, '数据资产', '主数据')
  await captureFull(page, path.join(MANUAL_DIR, 'md-list.png'), [
    { num: 1, scope: '.workspace', selector: 'aside, .directory-panel, .object-tree', pad: 2 },
    { num: 2, scope: '.workspace', text: '查询', selector: 'button', exact: true, pad: 5 },
    { num: 3, scope: '.workspace', text: '新增', selector: 'button', exact: true, pad: 5 },
  ])

  // 2. 处理任务 & 编排画布（关闭引导弹窗！）
  await clickMenu(page, '数据处理', '处理任务')
  await captureFull(page, path.join(MANUAL_DIR, 'task-list.png'), [
    { num: 1, scope: '.workspace', selector: 'aside, .directory-panel, .tree-panel', pad: 2 },
    { num: 2, scope: '.workspace', text: '新增', selector: 'button', exact: false, pad: 5 },
    { num: 3, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])
  const openedTask = await page.evaluate(() => {
    const btns = [...document.querySelectorAll('.el-table__body-wrapper button, .el-table__body-wrapper a')]
    const b = btns.find(x => ['编排', '设计', '打开', '编辑'].some(k => (x.textContent || '').includes(k)))
    if (b) { b.click(); return true }
    return false
  })
  if (openedTask) {
    await sleep(1600)
    await dismissGuideIfPresent(page)
    await sleep(600)
    await captureFull(page, path.join(PUBLIC_IMAGES, '19-task-studio.png'))
    await captureFull(page, path.join(MANUAL_DIR, 'task-canvas.png'), [
      { num: 1, scope: '.workspace', text: '保存', selector: 'button', exact: false, pad: 4 },
      { num: 2, scope: '.workspace', text: '校验', selector: 'button', exact: false, pad: 4 },
      { num: 3, scope: '.workspace', text: '发布', selector: 'button', exact: false, pad: 4 },
      { num: 4, scope: '.workspace', text: '运行', selector: 'button', exact: false, pad: 4 },
      { num: 5, scope: '.workspace', text: '定时调度', selector: 'button', exact: false, pad: 4 },
    ])
  }

  // 3. 数据服务
  await clickMenu(page, '数据服务', '服务管理')
  await captureFull(page, path.join(MANUAL_DIR, 'svc-list.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: false, pad: 5 },
    { num: 2, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])
  await clickMenu(page, '数据服务', '服务空间')
  await captureFull(page, path.join(MANUAL_DIR, 'svc-spaces.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: false, pad: 5 },
    { num: 2, selector: '.el-table__body-wrapper tbody tr:first-child', pad: 3 },
  ])

  // 4a. BI 数据集
  await clickMenu(page, '数据大屏', '数据集')
  await clickTreeExpandAndItem(page, '经营分析中心', '生产工艺参数分析')
  await captureFull(page, path.join(PUBLIC_IMAGES, '22-bi-datasets.png'))
  await captureFull(page, path.join(MANUAL_DIR, 'bi-datasets.png'), [
    { num: 1, scope: '.workspace', selector: 'aside, .bi-catalog, .tree-panel', pad: 2 },
    { num: 2, scope: '.workspace', text: '编辑', selector: 'button', exact: false, pad: 4 },
    { num: 3, scope: '.workspace', text: '新增', selector: 'button', exact: false, pad: 4 },
  ])

  // 4b. BI 仪表板（真实数据多图看板！）
  await clickMenu(page, '数据大屏', '仪表板')
  await clickTreeExpandAndItem(page, '经营分析看板', '生产质量与工艺综合分析')
  await sleep(2500)
  await captureFull(page, path.join(PUBLIC_IMAGES, '20-bi-dashboard.png'))
  await captureFull(page, path.join(MANUAL_DIR, 'bi-dashboard-view.png'), [
    { num: 1, scope: '.workspace', text: '编辑', selector: 'button', exact: true, pad: 4 },
    { num: 2, scope: '.workspace', text: '分享', selector: 'button', exact: false, pad: 4 },
    { num: 3, scope: '.workspace', text: '撤回', selector: 'button', exact: false, pad: 4 },
  ])
  if (await clickButtonByText(page, '编辑', '.workspace', true)) {
    await sleep(2500)
    await captureFull(page, path.join(MANUAL_DIR, 'bi-dashboard-edit.png'), [
      { num: 1, scope: '.workspace', text: '图表', selector: 'button', exact: false, pad: 4 },
      { num: 2, scope: '.workspace', text: '样式', selector: 'button', exact: false, pad: 4 },
      { num: 3, scope: '.workspace', text: '保存', selector: 'button', exact: false, pad: 4 },
    ])
  }

  // 4c. BI 数据大屏（深空蓝智慧工厂大屏！）
  await clickMenu(page, '数据大屏', '数据大屏')
  await clickTreeExpandAndItem(page, '智慧工厂大屏', '智慧工厂 · 生产与质量监测中心')
  await sleep(3000)
  await captureFull(page, path.join(PUBLIC_IMAGES, '17-bi-screens.png'))
  await captureFull(page, path.join(MANUAL_DIR, 'bi-screen-view.png'))
  if (await clickButtonByText(page, '编辑', '.workspace', false)) {
    await sleep(2800)
    await captureFull(page, path.join(MANUAL_DIR, 'bi-screen-edit.png'), [
      { num: 1, scope: '.workspace', text: '保存', selector: 'button', exact: false, pad: 4 },
    ])
  }

  // 5. 智能问数
  await clickMenu(page, '智能问数', '知识库')
  await clickTreeExpandAndItem(page, '生产质量知识库', '生产质量知识库')
  await sleep(1000)
  await captureFull(page, path.join(PUBLIC_IMAGES, '23-askdata-knowledge.png'))
  await captureFull(page, path.join(MANUAL_DIR, 'ask-knowledge.png'), [
    { num: 1, scope: '.workspace', text: '新增', selector: 'button', exact: false, pad: 4 },
    { num: 2, scope: '.workspace', text: '导入', selector: 'button', exact: false, pad: 4 },
    { num: 3, scope: '.workspace', text: '召回调试', selector: 'button', exact: false, pad: 4 },
  ])

  // Sync hero shots to repo root docs/images/ for README.md
  for (const f of ['00-home.png', '01-login.png', '17-bi-screens.png', '19-task-studio.png', '20-bi-dashboard.png', '22-bi-datasets.png', '23-askdata-knowledge.png']) {
    const src = path.join(PUBLIC_IMAGES, f)
    if (fs.existsSync(src)) fs.copyFileSync(src, path.join(SAFE_ROOT_IMAGES, f))
  }

  await browser.close()
  console.log('ALL REFINED CAPTURES DONE! Synced to', SAFE_ROOT_IMAGES)
}

main().catch(err => { console.error(err); process.exit(1) })
