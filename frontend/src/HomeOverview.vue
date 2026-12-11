<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import * as echarts from 'echarts'
import RefreshIcon from './RefreshIcon.vue'
import { menuIconPath } from './menu-icons.js'

const emit = defineEmits(['navigate'])

const range = ref(7)
const loading = ref(false)
const error = ref('')
const data = ref(null)
const trendTab = ref('processing')
const tableTab = ref('processing')

const chartEl = ref(null)
const chartInstance = shallowRef(null)
let chartObserver = null

async function loadOverview() {
  loading.value = true
  error.value = ''
  try {
    const response = await fetch(`/api/home/overview?days=${range.value}`, { credentials: 'same-origin' })
    if (!response.ok) {
      throw new Error(response.status === 401 ? '登录状态已失效，请重新登录' : '加载首页概览数据失败')
    }
    data.value = await response.json()
  } catch (err) {
    error.value = err?.message || '加载首页概览数据失败'
  } finally {
    loading.value = false
  }
}

function setRange(days) {
  if (range.value === days) return
  range.value = days
  void loadOverview()
}

function go(section, child = null) {
  emit('navigate', { section, child })
}

const allowedModules = computed(() => new Set(data.value?.allowedModules || []))
const hasModule = mod => allowedModules.value.has(mod)

const displayName = computed(() => {
  const user = data.value?.user
  return user?.nickname || user?.username || '用户'
})

const roleLabel = computed(() => {
  const roles = data.value?.user?.roles || []
  return roles.length ? roles.join('、') : '平台成员'
})

const businessModuleCount = computed(() => (data.value?.allowedModules || []).length)

const taskSuccessRateText = computed(() => {
  const rate = data.value?.processing?.successRate
  return rate == null ? '—' : `${rate}%`
})

const attentionList = computed(() => data.value?.attentionItems || [])

const kpiCards = computed(() => {
  const cards = []
  const d = data.value
  if (!d) return cards

  if (d.assets) {
    cards.push({
      key: 'assets',
      label: '数据资产',
      icon: 'assets',
      tone: 'blue',
      main: d.assets.dataSources,
      unit: '个数据源',
      subLeft: `对象 ${d.assets.dataObjects} · 字典 ${d.assets.dictionaries}`,
      subRight: `驱动 ${d.assets.drivers} 个`,
      subRightClass: '',
      section: 'assets',
      child: 'sources'
    })
  }
  if (d.processing) {
    const rate = d.processing.successRate
    cards.push({
      key: 'processing',
      label: '数据处理',
      icon: 'processing',
      tone: 'indigo',
      main: d.processing.totalTasks,
      unit: '个任务',
      subLeft: `已发布 ${d.processing.publishedTasks} · 定时 ${d.processing.scheduledTasks}`,
      subRight: rate == null ? `近 ${range.value} 日 ${d.processing.runsInRange} 次` : `成功率 ${rate}%`,
      subRightClass: rate == null ? '' : (rate >= 90 ? 'good' : 'bad'),
      section: 'processing',
      child: 'tasks'
    })
  }
  if (d.realtime) {
    cards.push({
      key: 'realtime',
      label: '实时同步',
      icon: 'pulse',
      tone: 'green',
      main: `${d.realtime.runningJobs} / ${d.realtime.totalJobs}`,
      unit: '运行中作业',
      subLeft: `已停止 ${d.realtime.stoppedJobs}`,
      subRight: d.realtime.errorJobs > 0 ? `异常 ${d.realtime.errorJobs}` : '运行正常',
      subRightClass: d.realtime.errorJobs > 0 ? 'bad' : 'good',
      section: 'realtime',
      child: null
    })
  }
  if (d.services) {
    const rate = d.services.successRate
    cards.push({
      key: 'services',
      label: '数据服务',
      icon: 'service',
      tone: 'teal',
      main: Number(d.services.callsInRange || 0).toLocaleString(),
      unit: `近 ${range.value} 日调用`,
      subLeft: `已发布 ${d.services.publishedServices} · 空间 ${d.services.spaces}`,
      subRight: rate == null ? '暂无调用' : `成功率 ${rate}%`,
      subRightClass: rate == null ? '' : (rate >= 95 ? 'good' : 'bad'),
      section: 'services',
      child: 'manage'
    })
  }
  if (d.bi) {
    cards.push({
      key: 'bi',
      label: '数据大屏',
      icon: 'bi',
      tone: 'orange',
      main: d.bi.dashboards + d.bi.screens,
      unit: '个分析看板',
      subLeft: `仪表板 ${d.bi.dashboards} · 大屏 ${d.bi.screens}`,
      subRight: `数据集 ${d.bi.datasets} · 分享 ${d.bi.shares}`,
      subRightClass: '',
      section: 'bi',
      child: 'dashboards'
    })
  }
  if (d.askdata) {
    cards.push({
      key: 'askdata',
      label: '智能问数',
      icon: 'askdata',
      tone: 'blue',
      main: Number(d.askdata.queriesInRange || 0).toLocaleString(),
      unit: `近 ${range.value} 日问答`,
      subLeft: `知识库 ${d.askdata.knowledgeItems} · 模型 ${d.askdata.models}`,
      subRight: `会话 ${d.askdata.sessionsInRange} 个`,
      subRightClass: '',
      section: 'askdata',
      child: 'chat'
    })
  }
  return cards
})

const trendTabs = computed(() => {
  const tabs = []
  if (hasModule('processing')) tabs.push({ key: 'processing', label: '数据处理执行趋势' })
  if (hasModule('services')) tabs.push({ key: 'services', label: '数据服务调用趋势' })
  if (hasModule('askdata')) tabs.push({ key: 'askdata', label: '智能问数活跃趋势' })
  return tabs
})

watch(trendTabs, tabs => {
  if (tabs.length && !tabs.some(t => t.key === trendTab.value)) {
    trendTab.value = tabs[0].key
  }
}, { immediate: true })

