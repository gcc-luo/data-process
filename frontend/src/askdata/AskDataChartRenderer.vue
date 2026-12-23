<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import * as echarts from 'echarts'

const props = defineProps({
  columns: { type: Array, default: () => [] },
  rows: { type: Array, default: () => [] },
  chartSpec: { type: Object, default: null },
  title: { type: String, default: '' },
})

const MODE_LABELS = Object.freeze({
  KPI: '指标卡',
  LINE: '折线图',
  BAR: '柱状图',
  PIE: '饼图',
  TABLE: '明细表',
})

const PALETTE = ['#1668DC', '#38BDF8', '#0D9488', '#D97706', '#0284C7', '#3B82F6', '#64748B', '#DC2626']

const chartContainer = ref(null)
const chartInstance = shallowRef(null)
let resizeObserver = null

function parseNumeric(value) {
  if (value === null || value === undefined || value === '' || typeof value === 'boolean') return null
  const num = Number(value)
  return Number.isFinite(num) ? num : null
}

function formatNumber(num) {
  if (num === null || num === undefined || !Number.isFinite(num)) return '--'
  return num.toLocaleString(undefined, { maximumFractionDigits: 4 })
}

function formatAxisLabel(value) {
  if (value === null || value === undefined || value === '') return '(空)'
  return String(value)
}

function formatCell(value, colType) {
  if (value === null || value === undefined || value === '') return '--'
  if (colType === 'NUMBER') {
    const num = parseNumeric(value)
    return num !== null ? formatNumber(num) : String(value)
  }
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (typeof value === 'object') return JSON.stringify(value)
  return String(value)
}

const hasRows = computed(() => Array.isArray(props.rows) && props.rows.length > 0)

const normalizedColumns = computed(() => {
  if (Array.isArray(props.columns) && props.columns.length > 0) {
    return props.columns
      .filter(c => c && c.name)
      .map(c => ({ name: c.name, type: String(c.type || 'TEXT').toUpperCase() }))
  }
  const first = hasRows.value ? props.rows[0] : null
  if (!first || typeof first !== 'object') return []
  return Object.keys(first).map(name => ({
    name,
    type: parseNumeric(first[name]) !== null ? 'NUMBER' : 'TEXT',
  }))
})

const columnNames = computed(() => new Set(normalizedColumns.value.map(c => c.name)))

const numericColumns = computed(() => {
  const tagged = normalizedColumns.value.filter(c => c.type === 'NUMBER')
  if (tagged.length > 0) return tagged
  if (!hasRows.value) return []
  return normalizedColumns.value.filter(c =>
    props.rows.some(r => parseNumeric(r?.[c.name]) !== null),
  )
})

const categoricalColumns = computed(() => {
  const numericSet = new Set(numericColumns.value.map(c => c.name))
  return normalizedColumns.value.filter(c => !numericSet.has(c.name))
})

const resolvedXField = computed(() => {
  const specX = props.chartSpec?.xField
  if (specX && columnNames.value.has(specX)) return specX
  const timeCol = categoricalColumns.value.find(c => c.type === 'TIME')
  if (timeCol) return timeCol.name
  return categoricalColumns.value[0]?.name || null
})

const resolvedYFields = computed(() => {
  const specY = Array.isArray(props.chartSpec?.yFields)
    ? props.chartSpec.yFields.filter(name => name && columnNames.value.has(name))
    : []
  if (specY.length > 0) return specY
  return numericColumns.value.map(c => c.name)
})

const availableModes = computed(() => {
  if (!hasRows.value) {
    return [{ key: 'TABLE', label: MODE_LABELS.TABLE }]
  }
  const modes = []
  const hasNumeric = numericColumns.value.length >= 1 && resolvedYFields.value.length >= 1
  const hasCategory = Boolean(resolvedXField.value)

  if (props.rows.length === 1 && hasNumeric) {
    modes.push({ key: 'KPI', label: MODE_LABELS.KPI })
  }
  if (hasNumeric && hasCategory) {
    modes.push({ key: 'LINE', label: MODE_LABELS.LINE })
    modes.push({ key: 'BAR', label: MODE_LABELS.BAR })
    modes.push({ key: 'PIE', label: MODE_LABELS.PIE })
  }
  modes.push({ key: 'TABLE', label: MODE_LABELS.TABLE })
  return modes
})

