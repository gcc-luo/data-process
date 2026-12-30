<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, useId, watch } from 'vue'
import * as echarts from 'echarts'
import { PivotSheet, TableSheet } from '@antv/s2'
import { biDashboardApi } from './bi-dashboard-api.js'
import { buildEChartsOption, buildKpiView, buildLiquidView, buildS2Config, buildScrollTableView } from './bi-chart-model.js'
import { registerChinaMap } from './bi-china-map.js'

const props = defineProps({
  queryData: { type: Function, default: biDashboardApi.queryChartData },
  chart: { type: Object, required: true },
  extraFilters: { type: Array, default: () => [] },
  theme: { type: [String, Object], default: 'light' },
  refreshKey: { type: Number, default: 0 },
  interactive: { type: Boolean, default: true },
})
const emit = defineEmits(['select', 'loaded', 'jump', 'error'])

const uid = useId().replace(/[^a-zA-Z0-9_-]/g, '')
const container = ref(null)
const loading = ref(false)
const errorText = ref('')
const result = ref(null)
const drillPath = ref([])
const chartInstance = shallowRef(null)
const sheetInstance = shallowRef(null)
let observer = null
let requestSeq = 0

const themeClass = computed(() => (typeof props.theme === 'object' && props.theme ? (props.theme.chartDark ? 'theme-dark' : 'theme-light') : `theme-${props.theme}`))
const chartType = computed(() => props.chart?.chartType || 'BAR')
const isEcharts = computed(() => !['KPI', 'TABLE', 'PIVOT', 'SCROLL_TABLE', 'LIQUID'].includes(chartType.value))
const isSheet = computed(() => chartType.value === 'TABLE' || chartType.value === 'PIVOT')
const styleConfig = computed(() => props.chart?.styleConfig || {})
const kpi = computed(() => (chartType.value === 'KPI' && result.value ? buildKpiView(result.value, styleConfig.value) : null))
const liquid = computed(() => (chartType.value === 'LIQUID' && result.value ? buildLiquidView(result.value, styleConfig.value) : null))
const scrollTable = computed(() => (chartType.value === 'SCROLL_TABLE' && result.value ? buildScrollTableView(result.value, styleConfig.value) : null))
const shouldScrollLoop = computed(() => Boolean(scrollTable.value && scrollTable.value.rows.length > scrollTable.value.visibleRows))
const scrollDurationSec = computed(() => {
  if (!scrollTable.value) return '12s'
  const totalPx = scrollTable.value.rows.length * scrollTable.value.rowHeight
  return `${Math.max(4, +(totalPx / scrollTable.value.speed).toFixed(1))}s`
})
const liquidLevelY = computed(() => {
  const ratio = liquid.value ? liquid.value.ratio : 0
  return Math.round(182 - ratio * 164)
})
const liquidAccent = computed(() => {
  if (typeof props.theme === 'object' && props.theme?.accent) return props.theme.accent
  return '#3b82f6'
})
const displayedKpiValue = ref('--')
let kpiRafId = null

function updateKpiDisplay(view) {
  if (kpiRafId != null) {
    cancelAnimationFrame(kpiRafId)
    kpiRafId = null
  }
  if (!view || !view.hasData) {
    displayedKpiValue.value = '--'
    return
  }
  const animate = styleConfig.value.animateValue !== false
  const reduceMotion = typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
  const targetNum = typeof view.value === 'number' ? view.value : Number(view.value)
  if (!animate || reduceMotion || !Number.isFinite(targetNum)) {
    displayedKpiValue.value = view.formattedValue
    return
  }
  const prefix = styleConfig.value.kpiPrefix ?? ''
  const suffix = styleConfig.value.kpiSuffix ?? ''
  const rawDec = Number(styleConfig.value.kpiDecimals)
  const decimals = Number.isInteger(rawDec) && rawDec >= 0 ? rawDec : 0
  const start = performance.now()
  const duration = 650
  const tick = now => {
    const t = Math.min(1, (now - start) / duration)
    const eased = 1 - Math.pow(1 - t, 3)
    const cur = (targetNum * eased).toLocaleString('en-US', {
      minimumFractionDigits: decimals,
      maximumFractionDigits: decimals,
    })
    displayedKpiValue.value = `${prefix}${cur}${suffix}`
    if (t < 1) {
      kpiRafId = requestAnimationFrame(tick)
    } else {
      displayedKpiValue.value = view.formattedValue
      kpiRafId = null
    }
  }
  kpiRafId = requestAnimationFrame(tick)
}

watch(kpi, updateKpiDisplay, { immediate: true })
const drillFields = computed(() => props.chart?.queryConfig?.drillFields || [])
const showTitle = computed(() => styleConfig.value.showTitle !== false)
const canDrillDown = computed(() => drillFields.value.length > 0 && drillPath.value.length < drillFields.value.length)
const jump = computed(() => (styleConfig.value.jumpUrl ? styleConfig.value : null))