const tableTabs = computed(() => {
  const tabs = []
  if (hasModule('processing')) tabs.push({ key: 'processing', label: '数据处理运行', section: 'processing', child: 'tasks' })
  if (hasModule('realtime')) tabs.push({ key: 'realtime', label: '实时同步状态', section: 'realtime', child: null })
  if (hasModule('services')) tabs.push({ key: 'services', label: '热门数据服务', section: 'services', child: 'manage' })
  if (hasModule('system') && data.value?.system?.canReadAudit) {
    tabs.push({ key: 'system', label: '系统审计动态', section: 'system', child: 'audit' })
  }
  return tabs
})

watch(tableTabs, tabs => {
  if (tabs.length && !tabs.some(t => t.key === tableTab.value)) {
    tableTab.value = tabs[0].key
  }
}, { immediate: true })

const activeTableTabInfo = computed(() => tableTabs.value.find(t => t.key === tableTab.value))

const distributions = computed(() => {
  const list = []
  const d = data.value
  if (!d) return list

  if (d.assets) {
    const typeColors = { MYSQL: '#409eff', POSTGRESQL: '#67c23a', ORACLE: '#e6a23c', DAMENG: '#53a8ff', KINGBASE: '#13c2c2', SQLSERVER: '#909399' }
    const palette = ['#409eff', '#67c23a', '#e6a23c', '#53a8ff', '#909399']
    const sourceTotal = d.assets.dataSources || 0
    list.push({
      title: `数据源类型分布（共 ${sourceTotal} 个）`,
      total: sourceTotal,
      parts: (d.assets.sourceTypeDistribution || []).map((item, idx) => ({
        label: item.type || '其他',
        count: item.count,
        color: typeColors[String(item.type || '').toUpperCase()] || palette[idx % palette.length]
      }))
    })

    const assetObjTotal = d.assets.dataObjects + d.assets.dictionaries + d.assets.drivers
    list.push({
      title: `资产与驱动构成（共 ${assetObjTotal} 项）`,
      total: assetObjTotal,
      parts: [
        { label: '数据对象', count: d.assets.dataObjects, color: '#409eff' },
        { label: '数据字典', count: d.assets.dictionaries, color: '#67c23a' },
        { label: 'JDBC 驱动', count: d.assets.drivers, color: '#e6a23c' }
      ]
    })
  }

  if (d.services) {
    list.push({
      title: `数据服务状态分布（共 ${d.services.totalServices} 个）`,
      total: d.services.totalServices,
      parts: [
        { label: '已发布', count: d.services.publishedServices, color: '#67c23a' },
        { label: '草稿', count: d.services.draftServices, color: '#909399' },
        { label: '已下线', count: d.services.offlineServices, color: '#e6a23c' }
      ]
    })
  }

  if (d.bi) {
    const biTotal = d.bi.datasets + d.bi.dashboards + d.bi.screens
    list.push({
      title: `BI 分析资产构成（共 ${biTotal} 项）`,
      total: biTotal,
      parts: [
        { label: 'BI 数据集', count: d.bi.datasets, color: '#409eff' },
        { label: '仪表板', count: d.bi.dashboards, color: '#67c23a' },
        { label: '数据大屏', count: d.bi.screens, color: '#e6a23c' }
      ]
    })
  }

  if (d.askdata && list.length < 4) {
    list.push({
      title: `智能问数响应分布（近 ${range.value} 日共 ${d.askdata.queriesInRange} 次）`,
      total: d.askdata.queriesInRange,
      parts: [
        { label: '问答成功', count: d.askdata.successQueriesInRange, color: '#409eff' },
        { label: 'SQL 异常', count: d.askdata.sqlErrorCount, color: '#e6a23c' },
        { label: '模型/拦截', count: d.askdata.llmErrorCount + d.askdata.blockedCount, color: '#f56c6c' }
      ]
    })
  }

  return list.slice(0, 4)
})

const quickActions = computed(() => {
  const list = []
  if (hasModule('processing')) list.push({ label: '数据处理任务', icon: 'workflow', section: 'processing', child: 'tasks' })
  if (hasModule('assets')) list.push({ label: '数据源管理', icon: 'database', section: 'assets', child: 'sources' })
  if (hasModule('assets')) list.push({ label: '数据对象', icon: 'dataObject', section: 'assets', child: 'objects' })
  if (hasModule('services')) list.push({ label: '服务管理', icon: 'service', section: 'services', child: 'manage' })
  if (hasModule('bi')) list.push({ label: '仪表板', icon: 'biDashboard', section: 'bi', child: 'dashboards' })
  if (hasModule('askdata')) list.push({ label: '智能问数', icon: 'askdataChat', section: 'askdata', child: 'chat' })
  if (hasModule('system') && data.value?.system?.canReadAudit) {
    list.push({ label: '审计记录', icon: 'audit', section: 'system', child: 'audit' })
  }
  return list
})

const chartSummaryPills = computed(() => {
  const d = data.value
  if (!d) return []
  if (trendTab.value === 'processing' && d.processing) {
    return [
      { label: '累计执行', value: `${d.processing.runsInRange} 次` },
      { label: '成功次数', value: `${d.processing.successRunsInRange} 次` },
      { label: '平均成功率', value: d.processing.successRate == null ? '—' : `${d.processing.successRate}%` }
    ]
  }
  if (trendTab.value === 'services' && d.services) {
    return [
      { label: `${range.value} 日总调用`, value: `${Number(d.services.callsInRange || 0).toLocaleString()} 次` },
      { label: '平均耗时', value: `${d.services.avgLatencyMs} ms` },
      { label: '调用成功率', value: d.services.successRate == null ? '—' : `${d.services.successRate}%` }
    ]
  }
  if (trendTab.value === 'askdata' && d.askdata) {
    const rate = d.askdata.queriesInRange > 0
      ? `${(Math.round(d.askdata.successQueriesInRange * 1000 / d.askdata.queriesInRange) / 10)}%`
      : '—'
    return [
      { label: `${range.value} 日提问`, value: `${d.askdata.queriesInRange} 次` },
      { label: '成功响应', value: `${d.askdata.successQueriesInRange} 次` },
      { label: '成功占比', value: rate }
    ]
  }
  return []
})