function resolveDefaultType() {
  const preferred = props.chartSpec?.chartType
  if (preferred === 'PIE' && props.rows.length > 12 && availableModes.value.some(m => m.key === 'BAR')) {
    return 'BAR'
  }
  if (preferred && availableModes.value.some(m => m.key === preferred)) {
    return preferred
  }
  return 'TABLE'
}

const activeType = ref(resolveDefaultType())

const effectiveTitle = computed(() => props.title || props.chartSpec?.title || '查询结果')
const isEchartsMode = computed(() => hasRows.value && ['LINE', 'BAR', 'PIE'].includes(activeType.value))

const kpiData = computed(() => {
  if (activeType.value !== 'KPI' || !hasRows.value) return null
  const row = props.rows[0] || {}
  const primaryField = resolvedYFields.value[0] || numericColumns.value[0]?.name
  if (!primaryField) return null
  const primaryNum = parseNumeric(row[primaryField])
  const extras = normalizedColumns.value
    .filter(c => c.name !== primaryField)
    .map(c => ({
      name: c.name,
      value: formatCell(row[c.name], c.type),
    }))
  return {
    label: primaryField,
    value: primaryNum !== null ? formatNumber(primaryNum) : formatCell(row[primaryField], 'TEXT'),
    extras,
  }
})

function disposeChart() {
  if (chartInstance.value) {
    chartInstance.value.dispose()
    chartInstance.value = null
  }
}

function buildOption() {
  const xField = resolvedXField.value
  const yFields = resolvedYFields.value
  const xLabels = props.rows.map(row => formatAxisLabel(row?.[xField]))

  if (activeType.value === 'PIE') {
    const metric = yFields[0]
    const rawPieData = props.rows.map(row => ({
      name: formatAxisLabel(row?.[xField]),
      value: parseNumeric(row?.[metric]) ?? 0,
    }))
    let pieData = rawPieData
    if (rawPieData.length > 8) {
      const sorted = [...rawPieData].sort((a, b) => b.value - a.value)
      const top = sorted.slice(0, 7)
      const otherSum = sorted.slice(7).reduce((acc, item) => acc + item.value, 0)
      pieData = [...top, { name: '其他', value: otherSum }]
    }
    return {
      color: PALETTE,
      tooltip: { trigger: 'item', formatter: '{a}<br/>{b}: {c} ({d}%)' },
      legend: { bottom: 0, type: 'scroll' },
      series: [
        {
          name: metric,
          type: 'pie',
          radius: ['40%', '68%'],
          center: ['50%', '45%'],
          avoidLabelOverlap: true,
          itemStyle: { borderRadius: 4, borderColor: '#ffffff', borderWidth: 2 },
          label: { formatter: '{b}: {d}%' },
          data: pieData,
        },
      ],
    }
  }

  const isLine = activeType.value === 'LINE'
  const showLegend = yFields.length > 1
  return {
    color: PALETTE,
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: isLine ? 'line' : 'shadow' },
    },
    legend: showLegend ? { top: 0, type: 'scroll' } : undefined,
    grid: {
      left: 16,
      right: 16,
      top: showLegend ? 36 : 16,
      bottom: 16,
      containLabel: true,
    },
    xAxis: {
      type: 'category',
      boundaryGap: !isLine,
      data: xLabels,
      axisLabel: {
        hideOverlap: true,
        rotate: xLabels.length > (isLine ? 10 : 8) ? 30 : 0,
      },
    },
    yAxis: {
      type: 'value',
      splitLine: { lineStyle: { type: 'dashed', color: '#e2e8f0' } },
    },
    series: yFields.map(field => ({
      name: field,
      type: isLine ? 'line' : 'bar',
      smooth: isLine ? true : undefined,
      showSymbol: isLine ? props.rows.length <= 30 : undefined,
      barMaxWidth: isLine ? undefined : 36,
      itemStyle: isLine ? undefined : { borderRadius: [4, 4, 0, 0] },
      data: props.rows.map(row => parseNumeric(row?.[field])),
    })),
  }
}

function renderChart() {
  if (!isEchartsMode.value) {
    disposeChart()
    return
  }
  const el = chartContainer.value
  if (!el) return
  if (!chartInstance.value) {
    chartInstance.value = echarts.init(el)
  }
  chartInstance.value.setOption(buildOption(), true)
  if (el.clientWidth > 0 && el.clientHeight > 0) {
    chartInstance.value.resize()
  }
}