function currentDrillField() {
  if (drillFields.value.length > 0) {
    return result.value?.activeDrillField || drillFields.value[Math.min(drillPath.value.length, drillFields.value.length - 1)]
  }
  return props.chart?.queryConfig?.dimensions?.[0]?.field || null
}

async function load() {
  if (!props.chart?.datasetId) return
  const seq = ++requestSeq
  loading.value = true
  errorText.value = ''
  try {
    const data = await props.queryData({
      datasetId: props.chart.datasetId,
      queryConfig: props.chart.queryConfig,
      extraFilters: props.extraFilters,
      drillPath: drillPath.value,
    })
    if (seq !== requestSeq) return
    result.value = data
    emit('loaded', data)
    await nextTick()
    render()
  } catch (error) {
    if (seq !== requestSeq) return
    result.value = null
    disposeViews()
    errorText.value = error?.message || '图表数据查询失败'
    emit('error', errorText.value)
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function disposeViews() {
  if (chartInstance.value) {
    chartInstance.value.dispose()
    chartInstance.value = null
  }
  if (sheetInstance.value) {
    sheetInstance.value.destroy()
    sheetInstance.value = null
  }
}

function render() {
  const el = container.value
  if (!el || !result.value) return
  if (isEcharts.value) {
    if (sheetInstance.value) disposeViews()
    if (chartType.value === 'MAP') registerChinaMap(echarts)
    if (!chartInstance.value) {
      chartInstance.value = echarts.init(el)
      chartInstance.value.on('click', params => {
        if (!props.interactive) return
        const value = params.name ?? params.value?.[0]
        if (value === undefined || value === null) return
        if (canDrillDown.value) drillDown(String(value))
        else onSelect(String(value))
      })
    }
    chartInstance.value.setOption(buildEChartsOption(chartType.value, result.value, styleConfig.value, props.theme), true)
    chartInstance.value.resize()
  } else if (isSheet.value) {
    if (chartInstance.value) disposeViews()
    if (sheetInstance.value) sheetInstance.value.destroy()
    const { dataCfg, options } = buildS2Config(chartType.value, result.value, styleConfig.value)
    const width = Math.max(el.clientWidth, 120)
    const height = Math.max(el.clientHeight, 80)
    const Sheet = chartType.value === 'PIVOT' ? PivotSheet : TableSheet
    sheetInstance.value = new Sheet(el, dataCfg, { ...options, width, height, interaction: { hoverHighlight: true } })
    sheetInstance.value.render()
  } else {
    disposeViews()
  }
}

function onSelect(value) {
  const field = currentDrillField()
  if (field) emit('select', { chartId: props.chart.id, field, value })
}

function drillDown(value) {
  const field = currentDrillField()
  if (!field || !canDrillDown.value) return
  drillPath.value = [...drillPath.value, { field, value }]
  load()
}

function drillTo(depth) {
  drillPath.value = drillPath.value.slice(0, depth)
  load()
}

function openJump() {
  if (jump.value) emit('jump', { url: jump.value.jumpUrl, newWindow: jump.value.jumpNewWindow !== false })
}

function onResize() {
  if (chartInstance.value) chartInstance.value.resize()
  if (sheetInstance.value && container.value) {
    sheetInstance.value.changeSheetSize(container.value.clientWidth, container.value.clientHeight)
    sheetInstance.value.render(false)
  }
}

const querySignature = computed(() => JSON.stringify([
  props.chart?.datasetId,
  props.chart?.queryConfig,
  props.chart?.chartType,
  props.extraFilters,
  props.refreshKey,
]))
watch(querySignature, () => {
  drillPath.value = []
  load()
})
const styleSignature = computed(() => JSON.stringify([props.chart?.styleConfig, props.theme]))
watch(styleSignature, () => { if (result.value) render() })

onMounted(() => {
  observer = new ResizeObserver(onResize)
  if (container.value) observer.observe(container.value)
  load()
})
onBeforeUnmount(() => {
  requestSeq++
  if (kpiRafId != null) cancelAnimationFrame(kpiRafId)
  if (observer) observer.disconnect()
  disposeViews()
})

defineExpose({
  reload: load,
  drillDown,
  drillTo,
  getResult: () => result.value,
  getChartInstance: () => chartInstance.value,
})

function onScrollRowClick(row) {
  if (!props.interactive || !row) return
  const dimCol = scrollTable.value?.columns?.find(c => c.role === 'DIMENSION') || scrollTable.value?.columns?.[0]
  const raw = dimCol ? row[dimCol.key] : Object.values(row)[0]
  if (raw !== undefined && raw !== null) onSelect(String(raw))
}
</script>

<template>
  <div class="bi-renderer" :class="themeClass">
    <div v-if="showTitle || drillPath.length || jump" class="renderer-head">
      <span v-if="showTitle" class="renderer-title">{{ chart.name }}</span>
      <div v-if="drillPath.length" class="drill-crumbs">
        <a @click="drillTo(0)">全部</a>
        <template v-for="(step, i) in drillPath" :key="i">
          <span>/</span>
          <a @click="drillTo(i + 1)">{{ step.value }}</a>
        </template>
      </div>
      <el-button v-if="jump" link type="primary" size="small" @click="openJump">跳转</el-button>
    </div>
    <div class="renderer-body" v-loading="loading">
      <div v-if="errorText" class="renderer-error">{{ errorText }}</div>
      <div v-else-if="kpi" class="kpi-view">
        <div class="kpi-label">{{ kpi.label }}</div>
        <div class="kpi-value">{{ kpi.hasData ? displayedKpiValue : '--' }}</div>
        <div v-if="kpi.subMetrics.length" class="kpi-subs">
          <span v-for="m in kpi.subMetrics" :key="m.key">{{ m.label }}：{{ m.formattedValue }}</span>
        </div>
      </div>
      <div v-else-if="liquid" class="liquid-view" :style="{ '--liquid-accent': liquidAccent }">
        <svg class="liquid-svg" viewBox="0 0 200 200" aria-hidden="true">
          <defs>
            <clipPath :id="`${uid}-liq-clip`">
              <rect v-if="liquid.shape === 'rect'" x="20" y="20" width="160" height="160" rx="20" />
              <polygon v-else-if="liquid.shape === 'diamond'" points="100,12 188,100 100,188 12,100" />
              <circle v-else cx="100" cy="100" r="82" />
            </clipPath>
          </defs>
          <g :clip-path="`url(#${uid}-liq-clip)`">
            <rect x="0" y="0" width="200" height="200" fill="rgba(59, 130, 246, 0.08)" />
            <g :transform="`translate(0, ${liquidLevelY})`">
              <path class="liquid-wave wave-back" :fill="liquidAccent" fill-opacity="0.38"
                d="M 0 0 Q 50 -14 100 0 T 200 0 T 300 0 T 400 0 L 400 240 L 0 240 Z" />
              <path class="liquid-wave wave-front" :fill="liquidAccent" fill-opacity="0.72"
                d="M 0 4 Q 50 16 100 4 T 200 4 T 300 4 T 400 4 L 400 240 L 0 240 Z" />
            </g>
          </g>
          <rect v-if="liquid.shape === 'rect'" x="20" y="20" width="160" height="160" rx="20" fill="none" :stroke="liquidAccent" stroke-width="3" />
          <polygon v-else-if="liquid.shape === 'diamond'" points="100,12 188,100 100,188 12,100" fill="none" :stroke="liquidAccent" stroke-width="3" />
          <circle v-else cx="100" cy="100" r="84" fill="none" :stroke="liquidAccent" stroke-width="3" />
        </svg>
        <div class="liquid-overlay">
          <div class="liquid-percent">{{ liquid.formattedValue }}</div>
          <div class="liquid-label">{{ liquid.label }}</div>
        </div>
      </div>
      <div v-else-if="scrollTable" class="scroll-table" :style="{ '--st-row-h': `${scrollTable.rowHeight}px`, '--st-duration': scrollDurationSec }">
        <div class="scroll-head-row">
          <span v-if="scrollTable.showRowNumber" class="st-col st-idx">#</span>
          <span v-for="col in scrollTable.columns" :key="col.key" class="st-col" :title="col.label">{{ col.label }}</span>
        </div>
        <div class="scroll-viewport">
          <div v-if="!scrollTable.rows.length" class="st-empty">暂无明细数据</div>
          <div v-else class="scroll-track" :class="{ looping: shouldScrollLoop }">
            <div v-for="(row, idx) in scrollTable.rows" :key="`a-${idx}`" class="scroll-data-row" :class="{ alt: idx % 2 === 1 }" @click="onScrollRowClick(row)">
              <span v-if="scrollTable.showRowNumber" class="st-col st-idx">{{ idx + 1 }}</span>
              <span v-for="col in scrollTable.columns" :key="col.key" class="st-col" :title="String(row?.[col.key] ?? '')">{{ row?.[col.key] ?? '--' }}</span>
            </div>
            <template v-if="shouldScrollLoop">
              <div v-for="(row, idx) in scrollTable.rows" :key="`b-${idx}`" class="scroll-data-row" :class="{ alt: idx % 2 === 1 }" @click="onScrollRowClick(row)">
                <span v-if="scrollTable.showRowNumber" class="st-col st-idx">{{ idx + 1 }}</span>
                <span v-for="col in scrollTable.columns" :key="col.key" class="st-col" :title="String(row?.[col.key] ?? '')">{{ row?.[col.key] ?? '--' }}</span>
              </div>
            </template>
          </div>
        </div>
      </div>
      <div v-show="isEcharts || isSheet" ref="container" class="renderer-canvas" :class="{ hidden: errorText || kpi || liquid || scrollTable }"></div>
      <div v-if="interactive && canDrillDown && result?.rows?.length && isEcharts" class="drill-hint">
        <el-dropdown trigger="click" @command="drillDown">
          <el-button size="small" link type="primary">下钻</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-for="row in result.rows.slice(0, 30)" :key="String(Object.values(row)[0])"
                :command="String(Object.values(row)[0])">{{ Object.values(row)[0] ?? '(空)' }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </div>
  </div>
</template>

<style scoped>
.bi-renderer { display: flex; flex-direction: column; width: 100%; height: 100%; min-height: 0; background: transparent; }
.bi-renderer { color: var(--bi-text, inherit); }
.renderer-head { display: flex; align-items: center; gap: 8px; padding: 6px 10px 0; flex: none; }
.renderer-title { font-weight: 600; font-size: var(--bi-title-size, 14px); color: var(--bi-title, inherit); }
.drill-crumbs { display: flex; gap: 4px; font-size: 12px; margin-left: auto; }
.drill-crumbs a { color: var(--bi-accent, #3b82f6); cursor: pointer; }
.renderer-body { position: relative; flex: 1; min-height: 0; }
.renderer-canvas { width: 100%; height: 100%; }
.renderer-canvas.hidden { display: none; }
.renderer-error { padding: 12px; color: #dc2626; font-size: 12px; word-break: break-all; }
.kpi-view { display: flex; flex-direction: column; align-items: center; justify-content: center; height: 100%; gap: 6px; }
.kpi-label { font-size: 13px; opacity: .7; }
.kpi-value { font-size: 34px; font-weight: 700; color: var(--bi-accent, #3b82f6); }
.kpi-subs { display: flex; gap: 12px; font-size: 12px; opacity: .75; }
.drill-hint { position: absolute; top: 0; right: 8px; }

.liquid-view { position: relative; width: 100%; height: 100%; display: grid; place-items: center; padding: 8px; box-sizing: border-box; }
.liquid-svg { width: min(100%, 220px); height: min(100%, 220px); max-height: 100%; filter: drop-shadow(0 0 8px color-mix(in srgb, var(--liquid-accent) 40%, transparent)); }
.liquid-wave { will-change: transform; }
.wave-front { animation: bi-wave 4s linear infinite; }
.wave-back { animation: bi-wave 6.5s linear infinite reverse; }
.liquid-overlay { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; pointer-events: none; }
.liquid-percent { font-size: 26px; font-weight: 700; color: #ffffff; text-shadow: 0 1px 6px rgba(15, 23, 42, .55); }
.liquid-label { font-size: 12px; opacity: .88; margin-top: 2px; color: var(--bi-text, #1e293b); }
.theme-dark .liquid-label { color: #e2e8f0; }

.scroll-table { display: flex; flex-direction: column; width: 100%; height: 100%; min-height: 0; padding: 6px 8px 8px; box-sizing: border-box; font-size: 12px; }
.scroll-head-row {
  display: flex; align-items: center; flex: none; height: var(--st-row-h, 36px); padding: 0 8px; font-weight: 600;
  background: color-mix(in srgb, var(--bi-accent, #3b82f6) 16%, transparent);
  border-bottom: 1px solid color-mix(in srgb, var(--bi-accent, #3b82f6) 35%, transparent);
  color: var(--bi-title, inherit); border-radius: 4px 4px 0 0;
}
.scroll-viewport { flex: 1; min-height: 0; overflow: hidden; position: relative; }
.scroll-track { display: flex; flex-direction: column; }
.scroll-track.looping { animation: bi-scroll-up var(--st-duration, 12s) linear infinite; }
.scroll-viewport:hover .scroll-track.looping { animation-play-state: paused; }
.scroll-data-row {
  display: flex; align-items: center; height: var(--st-row-h, 36px); padding: 0 8px; cursor: pointer;
  border-bottom: 1px solid rgba(148, 163, 184, .16); transition: background .15s;
}
.scroll-data-row.alt { background: rgba(148, 163, 184, .06); }
.scroll-data-row:hover { background: color-mix(in srgb, var(--bi-accent, #3b82f6) 12%, transparent); }
.st-col { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; padding: 0 6px; }
.st-idx { flex: none; width: 42px; text-align: center; opacity: .75; }
.st-empty { height: 100%; display: grid; place-items: center; opacity: .6; }

@keyframes bi-wave {
  from { transform: translateX(0); }
  to { transform: translateX(-200px); }
}
@keyframes bi-scroll-up {
  from { transform: translateY(0); }
  to { transform: translateY(-50%); }
}
</style>