const trendEmptyHint = computed(() => {
  const d = data.value
  if (!d) return ''
  if (trendTab.value === 'processing' && d.processing) {
    const hasActivity = (d.processing.trend || []).some(p => p.success > 0 || p.failed > 0)
    return hasActivity ? '' : `近 ${range.value} 天暂无任务运行记录`
  }
  if (trendTab.value === 'services' && d.services) {
    const hasActivity = (d.services.trend || []).some(p => p.calls > 0)
    return hasActivity ? '' : `近 ${range.value} 天暂无服务调用记录`
  }
  if (trendTab.value === 'askdata' && d.askdata) {
    const hasActivity = (d.askdata.trend || []).some(p => p.total > 0)
    return hasActivity ? '' : `近 ${range.value} 天暂无智能问数记录`
  }
  return ''
})

function buildTrendOption() {
  const d = data.value
  if (!d) return null

  const axisLabelStyle = { color: '#8b98a8', fontSize: 11, fontFamily: '"PingFang SC", "Microsoft YaHei", sans-serif' }
  const splitLineStyle = { lineStyle: { color: '#eef2f6', type: 'dashed' } }
  const tooltipBase = {
    trigger: 'axis',
    backgroundColor: 'rgba(255, 255, 255, 0.98)',
    borderColor: '#dcdfe6',
    borderWidth: 1,
    padding: [8, 12],
    textStyle: { color: '#24344b', fontSize: 12, fontFamily: '"PingFang SC", "Microsoft YaHei", sans-serif' },
    axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(64, 158, 255, 0.06)' } }
  }

  if (trendTab.value === 'processing' && d.processing) {
    const pts = d.processing.trend || []
    const dates = pts.map(p => p.date)
    const maxCount = Math.max(5, ...pts.map(p => p.success + p.failed))
    return {
      tooltip: {
        ...tooltipBase,
        formatter: params => {
          const title = params[0]?.axisValue || ''
          const rows = params.map(p => {
            const val = p.seriesName === '成功率' ? (p.value == null ? '—' : `${p.value}%`) : `${p.value ?? 0} 次`
            return `<div style="display:flex;align-items:center;justify-content:space-between;gap:16px;margin-top:4px;">`
              + `<span style="display:inline-flex;align-items:center;gap:6px;color:#40536a;">${p.marker}${p.seriesName}</span>`
              + `<strong style="color:#24344b;">${val}</strong></div>`
          }).join('')
          return `<div style="font-weight:600;padding-bottom:4px;border-bottom:1px solid #f0f2f5;">${title}</div>${rows}`
        }
      },
      grid: { top: 18, right: 44, bottom: 26, left: 38, containLabel: false },
      xAxis: {
        type: 'category',
        data: dates,
        axisLine: { lineStyle: { color: '#e4e7ed' } },
        axisTick: { show: false },
        axisLabel: { ...axisLabelStyle, margin: 10, interval: dates.length > 14 ? 4 : 0 }
      },
      yAxis: [
        {
          type: 'value',
          min: 0,
          minInterval: 1,
          max: maxCount <= 5 ? 5 : undefined,
          axisLine: { show: false },
          axisTick: { show: false },
          axisLabel: axisLabelStyle,
          splitLine: splitLineStyle
        },
        {
          type: 'value',
          min: 0,
          max: 100,
          interval: 25,
          axisLine: { show: false },
          axisTick: { show: false },
          axisLabel: { ...axisLabelStyle, formatter: '{value}%' },
          splitLine: { show: false }
        }
      ],
      series: [
        {
          name: '成功',
          type: 'bar',
          stack: 'runs',
          barMaxWidth: 26,
          itemStyle: { color: '#409eff', borderRadius: [2, 2, 0, 0] },
          data: pts.map(p => p.success)
        },
        {
          name: '失败',
          type: 'bar',
          stack: 'runs',
          barMaxWidth: 26,
          itemStyle: { color: '#f56c6c', borderRadius: [2, 2, 0, 0] },
          data: pts.map(p => p.failed)
        },
        {
          name: '成功率',
          type: 'line',
          yAxisIndex: 1,
          smooth: 0.25,
          symbol: 'circle',
          symbolSize: 6,
          connectNulls: false,
          itemStyle: { color: '#67c23a' },
          lineStyle: { width: 2, color: '#67c23a' },
          data: pts.map(p => p.rate)
        }
      ]
    }
  }

  if (trendTab.value === 'services' && d.services) {
    const pts = d.services.trend || []
    const dates = pts.map(p => p.date)
    const maxCalls = Math.max(10, ...pts.map(p => p.calls))
    return {
      tooltip: {
        ...tooltipBase,
        axisPointer: { type: 'line', lineStyle: { color: '#c6e2ff', width: 1 } },
        formatter: params => {
          const title = params[0]?.axisValue || ''
          const rows = params.map(p => {
            const val = p.seriesName === '平均耗时' ? `${p.value ?? 0} ms` : `${Number(p.value ?? 0).toLocaleString()} 次`
            return `<div style="display:flex;align-items:center;justify-content:space-between;gap:16px;margin-top:4px;">`
              + `<span style="display:inline-flex;align-items:center;gap:6px;color:#40536a;">${p.marker}${p.seriesName}</span>`
              + `<strong style="color:#24344b;">${val}</strong></div>`
          }).join('')
          return `<div style="font-weight:600;padding-bottom:4px;border-bottom:1px solid #f0f2f5;">${title}</div>${rows}`
        }
      },
      grid: { top: 18, right: 48, bottom: 26, left: 42, containLabel: false },
      xAxis: {
        type: 'category',
        boundaryGap: false,
        data: dates,
        axisLine: { lineStyle: { color: '#e4e7ed' } },
        axisTick: { show: false },
        axisLabel: { ...axisLabelStyle, margin: 10, interval: dates.length > 14 ? 4 : 0 }
      },
      yAxis: [
        {
          type: 'value',
          min: 0,
          minInterval: 1,
          max: maxCalls <= 10 ? 10 : undefined,
          axisLine: { show: false },
          axisTick: { show: false },
          axisLabel: {
            ...axisLabelStyle,
            formatter: v => (v >= 1000 ? `${(v / 1000).toFixed(v % 1000 === 0 ? 0 : 1)}k` : String(v))
          },
          splitLine: splitLineStyle
        },
        {
          type: 'value',
          min: 0,
          axisLine: { show: false },
          axisTick: { show: false },
          axisLabel: { ...axisLabelStyle, formatter: '{value}ms' },
          splitLine: { show: false }
        }
      ],
      series: [
        {
          name: '调用量',
          type: 'line',
          smooth: 0.3,
          symbol: 'circle',
          symbolSize: 6,
          itemStyle: { color: '#409eff' },
          lineStyle: { width: 2.2, color: '#409eff' },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(64, 158, 255, 0.22)' },
              { offset: 1, color: 'rgba(64, 158, 255, 0.02)' }
            ])
          },
          data: pts.map(p => p.calls)
        },
        {
          name: '平均耗时',
          type: 'line',
          yAxisIndex: 1,
          smooth: 0.3,
          symbol: 'none',
          itemStyle: { color: '#e6a23c' },
          lineStyle: { width: 1.8, type: 'dashed', color: '#e6a23c' },
          data: pts.map(p => p.avgLatencyMs)
        }
      ]
    }
  }

  if (trendTab.value === 'askdata' && d.askdata) {
    const pts = d.askdata.trend || []
    const dates = pts.map(p => p.date)
    const maxQ = Math.max(5, ...pts.map(p => p.total))
    return {
      tooltip: {
        ...tooltipBase,
        formatter: params => {
          const title = params[0]?.axisValue || ''
          const rows = params.map(p =>
            `<div style="display:flex;align-items:center;justify-content:space-between;gap:16px;margin-top:4px;">`
            + `<span style="display:inline-flex;align-items:center;gap:6px;color:#40536a;">${p.marker}${p.seriesName}</span>`
            + `<strong style="color:#24344b;">${p.value ?? 0} 次</strong></div>`
          ).join('')
          return `<div style="font-weight:600;padding-bottom:4px;border-bottom:1px solid #f0f2f5;">${title}</div>${rows}`
        }
      },
      grid: { top: 18, right: 20, bottom: 26, left: 38, containLabel: false },
      xAxis: {
        type: 'category',
        data: dates,
        axisLine: { lineStyle: { color: '#e4e7ed' } },
        axisTick: { show: false },
        axisLabel: { ...axisLabelStyle, margin: 10, interval: dates.length > 14 ? 4 : 0 }
      },
      yAxis: {
        type: 'value',
        min: 0,
        minInterval: 1,
        max: maxQ <= 5 ? 5 : undefined,
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: axisLabelStyle,
        splitLine: splitLineStyle
      },
      series: [
        {
          name: '问答总数',
          type: 'bar',
          barMaxWidth: 26,
          itemStyle: { color: '#409eff', borderRadius: [3, 3, 0, 0] },
          data: pts.map(p => p.total)
        },
        {
          name: '成功响应',
          type: 'line',
          smooth: 0.25,
          symbol: 'circle',
          symbolSize: 6,
          itemStyle: { color: '#67c23a' },
          lineStyle: { width: 2, color: '#67c23a' },
          data: pts.map(p => p.success)
        }
      ]
    }
  }

  return null
}