watch(
  [() => props.chartSpec, () => props.rows, () => props.columns],
  async () => {
    activeType.value = resolveDefaultType()
    await nextTick()
    renderChart()
  },
  { deep: true },
)

watch(activeType, async () => {
  await nextTick()
  renderChart()
})

onMounted(async () => {
  resizeObserver = new ResizeObserver(() => {
    if (chartInstance.value && chartContainer.value && chartContainer.value.clientWidth > 0) {
      chartInstance.value.resize()
    }
  })
  if (chartContainer.value) {
    resizeObserver.observe(chartContainer.value)
  }
  await nextTick()
  renderChart()
})

onBeforeUnmount(() => {
  if (resizeObserver) {
    resizeObserver.disconnect()
    resizeObserver = null
  }
  disposeChart()
})
</script>

<template>
  <div class="askdata-chart-card">
    <div class="askdata-chart-header">
      <span class="askdata-chart-title">{{ effectiveTitle }}</span>
      <div v-if="availableModes.length > 1" class="askdata-mode-pills" role="tablist">
        <button
          v-for="mode in availableModes"
          :key="mode.key"
          type="button"
          class="askdata-mode-pill"
          :class="{ active: activeType === mode.key }"
          @click="activeType = mode.key"
        >
          {{ mode.label }}
        </button>
      </div>
    </div>

    <div v-if="!hasRows" class="askdata-chart-empty">
      <el-empty description="暂无查询结果" :image-size="64" />
    </div>

    <div v-else-if="activeType === 'KPI' && kpiData" class="askdata-kpi-card">
      <div class="askdata-kpi-label">{{ kpiData.label }}</div>
      <div class="askdata-kpi-value">{{ kpiData.value }}</div>
      <div v-if="kpiData.extras.length" class="askdata-kpi-extras">
        <span v-for="item in kpiData.extras" :key="item.name" class="askdata-kpi-extra-item">
          {{ item.name }}：{{ item.value }}
        </span>
      </div>
    </div>

    <div v-else-if="activeType === 'TABLE'" class="askdata-table-wrap">
      <el-table :data="rows" max-height="320" border stripe size="small" style="width: 100%">
        <el-table-column
          v-for="col in normalizedColumns"
          :key="col.name"
          :prop="col.name"
          :label="col.name"
          :min-width="col.type === 'NUMBER' ? 110 : 130"
          :align="col.type === 'NUMBER' ? 'right' : 'left'"
          show-overflow-tooltip
        >
          <template #default="{ row }">
            <span>{{ formatCell(row?.[col.name], col.type) }}</span>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <div v-show="isEchartsMode" ref="chartContainer" class="askdata-echarts-box"></div>
  </div>
</template>

<style scoped>
.askdata-chart-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px 14px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #ffffff;
}

.askdata-chart-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.askdata-chart-title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.askdata-mode-pills {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px;
  border-radius: 8px;
  background: #f1f5f9;
}

.askdata-mode-pill {
  border: none;
  background: transparent;
  color: #64748b;
  font-size: 12px;
  line-height: 1;
  padding: 5px 10px;
  border-radius: 6px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.askdata-mode-pill:hover {
  color: #1e293b;
}

.askdata-mode-pill.active {
  background: #ffffff;
  color: #2563eb;
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
}

.askdata-chart-empty {
  padding: 12px 0;
}

.askdata-kpi-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 148px;
  padding: 20px 16px;
  border-radius: 8px;
  background: linear-gradient(135deg, #f8fafc 0%, #eff6ff 100%);
  gap: 8px;
}

.askdata-kpi-label {
  font-size: 13px;
  color: #64748b;
  font-weight: 500;
}

.askdata-kpi-value {
  font-size: 34px;
  font-weight: 700;
  color: #1d4ed8;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}

.askdata-kpi-extras {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px 16px;
  margin-top: 4px;
}

.askdata-kpi-extra-item {
  font-size: 12px;
  color: #475569;
}

.askdata-table-wrap {
  width: 100%;
}

.askdata-echarts-box {
  width: 100%;
  height: 290px;
}
</style>
