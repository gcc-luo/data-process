<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import * as echarts from 'echarts'
import { PivotSheet, TableSheet } from '@antv/s2'
import { biDashboardApi } from './bi-dashboard-api.js'
import { buildEChartsOption, buildKpiView, buildS2Config } from './bi-chart-model.js'

const props = defineProps({
  queryData: { type: Function, default: biDashboardApi.queryChartData },
  chart: { type: Object, required: true },
  extraFilters: { type: Array, default: () => [] },
  theme: { type: [String, Object], default: 'light' },
  refreshKey: { type: Number, default: 0 },
  interactive: { type: Boolean, default: true },
})
const emit = defineEmits(['select', 'loaded', 'jump', 'error'])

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
const isEcharts = computed(() => !['KPI', 'TABLE', 'PIVOT'].includes(chartType.value))
const isSheet = computed(() => chartType.value === 'TABLE' || chartType.value === 'PIVOT')
const styleConfig = computed(() => props.chart?.styleConfig || {})
const kpi = computed(() => (chartType.value === 'KPI' && result.value ? buildKpiView(result.value, styleConfig.value) : null))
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

watch(() => [props.chart?.datasetId, props.chart?.queryConfig, props.chart?.chartType, props.extraFilters, props.refreshKey], () => {
  drillPath.value = []
  load()
}, { deep: true })
watch(() => [props.chart?.styleConfig, props.theme], () => { if (result.value) render() }, { deep: true })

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

defineExpose({ reload: load, drillDown, drillTo })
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
      <div v-show="isEcharts || isSheet" ref="container" class="renderer-canvas" :class="{ hidden: errorText || kpi }"></div>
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
</style>