function renderTrendChart() {
  if (!chartEl.value) {
    chartInstance.value?.dispose()
    chartInstance.value = null
    return
  }
  const option = buildTrendOption()
  if (!option) return
  if (!chartInstance.value) {
    chartInstance.value = echarts.init(chartEl.value)
  }
  chartInstance.value.setOption(option, true)
}

watch([data, trendTab, trendTabs], async () => {
  await nextTick()
  renderTrendChart()
})

const taskStateLabel = state => ({
  SUCCEEDED: '成功',
  FAILED: '失败',
  INTERRUPTED: '已中断',
  RUNNING: '运行中',
  PENDING: '排队中',
  WAITING: '等待中'
}[state] || (state || '未运行'))

const taskStateTagType = state => ({
  SUCCEEDED: 'success',
  FAILED: 'danger',
  INTERRUPTED: 'warning',
  RUNNING: 'primary',
  PENDING: 'info'
}[state] || 'info')

const realtimeStateLabel = state => ({
  RUNNING: '运行中',
  STOPPED: '停止',
  ERROR: '异常',
  FAILED: '异常'
}[state] || (state || '未知'))

const realtimeStateTagType = (state, lastError) => {
  if (state === 'ERROR' || state === 'FAILED' || (lastError && lastError.trim())) return 'danger'
  if (state === 'RUNNING') return 'success'
  return 'info'
}

const serviceStateLabel = (state, ver) => {
  if (state === 'PUBLISHED') return ver ? `已发布 v${ver}` : '已发布'
  if (state === 'OFFLINE') return '已下线'
  return '草稿'
}

const serviceStateTagType = state => ({
  PUBLISHED: 'success',
  OFFLINE: 'warning',
  DRAFT: 'info'
}[state] || 'info')

const auditResultLabel = r => (r === 'SUCCESS' ? '成功' : r === 'FAILURE' || r === 'FAILED' ? '失败' : r)
const auditResultType = r => (r === 'SUCCESS' ? 'success' : 'danger')

onMounted(() => {
  void loadOverview()
  if (typeof ResizeObserver !== 'undefined') {
    chartObserver = new ResizeObserver(() => {
      chartInstance.value?.resize()
    })
    watch(chartEl, el => {
      chartObserver?.disconnect()
      if (el) chartObserver?.observe(el)
    }, { immediate: true })
  }
})

onBeforeUnmount(() => {
  chartObserver?.disconnect()
  chartObserver = null
  chartInstance.value?.dispose()
  chartInstance.value = null
})
</script>

