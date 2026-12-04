import { mergeChartFilters } from './bi-chart-model.js'
import { buildDecorationQueryConfig } from './bi-decoration-model.js'

/** Pure sheet collection and DOM-to-PNG/PDF export helpers for BI screens and dashboards. */

export function sanitizeExportFilename(name, fallback = 'bi-export') {
  const clean = String(name || '').replace(/[\\/:*?"<>|]/g, '_').trim()
  return clean ? clean.slice(0, 80) : fallback
}

export function collectScreenExportSheets(snapshot) {
  if (!snapshot || !Array.isArray(snapshot.pages) || !snapshot.pages.length) return []
  const page = snapshot.pages.find(p => p.id === snapshot.activePageId) || snapshot.pages[0]
  if (!page || !Array.isArray(page.items)) return []

  const filterWidgets = Array.isArray(snapshot.filterWidgets) ? snapshot.filterWidgets : []
  const linkageState = snapshot.linkageState ?? []
  const sheets = []

  for (const item of page.items) {
    if (!item || item.hidden) continue
    if (item.type === 'chart' && item.chart?.datasetId && item.chart?.queryConfig) {
      sheets.push({
        name: item.chart.name || item.name || '图表数据',
        datasetId: item.chart.datasetId,
        queryConfig: item.chart.queryConfig,
        extraFilters: mergeChartFilters(filterWidgets, item.id, linkageState),
      })
    } else if (['kpi-badge', 'ring'].includes(item.type) && item.dataMode === 'dataset') {
      const queryConfig = buildDecorationQueryConfig(item)
      if (queryConfig) {
        sheets.push({
          name: item.text || item.name || '指标数据',
          datasetId: item.datasetId,
          queryConfig,
          extraFilters: mergeChartFilters(filterWidgets, item.id, linkageState),
        })
      }
    }
  }
  return sheets
}

export function collectDashboardExportSheets(snapshot) {
  if (!snapshot || !Array.isArray(snapshot.layout)) return []
  const charts = snapshot.charts || {}
  const filterWidgets = Array.isArray(snapshot.filterWidgets) ? snapshot.filterWidgets : []
  const linkageState = snapshot.linkageState ?? []
  const sheets = []

  for (const item of snapshot.layout) {
    if (!item || item.type !== 'chart') continue
    const chart = charts[item.chartKey]
    if (!chart?.datasetId || !chart?.queryConfig) continue
    sheets.push({
      name: chart.name || '图表数据',
      datasetId: chart.datasetId,
      queryConfig: chart.queryConfig,
      extraFilters: mergeChartFilters(filterWidgets, item.chartKey, linkageState),
    })
  }
  return sheets
}

function triggerDataUrlDownload(dataUrl, filename) {
  const link = document.createElement('a')
  link.href = dataUrl
  link.download = filename
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
}

async function captureElementPng(el, options = {}) {
  if (!el) throw new Error('未找到可导出的画布区域')
  const { toPng } = await import('html-to-image')
  const width = options.width || el.scrollWidth || el.clientWidth
  const height = options.height || el.scrollHeight || el.clientHeight
  const captureOpts = {
    cacheBust: true,
    pixelRatio: options.pixelRatio ?? 2,
    width,
    height,
    style: options.resetTransform
      ? { transform: 'scale(1)', transformOrigin: 'top left' }
      : undefined,
    filter: node => !node?.classList?.contains('widget-ops') && !node?.classList?.contains('resize-grip'),
  }
  const dataUrl = await toPng(el, captureOpts)
  return { dataUrl, width, height }
}

export async function exportElementToPng(el, filename, options = {}) {
  const safeName = sanitizeExportFilename(filename)
  const { dataUrl } = await captureElementPng(el, options)
  triggerDataUrlDownload(dataUrl, `${safeName}.png`)
}

export async function exportElementToPdf(el, filename, options = {}) {
  const safeName = sanitizeExportFilename(filename)
  const { dataUrl, width, height } = await captureElementPng(el, options)
  const { jsPDF } = await import('jspdf')
  const orientation = width >= height ? 'landscape' : 'portrait'
  const pdf = new jsPDF({
    orientation,
    unit: 'px',
    format: [Math.max(width, 320), Math.max(height, 240)],
    hotfixes: ['px_scaling'],
  })
  pdf.addImage(dataUrl, 'PNG', 0, 0, width, height)
  pdf.save(`${safeName}.pdf`)
}
