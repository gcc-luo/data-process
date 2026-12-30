// 架构图公共方法：Ant Design 图标转 SVG、用本机 Chrome/Edge 把 HTML 渲染为 2 倍分辨率 PNG
import icons from '@ant-design/icons-svg'
import puppeteer from 'puppeteer-core'
import fs from 'node:fs'
import path from 'node:path'

/** Ant Design 图标转为内联 SVG */
export function icon(name, size = 24, color = '#fff') {
  const def = icons[name]
  if (!def) throw new Error(`图标不存在：${name}`)
  const renderNode = (node) => {
    const attrs = Object.entries(node.attrs || {}).map(([k, v]) => `${k}="${v}"`).join(' ')
    return `<${node.tag} ${attrs}>${(node.children || []).map(renderNode).join('')}</${node.tag}>`
  }
  const { attrs, children } = def.icon
  return `<svg viewBox="${attrs.viewBox}" width="${size}" height="${size}" fill="${color}">${children.map(renderNode).join('')}</svg>`
}

const CHROME = process.env.CHROME_PATH || [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium'
].find((p) => fs.existsSync(p))

/** 渲染 HTML 为 PNG（2 倍分辨率），宽度取页面中 #canvas 的尺寸 */
export async function render(html, outPath) {
  if (!CHROME) throw new Error('找不到 Chrome/Edge，请设置环境变量 CHROME_PATH')
  fs.mkdirSync(path.dirname(outPath), { recursive: true })
  const browser = await puppeteer.launch({ executablePath: CHROME, headless: true })
  try {
    const page = await browser.newPage()
    await page.setViewport({ width: 2200, height: 1400, deviceScaleFactor: 2 })
    await page.setContent(html, { waitUntil: 'load' })
    const el = await page.$('#canvas')
    await el.screenshot({ path: outPath, omitBackground: false })
    console.log('已生成', outPath)
  } finally {
    await browser.close()
  }
}

export const FONT = `-apple-system, BlinkMacSystemFont, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', 'Noto Sans CJK SC', sans-serif`