<template>
  <section class="home-overview">
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon class="home-alert">
      <template #default>
        <el-button size="small" type="primary" link @click="loadOverview">重试</el-button>
      </template>
    </el-alert>

    <!-- 顶部运营摘要条 -->
    <div class="ds-card summary-bar">
      <div class="summary-left">
        <h1 class="summary-title">你好，{{ displayName }}</h1>
        <span class="summary-role-tag">{{ roleLabel }}</span>
        <div class="summary-health">
          <template v-if="hasModule('processing')">
            <span>近 {{ range }} 日任务成功率 <b>{{ taskSuccessRateText }}</b></span>
            <span class="summary-health-sep">|</span>
          </template>
          <span>可访问 <b>{{ businessModuleCount }}</b> 个功能模块</span>
          <span class="summary-health-sep">|</span>
          <span>待关注事项 <span :class="attentionList.length ? 'warn-count' : 'ok-count'">{{ attentionList.length }}</span> 项</span>
        </div>
      </div>
      <div class="summary-right">
        <div class="el-btn-group" role="group" aria-label="统计时间范围">
          <button type="button" :class="{ active: range === 7 }" @click="setRange(7)">近 7 天</button>
          <button type="button" :class="{ active: range === 30 }" @click="setRange(30)">近 30 天</button>
        </div>
        <button type="button" class="el-icon-btn" :class="{ spinning: loading }" title="刷新" aria-label="刷新首页数据" @click="loadOverview">
          <RefreshIcon />
        </button>
      </div>
    </div>

    <!-- 第 1 行：核心模块 KPI 指标带 -->
    <div v-if="kpiCards.length" class="kpi-grid">
      <div v-for="card in kpiCards" :key="card.key" class="ds-card kpi-card">
        <div class="kpi-head">
          <div class="kpi-title-wrap">
            <span class="kpi-icon-box" :class="`tone-${card.tone}`">
              <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="menuIconPath(card.icon)" /></svg>
            </span>
            <span class="kpi-name">{{ card.label }}</span>
          </div>
          <button type="button" class="kpi-link" @click="go(card.section, card.child)">进入</button>
        </div>
        <div class="kpi-main">
          <span class="kpi-value">{{ card.main }}</span>
          <span class="kpi-unit">{{ card.unit }}</span>
        </div>
        <div class="kpi-sub">
          <span>{{ card.subLeft }}</span>
          <span :class="card.subRightClass">{{ card.subRight }}</span>
        </div>
      </div>
    </div>

    <!-- 第 2 行：运行态势趋势 + 资产分布（7 : 5） -->
    <div class="split-7-5">
      <div class="ds-card trend-card">
        <template v-if="trendTabs.length">
          <div class="panel-header">
            <div class="el-tabs-nav">
              <button
                v-for="t in trendTabs"
                :key="t.key"
                type="button"
                class="el-tab-btn"
                :class="{ active: trendTab === t.key }"
                @click="trendTab = t.key"
              >{{ t.label }}</button>
            </div>
            <span class="panel-meta">统计周期：近 {{ range }} 天</span>
          </div>
          <div class="panel-body">
            <div class="chart-meta-row">
              <div class="chart-summary-pills">
                <span v-for="pill in chartSummaryPills" :key="pill.label">{{ pill.label }}<b>{{ pill.value }}</b></span>
              </div>
              <div class="chart-legend">
                <template v-if="trendTab === 'processing'">
                  <span class="legend-item"><i class="legend-dot" style="background:#409eff" />成功</span>
                  <span class="legend-item"><i class="legend-dot" style="background:#f56c6c" />失败</span>
                  <span class="legend-item"><i class="legend-line" style="background:#67c23a" />成功率</span>
                </template>
                <template v-else-if="trendTab === 'services'">
                  <span class="legend-item"><i class="legend-line" style="background:#409eff" />调用量</span>
                  <span class="legend-item"><i class="legend-line" style="background:#e6a23c" />平均耗时 (ms)</span>
                </template>
                <template v-else>
                  <span class="legend-item"><i class="legend-dot" style="background:#409eff" />问答总数</span>
                  <span class="legend-item"><i class="legend-line" style="background:#67c23a" />成功响应</span>
                </template>
              </div>
            </div>
            <div class="chart-stage">
              <div ref="chartEl" class="chart-canvas" />
              <div v-if="trendEmptyHint" class="chart-empty-badge">{{ trendEmptyHint }}</div>
            </div>
          </div>
        </template>
        <template v-else>
          <div class="panel-header-plain"><h2 class="panel-title">运行态势分析</h2></div>
          <div class="empty-inline">当前账号暂无数据处理、数据服务或智能问数趋势模块权限</div>
        </template>
      </div>

      <div class="ds-card dist-card">
        <div class="panel-header-plain">
          <h2 class="panel-title">平台资产与服务分布</h2>
          <span class="panel-meta">按当前权限聚合</span>
        </div>
        <div class="panel-body">
          <div v-if="distributions.length" class="dist-list">
            <div v-for="dist in distributions" :key="dist.title" class="dist-item">
              <div class="dist-item-head">
                <strong>{{ dist.title }}</strong>
                <span>总计 {{ dist.total }}</span>
              </div>
              <div class="seg-bar">
                <template v-if="dist.total > 0">
                  <div
                    v-for="part in dist.parts"
                    :key="part.label"
                    class="seg-bar-part"
                    :style="{ width: `${(part.count / dist.total * 100).toFixed(1)}%`, background: part.color }"
                    :title="`${part.label}: ${part.count}`"
                  />
                </template>
              </div>
              <div class="dist-legend">
                <span v-for="part in dist.parts" :key="part.label" class="dist-legend-item">
                  <i :style="{ background: part.color }" />{{ part.label }} <b>{{ part.count }}</b>
                </span>
                <span v-if="!dist.parts.length" class="dist-legend-item">暂无明细数据</span>
              </div>
            </div>
          </div>
          <div v-else class="empty-inline">当前账号暂无资产与服务分布权限</div>
        </div>
      </div>
    </div>

    <!-- 第 3 行：近期动态明细 + 待关注事项 & 常用快捷入口（7 : 5） -->
    <div class="split-7-5 bottom-row">
      <div class="ds-card activity-card">
        <template v-if="tableTabs.length">
          <div class="panel-header">
            <div class="el-tabs-nav">
              <button
                v-for="t in tableTabs"
                :key="t.key"
                type="button"
                class="el-tab-btn"
                :class="{ active: tableTab === t.key }"
                @click="tableTab = t.key"
              >{{ t.label }}</button>
            </div>
            <button v-if="activeTableTabInfo" type="button" class="kpi-link" @click="go(activeTableTabInfo.section, activeTableTabInfo.child)">查看全部</button>
          </div>
          <div class="el-table-wrap">
            <table v-if="tableTab === 'processing'" class="ds-table">
              <thead>
                <tr>
                  <th>序号</th>
                  <th class="left-cell">任务名称</th>
                  <th>状态</th>
                  <th>目录</th>
                  <th>运行状态</th>
                  <th>最近运行</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(row, idx) in (data?.processing?.recentRuns || [])" :key="row.id">
                  <td>{{ idx + 1 }}</td>
                  <td class="left-cell"><strong>{{ row.name }}</strong></td>
                  <td><el-tag size="small" :type="row.currentVersion > 0 ? 'success' : 'info'">{{ row.currentVersion > 0 ? `已发布 v${row.currentVersion}` : '草稿' }}</el-tag></td>
                  <td>{{ row.directoryName }}</td>
                  <td><el-tag size="small" :type="taskStateTagType(row.latestState)">{{ taskStateLabel(row.latestState) }}</el-tag></td>
                  <td>{{ row.latestRunAt || '未运行' }}</td>
                  <td><button type="button" class="table-link" @click="go('processing', 'tasks')">查看</button></td>
                </tr>
                <tr v-if="!(data?.processing?.recentRuns || []).length">
                  <td colspan="7" class="empty-cell">暂无处理任务记录</td>
                </tr>
              </tbody>
            </table>

            <table v-else-if="tableTab === 'realtime'" class="ds-table">
              <thead>
                <tr>
                  <th class="left-cell">同步作业</th>
                  <th>同步链路</th>
                  <th>状态</th>
                  <th>已处理行数</th>
                  <th>轮询间隔</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="row in (data?.realtime?.recentJobs || [])" :key="row.id">
                  <td class="left-cell"><strong>{{ row.name }}</strong></td>
                  <td>{{ row.sourceName }} → {{ row.targetName }}</td>
                  <td><el-tag size="small" :type="realtimeStateTagType(row.state, row.lastError)">{{ realtimeStateLabel(row.state) }}</el-tag></td>
                  <td>{{ Number(row.processed || 0).toLocaleString() }}</td>
                  <td>{{ row.intervalSeconds }} 秒</td>
                  <td><button type="button" class="table-link" @click="go('realtime', null)">查看</button></td>
                </tr>
                <tr v-if="!(data?.realtime?.recentJobs || []).length">
                  <td colspan="6" class="empty-cell">暂无实时同步作业</td>
                </tr>
              </tbody>
            </table>

            <table v-else-if="tableTab === 'services'" class="ds-table">
              <thead>
                <tr>
                  <th class="left-cell">服务名称</th>
                  <th class="left-cell">服务路径</th>
                  <th>方式</th>
                  <th>状态</th>
                  <th>调用次数</th>
                  <th>平均耗时</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="row in (data?.services?.recentServices || [])" :key="row.id">
                  <td class="left-cell"><strong>{{ row.name }}</strong></td>
                  <td class="left-cell mono-path">{{ row.path || '—' }}</td>
                  <td><el-tag v-if="row.method" size="small" :type="row.method === 'GET' ? 'primary' : 'warning'">{{ row.method }}</el-tag><span v-else>—</span></td>
                  <td><el-tag size="small" :type="serviceStateTagType(row.state)">{{ serviceStateLabel(row.state, row.publishedVersion) }}</el-tag></td>
                  <td>{{ Number(row.callsInRange || 0).toLocaleString() }}</td>
                  <td>{{ row.callsInRange > 0 ? `${row.avgLatencyMs} ms` : '—' }}</td>
                  <td><button type="button" class="table-link" @click="go('services', 'manage')">查看</button></td>
                </tr>
                <tr v-if="!(data?.services?.recentServices || []).length">
                  <td colspan="7" class="empty-cell">暂无数据服务</td>
                </tr>
              </tbody>
            </table>

            <table v-else class="ds-table">
              <thead>
                <tr>
                  <th>时间</th>
                  <th>操作人</th>
                  <th>对象类型</th>
                  <th class="left-cell">操作行为</th>
                  <th>结果</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="row in (data?.system?.recentAudits || [])" :key="row.id">
                  <td>{{ row.occurredAt || '—' }}</td>
                  <td>{{ row.username }}</td>
                  <td>{{ row.objectTypeLabel || row.objectType }}</td>
                  <td class="left-cell">{{ row.actionLabel || row.action }}</td>
                  <td><el-tag size="small" :type="auditResultType(row.result)">{{ row.resultLabel || auditResultLabel(row.result) }}</el-tag></td>
                </tr>
                <tr v-if="!(data?.system?.recentAudits || []).length">
                  <td colspan="5" class="empty-cell">暂无审计记录</td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>
        <template v-else>
          <div class="panel-header-plain"><h2 class="panel-title">近期运行与动态</h2></div>
          <div class="empty-inline">当前账号主要面向数据分析与智能问数，可从右侧快捷入口或左侧导航进入工作区。</div>
        </template>
      </div>

      <div class="right-stack">
        <div class="ds-card">
          <div class="panel-header-plain">
            <h2 class="panel-title">待关注事项</h2>
            <span class="panel-meta">{{ attentionList.length }} 项</span>
          </div>
          <div class="panel-body">
            <div v-if="attentionList.length" class="attention-list">
              <div
                v-for="(item, idx) in attentionList"
                :key="`${item.module}-${idx}`"
                class="attention-item"
                @click="go(item.targetSection, item.targetChild)"
              >
                <div class="attention-main">
                  <span class="attention-dot" :class="item.level" />
                  <div class="attention-text">
                    <div class="attention-title">{{ item.title }}</div>
                    <div class="attention-desc">{{ item.description }}</div>
                  </div>
                </div>
                <button type="button" class="table-link attention-action">{{ item.actionLabel }}</button>
              </div>
            </div>
            <div v-else class="empty-inline">当前运行状态良好，暂无待关注事项</div>
          </div>
        </div>

        <div class="ds-card">
          <div class="panel-header-plain">
            <h2 class="panel-title">常用快捷入口</h2>
            <span class="panel-meta">直达工作台</span>
          </div>
          <div class="panel-body">
            <div v-if="quickActions.length" class="quick-grid">
              <button
                v-for="act in quickActions"
                :key="`${act.section}-${act.child}`"
                type="button"
                class="quick-btn"
                @click="go(act.section, act.child)"
              >
                <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="menuIconPath(act.icon)" /></svg>
                <span>{{ act.label }}</span>
              </button>
            </div>
            <div v-else class="empty-inline">暂无可用快捷入口</div>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.home-overview {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 4px 2px 12px;
}

