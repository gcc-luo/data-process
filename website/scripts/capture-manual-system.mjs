// 重截 README「系统管理」六张界面截图（部门/角色/用户/菜单/审计记录/权限）
// 运行：node scripts/capture-manual-system.mjs
// 前置：应用已启动（默认 http://127.0.0.1:5173，管理员 admin/admin）
import puppeteer from 'puppeteer-core'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const BASE_URL = process.env.APP_URL || 'http://127.0.0.1:5173'
const USER = process.env.APP_USER || 'admin'
const PASS = process.env.APP_PASS || 'admin'

const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url))
const PUBLIC_IMAGES = path.resolve(SCRIPT_DIR, '../docs/public/images')
const ROOT_DOCS_IMAGES = path.resolve(SCRIPT_DIR, '../../docs/images')

const CHROME = process.env.CHROME_PATH || [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
].find(p => fs.existsSync(p))

const sleep = ms => new Promise(r => setTimeout(r, ms))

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

async function dismissTour(page) {
  await page.keyboard.press('Escape')
  await page.evaluate(() => {
    document.querySelectorAll('.driver-overlay, .driver-popover').forEach(el => el.remove())
  })
  await sleep(200)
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

async function capturePair(page, name) {
  const pubPath = path.join(PUBLIC_IMAGES, name)
  await page.screenshot({ path: pubPath })
  fs.mkdirSync(ROOT_DOCS_IMAGES, { recursive: true })
  fs.copyFileSync(pubPath, path.join(ROOT_DOCS_IMAGES, name))
  console.log('CAPTURED:', name)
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

  await page.goto(BASE_URL, { waitUntil: 'networkidle2' })
  await sleep(1000)
  await page.type('input[placeholder="用户名"]', USER)
  await page.type('input[placeholder="密码"]', PASS)
  await clickButtonByText(page, '登录', 'body', false, 2500)
  await dismissTour(page)

  const pages = [
    ['部门管理', '05-departments.png'],
    ['角色管理', '06-roles.png'],
    ['用户管理', '07-users.png'],
    ['菜单管理', '08-menus.png'],
  ]
  for (const [sub, name] of pages) {
    await clickMenu(page, '系统管理', sub)
    await sleep(1300)
    await dismissTour(page)
    await capturePair(page, name)
  }

  // 审计记录：保留旧图构图（列表 + 审计详情弹窗）
  await clickMenu(page, '系统管理', '审计记录')
  await sleep(1400)
  await dismissTour(page)
  const opened = await page.evaluate(() => {
    const rows = [...document.querySelectorAll('.el-table__body-wrapper tbody tr')]
    for (const row of rows) {
      const btn = [...row.querySelectorAll('button')].find(b => (b.textContent || '').trim() === '查看' && b.getBoundingClientRect().width > 0)
      if (btn) { btn.click(); return true }
    }
    return false
  })
  if (opened) {
    await sleep(900)
    await capturePair(page, '09-audit.png')
    await closeDialogs(page)
  } else {
    console.warn('未找到审计记录「查看」按钮，回退为列表截图')
    await capturePair(page, '09-audit.png')
  }

  await clickMenu(page, '系统管理', '权限管理')
  await sleep(1300)
  await dismissTour(page)
  await capturePair(page, '10-permissions.png')

  await browser.close()
}

main().catch((e) => { console.error(e); process.exit(1) })