.home-alert {
  margin-bottom: 0;
}

.ds-card {
  background: #fff;
  border: 1px solid #e6ebf2;
  border-radius: 6px;
  box-shadow: 0 1px 3px rgba(16, 30, 54, 0.04);
}

.summary-bar {
  padding: 14px 20px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.summary-left {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  min-width: 0;
}

.summary-title {
  margin: 0;
  font-size: 16px;
  font-weight: 650;
  color: var(--ui-text-primary);
  line-height: 1.3;
}

.summary-role-tag {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  border-radius: 4px;
  background: var(--el-color-primary-light-9);
  border: 1px solid var(--el-color-primary-light-7);
  color: var(--el-color-primary);
  font-size: 12px;
  font-weight: 500;
}

.summary-health {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 13px;
  color: var(--ui-text-secondary);
}

.summary-health-sep {
  color: var(--el-border-color);
}

.summary-health b {
  color: var(--ui-text-primary);
  font-weight: 650;
}

.warn-count {
  color: var(--el-color-warning);
  font-weight: 650;
}

.ok-count {
  color: var(--el-color-success);
  font-weight: 650;
}

.summary-right {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.el-btn-group {
  display: inline-flex;
  border-radius: 4px;
  overflow: hidden;
}

.el-btn-group button {
  height: 30px;
  padding: 0 13px;
  border: 1px solid var(--el-border-color);
  background: #fff;
  color: var(--ui-text-body);
  font-size: 12.5px;
  cursor: pointer;
  margin-left: -1px;
  transition: color 0.15s, border-color 0.15s, background-color 0.15s;
}

.el-btn-group button:first-child {
  margin-left: 0;
  border-top-left-radius: 4px;
  border-bottom-left-radius: 4px;
}

.el-btn-group button:last-child {
  border-top-right-radius: 4px;
  border-bottom-right-radius: 4px;
}

.el-btn-group button:hover {
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.el-btn-group button.active {
  position: relative;
  z-index: 1;
  background: var(--el-color-primary);
  border-color: var(--el-color-primary);
  color: #fff;
  font-weight: 500;
}

.el-icon-btn {
  width: 30px;
  height: 30px;
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  background: #fff;
  color: var(--ui-text-body);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: border-color 0.15s, color 0.15s, background-color 0.15s;
}

.el-icon-btn:hover {
  border-color: var(--el-color-primary-light-5);
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.el-icon-btn.spinning :deep(svg) {
  animation: home-spin 0.65s linear infinite;
}

@keyframes home-spin {
  to { transform: rotate(360deg); }
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 16px;
}

.kpi-card {
  padding: 16px 18px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 12px;
  transition: border-color 0.15s ease;
}

.kpi-card:hover {
  border-color: var(--el-color-primary-light-5);
}

.kpi-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.kpi-title-wrap {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.kpi-icon-box {
  width: 30px;
  height: 30px;
  border-radius: 6px;
  display: grid;
  place-items: center;
  flex: 0 0 30px;
}

.kpi-icon-box svg {
  width: 16px;
  height: 16px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.75;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.tone-blue { background: #ecf5ff; color: #409eff; }
.tone-green { background: #f0f9eb; color: #67c23a; }
.tone-orange { background: #fdf6ec; color: #e6a23c; }
.tone-indigo { background: #eef2ff; color: #4f6ef7; }
.tone-teal { background: #eaf7f6; color: #2b9a8f; }

.kpi-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--ui-text-secondary);
}

.kpi-link {
  border: 0;
  background: transparent;
  color: var(--el-color-primary);
  font-size: 12.5px;
  padding: 0;
  cursor: pointer;
  white-space: nowrap;
}

.kpi-link:hover {
  color: var(--el-color-primary-light-3);
  text-decoration: underline;
}

.kpi-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.kpi-value {
  font-size: 26px;
  font-weight: 700;
  color: var(--ui-text-primary);
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
}

.kpi-unit {
  font-size: 12px;
  color: var(--ui-text-muted);
}

.kpi-sub {
  padding-top: 10px;
  border-top: 1px solid #f2f4f8;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--ui-text-secondary);
  flex-wrap: wrap;
}

.kpi-sub .bad {
  color: var(--el-color-danger);
  font-weight: 600;
}

.kpi-sub .good {
  color: var(--el-color-success);
  font-weight: 600;
}

.split-7-5 {
  display: grid;
  grid-template-columns: minmax(0, 7fr) minmax(0, 5fr);
  gap: 16px;
  align-items: stretch;
}

.split-7-5.bottom-row {
  align-items: start;
}

.right-stack {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.panel-header {
  min-height: 46px;
  padding: 0 20px;
  border-bottom: 1px solid var(--el-border-color-light);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.panel-header-plain {
  min-height: 46px;
  padding: 12px 20px;
  border-bottom: 1px solid var(--el-border-color-light);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.panel-title {
  margin: 0;
  font-size: 14px;
  font-weight: 650;
  color: var(--ui-text-primary);
}

.panel-meta {
  font-size: 12px;
  color: var(--ui-text-muted);
  white-space: nowrap;
}

.el-tabs-nav {
  display: flex;
  align-items: stretch;
  flex-wrap: wrap;
  gap: 22px;
}

.el-tab-btn {
  position: relative;
  border: 0;
  background: transparent;
  height: 46px;
  padding: 0 2px;
  color: var(--ui-text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
  display: inline-flex;
  align-items: center;
  transition: color 0.15s ease;
}

.el-tab-btn:hover {
  color: var(--el-color-primary);
}

.el-tab-btn.active {
  color: var(--el-color-primary);
  font-weight: 600;
}

.el-tab-btn.active::after {
  content: "";
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  background: var(--el-color-primary);
}

.panel-body {
  padding: 16px 20px;
}

.chart-meta-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}

.chart-summary-pills {
  display: flex;
  align-items: center;
  gap: 18px;
  font-size: 12px;
  color: var(--ui-text-secondary);
  flex-wrap: wrap;
}

.chart-summary-pills b {
  color: var(--ui-text-primary);
  font-size: 13px;
  margin-left: 5px;
  font-variant-numeric: tabular-nums;
}

.chart-legend {
  display: flex;
  align-items: center;
  gap: 14px;
  font-size: 12px;
  color: var(--ui-text-secondary);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.legend-dot {
  width: 9px;
  height: 9px;
  border-radius: 2px;
  display: inline-block;
}

.legend-line {
  width: 14px;
  height: 2px;
  border-radius: 2px;
  display: inline-block;
}

.chart-stage {
  position: relative;
  width: 100%;
  height: 260px;
}

.chart-canvas {
  width: 100%;
  height: 100%;
}

.chart-empty-badge {
  position: absolute;
  left: 50%;
  top: 44%;
  transform: translate(-50%, -50%);
  padding: 6px 14px;
  border-radius: 4px;
  background: rgba(245, 247, 251, 0.92);
  border: 1px solid #e4e7ed;
  color: var(--ui-text-muted);
  font-size: 12px;
  pointer-events: none;
}

.dist-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.dist-item {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.dist-item-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
}

.dist-item-head strong {
  font-weight: 600;
  color: var(--ui-text-primary);
}

.dist-item-head span {
  color: var(--ui-text-secondary);
  font-size: 12px;
}

.seg-bar {
  height: 10px;
  border-radius: 5px;
  background: #f0f2f5;
  overflow: hidden;
  display: flex;
  gap: 1px;
}

.seg-bar-part {
  height: 100%;
  transition: width 0.25s ease;
}

.dist-legend {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 16px;
  font-size: 12px;
  color: var(--ui-text-secondary);
}

.dist-legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.dist-legend-item i {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
}

.dist-legend-item b {
  color: var(--ui-text-primary);
  font-weight: 600;
}

.el-table-wrap {
  width: 100%;
  overflow-x: auto;
  padding: 6px 8px 8px;
}

.ds-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  color: var(--ui-text-body);
}

.ds-table thead th {
  height: 40px;
  background: var(--el-fill-color-light);
  color: var(--ui-text-secondary);
  font-weight: 600;
  text-align: center;
  padding: 0 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  white-space: nowrap;
}

.ds-table tbody td {
  height: 42px;
  text-align: center;
  padding: 0 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  white-space: nowrap;
}

.ds-table tbody tr:last-child td {
  border-bottom: 0;
}

.ds-table tbody tr:hover td {
  background: #eaf3ff;
}

.ds-table th.left-cell,
.ds-table td.left-cell {
  text-align: left;
}

.mono-path {
  font-family: Consolas, "Courier New", monospace;
  font-size: 12px;
}

.empty-cell {
  color: var(--ui-text-muted);
  padding: 30px 12px !important;
}

.table-link {
  border: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  padding: 2px 5px;
  font-size: 12.5px;
  white-space: nowrap;
}

.table-link:hover {
  color: var(--el-color-primary-light-3);
  text-decoration: underline;
}

.attention-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.attention-item {
  border: 1px solid #e9eef5;
  border-radius: 6px;
  padding: 11px 13px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}

.attention-item:hover {
  background: #f8fbff;
  border-color: var(--el-color-primary-light-5);
}

.attention-main {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.attention-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  margin-top: 6px;
  flex: 0 0 7px;
}

.attention-dot.danger { background: var(--el-color-danger); }
.attention-dot.warning { background: var(--el-color-warning); }
.attention-dot.info { background: var(--el-color-primary); }

.attention-text {
  min-width: 0;
  flex: 1;
}

.attention-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ui-text-primary);
  line-height: 1.4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.attention-desc {
  font-size: 12px;
  color: var(--ui-text-secondary);
  line-height: 1.45;
  margin-top: 2px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.attention-action {
  flex: 0 0 auto;
}

.quick-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(136px, 1fr));
  gap: 10px;
}

.quick-btn {
  border: 1px solid #e6ebf2;
  border-radius: 5px;
  background: #fafbfd;
  padding: 10px 12px;
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--ui-text-primary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  text-align: left;
  transition: border-color 0.15s, background 0.15s, color 0.15s;
}

.quick-btn:hover {
  border-color: var(--el-color-primary-light-5);
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.quick-btn svg {
  width: 15px;
  height: 15px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.75;
  stroke-linecap: round;
  stroke-linejoin: round;
  flex: 0 0 15px;
  opacity: 0.85;
}

.empty-inline {
  padding: 28px 16px;
  text-align: center;
  color: var(--ui-text-muted);
  font-size: 12.5px;
}

@media (max-width: 1280px) {
  .split-7-5 {
    grid-template-columns: 1fr;
  }
}
</style>
