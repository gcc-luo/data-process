<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import RefreshIcon from '../RefreshIcon.vue'
import MoreActionsDropdown from '../components/MoreActionsDropdown.vue'
import { useNarrowViewport } from '../composables/useNarrowViewport.js'
import { askdataChatApi, askdataKnowledgeApi, askdataLogApi } from './askdata-api.js'
import AskDataMarkdown from './AskDataMarkdown.vue'

const canPermission = inject('canPermission', () => false)
const isNarrow = useNarrowViewport(1440)
const logMoreActions = computed(() => {
  const items = []
  if (canPermission('askdata.log.delete')) items.push({ key: 'batchDelete', label: `批量删除${selectedRows.value.length ? ` (${selectedRows.value.length})` : ''}`, disabled: !selectedRows.value.length || batchDeleting.value })
  return items
})
function runLogMoreAction(key) {
  if (key === 'batchDelete') void handleBatchDelete()
}

const STATUS_OPTIONS = [
  { value: 'SUCCESS', label: '执行成功', tagType: 'success', shortLabel: '成功' },
  { value: 'SQL_ERROR', label: 'SQL 失败', tagType: 'warning', shortLabel: 'SQL 失败' },
  { value: 'LLM_ERROR', label: '模型异常', tagType: 'danger', shortLabel: '模型异常' },
  { value: 'BLOCKED', label: '安全拦截', tagType: 'danger', shortLabel: '已拦截' },
]

const FEEDBACK_OPTIONS = [
  { value: 'UP', label: '赞 (UP)' },
  { value: 'DOWN', label: '踩 (DOWN)' },
]

const FEEDBACK_STATUS_OPTIONS = [
  { value: 'PENDING', label: '待处理', tagType: 'warning' },
  { value: 'PROMOTED', label: '已沉淀', tagType: 'success' },
  { value: 'IGNORED', label: '已忽略', tagType: 'info' },
]

const STATUS_MAP = Object.fromEntries(STATUS_OPTIONS.map(s => [s.value, s]))
const FEEDBACK_STATUS_MAP = Object.fromEntries(FEEDBACK_STATUS_OPTIONS.map(s => [s.value, s]))

const loading = ref(false)
const error = ref('')
const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const selectedRows = ref([])
const batchDeleting = ref(false)

const stats = ref({
  todayCount: 0,
  successRate: 0,
  avgTotalMs: 0,
  avgRagMs: 0,
  avgLlmMs: 0,
  avgSqlMs: 0,
  pendingDownvotes: 0,
})

const filterKeyword = ref('')
const filterStatus = ref('')
const filterFeedback = ref('')
const filterFeedbackStatus = ref('')
const appliedFilters = ref({
  keyword: '',
  status: '',
  feedback: '',
  feedbackStatus: '',
})

const detailVisible = ref(false)
const detailLoading = ref(false)
const detailRow = ref(null)

const promoteVisible = ref(false)
const promoteSaving = ref(false)
const sqlTesting = ref(false)
const sqlTestResult = ref(null)
const promoteTargetId = ref(null)
const promoteOriginalTarget = ref({ scopeType: '', scopeId: null, scopeName: '' })
const targetsCatalog = ref({ datasets: [], dataSources: [] })
const targetsLoaded = ref(false)
const promoteForm = ref({
  title: '',
  sqlText: '',
  scopeType: 'GLOBAL',
  scopeId: null,
  scopeName: '',
})

const isPendingDownvoteFilterActive = computed(
  () => appliedFilters.value.feedbackStatus === 'PENDING',
)

const promoteTargetOptions = computed(() => {
  const options = []
  const seen = new Set()
  if (promoteForm.value.scopeType === 'BI_DATASET') {
    const walk = (nodes, prefix = '') => {
      for (const node of nodes || []) {
        const label = prefix ? `${prefix} / ${node.name}` : node.name
        if (node.nodeType === 'DATASET' && node.datasetId != null && !seen.has(node.datasetId)) {
          seen.add(node.datasetId)
          options.push({ id: node.datasetId, name: node.name, label })
        }
        if (Array.isArray(node.children) && node.children.length) {
          walk(node.children, label)
        }
      }
    }
    walk(targetsCatalog.value.datasets)
  } else if (promoteForm.value.scopeType === 'DATA_SOURCE') {
    for (const src of targetsCatalog.value.dataSources || []) {
      if (!seen.has(src.id)) {
        seen.add(src.id)
        options.push({
          id: src.id,
          name: src.name,
          label: src.database ? `${src.name} (${src.database})` : src.name,
        })
      }
    }
  }
  if (
    promoteOriginalTarget.value.scopeType === promoteForm.value.scopeType
    && promoteOriginalTarget.value.scopeId != null
    && !seen.has(promoteOriginalTarget.value.scopeId)
  ) {
    options.unshift({
      id: promoteOriginalTarget.value.scopeId,
      name: promoteOriginalTarget.value.scopeName || `#${promoteOriginalTarget.value.scopeId}`,
      label: promoteOriginalTarget.value.scopeName || `#${promoteOriginalTarget.value.scopeId}`,
    })
  }
  return options
})

function statusMeta(status) {
  return STATUS_MAP[status] || { shortLabel: status || '未知', tagType: 'info' }
}

function feedbackStatusMeta(status) {
  return FEEDBACK_STATUS_MAP[status] || null
}

function targetTypeLabel(targetType) {
  if (targetType === 'BI_DATASET') return '数据集'
  if (targetType === 'DATA_SOURCE') return '数据源'
  if (targetType === 'GLOBAL') return '全局'
  return targetType || '未知'
}

function formatScore(val, digits = 3) {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return '—'
  return Number(val).toFixed(digits)
}

async function loadStats() {
  try {
    const res = await askdataLogApi.stats()
    if (res) {
      stats.value = {
        todayCount: res.todayCount ?? 0,
        successRate: res.successRate ?? 0,
        avgTotalMs: res.avgTotalMs ?? 0,
        avgRagMs: res.avgRagMs ?? 0,
        avgLlmMs: res.avgLlmMs ?? 0,
        avgSqlMs: res.avgSqlMs ?? 0,
        pendingDownvotes: res.pendingDownvotes ?? 0,
      }
    }
  } catch {
    // Keep last known stats if stats request fails independently.
  }
}

let loadSequence = 0

async function loadLogs() {
  const seq = ++loadSequence
  loading.value = true
  error.value = ''
  try {
    const res = await askdataLogApi.list({
      keyword: appliedFilters.value.keyword,
      status: appliedFilters.value.status,
      feedback: appliedFilters.value.feedback,
      feedbackStatus: appliedFilters.value.feedbackStatus,
      page: page.value,
      size: pageSize.value,
    })
    if (seq !== loadSequence) return
    const rows = Array.isArray(res?.items) ? res.items : []
    const totalCount = Number(res?.total || 0)
    if (page.value > 1 && rows.length === 0 && totalCount > 0) {
      page.value = Math.ceil(totalCount / pageSize.value)
      return loadLogs()
    }
    items.value = rows
    total.value = totalCount
  } catch (e) {
    if (seq === loadSequence) {
      error.value = e.message || '加载问答日志失败'
    }
  } finally {
    if (seq === loadSequence) {
      loading.value = false
    }
  }
}

async function refreshAll() {
  await Promise.all([loadStats(), loadLogs()])
}

function handleQuery() {
  appliedFilters.value = {
    keyword: filterKeyword.value.trim(),
    status: filterStatus.value || '',
    feedback: filterFeedback.value || '',
    feedbackStatus: filterFeedbackStatus.value || '',
  }
  page.value = 1
  void loadLogs()
}

function handlePageSizeChange() {
  page.value = 1
  void loadLogs()
}

function filterPendingDownvotes() {
  filterFeedbackStatus.value = 'PENDING'
  appliedFilters.value = {
    ...appliedFilters.value,
    keyword: filterKeyword.value.trim(),
    status: filterStatus.value || '',
    feedback: filterFeedback.value || '',
    feedbackStatus: 'PENDING',
  }
  page.value = 1
  void loadLogs()
}

async function openDetail(row) {
  detailRow.value = row
  detailVisible.value = true
  detailLoading.value = true
  try {
    const fresh = await askdataLogApi.get(row.id)
    if (fresh) detailRow.value = fresh
  } catch (e) {
    ElMessage.error(e.message || '获取日志详情失败')
  } finally {
    detailLoading.value = false
  }
}

async function ensureTargetsLoaded() {
  if (targetsLoaded.value) return
  try {
    const res = await askdataChatApi.targets()
    targetsCatalog.value = {
      datasets: Array.isArray(res?.datasets) ? res.datasets : [],
      dataSources: Array.isArray(res?.dataSources) ? res.dataSources : [],
    }
    targetsLoaded.value = true
  } catch {
    // Preserve original target fallback if targets catalog is unavailable.
  }
}

async function openPromoteDialog(row) {
  promoteTargetId.value = row.id
  sqlTestResult.value = null
  const scopeType = row.targetType || 'GLOBAL'
  const scopeId = scopeType === 'GLOBAL' ? null : (row.targetId ?? null)
  const scopeName = scopeType === 'GLOBAL' ? '' : (row.targetName || '')
  promoteOriginalTarget.value = { scopeType, scopeId, scopeName }
  promoteForm.value = {
    title: (row.question || '').slice(0, 255),
    sqlText: row.retriedSql || row.generatedSql || '',
    scopeType,
    scopeId,
    scopeName,
  }
  promoteVisible.value = true
  void ensureTargetsLoaded()
}

function handlePromoteScopeTypeChange(nextType) {
  sqlTestResult.value = null
  if (nextType === 'GLOBAL') {
    promoteForm.value.scopeId = null
    promoteForm.value.scopeName = ''
    return
  }
  if (nextType === promoteOriginalTarget.value.scopeType) {
    promoteForm.value.scopeId = promoteOriginalTarget.value.scopeId
    promoteForm.value.scopeName = promoteOriginalTarget.value.scopeName
    return
  }
  const first = promoteTargetOptions.value[0]
  promoteForm.value.scopeId = first ? first.id : null
  promoteForm.value.scopeName = first ? first.name : ''
}

function handlePromoteScopeIdChange(nextId) {
  sqlTestResult.value = null
  const matched = promoteTargetOptions.value.find(opt => opt.id === nextId)
  promoteForm.value.scopeName = matched ? matched.name : ''
}

async function handleTestPromoteSql() {
  const sqlText = (promoteForm.value.sqlText || '').trim()
  if (!sqlText) {
    ElMessage.warning('请先填写需要验证的 SQL 语句')
    return
  }
  if (sqlTesting.value) return
  sqlTesting.value = true
  sqlTestResult.value = null
  try {
    sqlTestResult.value = await askdataKnowledgeApi.testSql({
      sqlText,
      scopeType: promoteForm.value.scopeType,
      scopeId: promoteForm.value.scopeType === 'GLOBAL' ? null : promoteForm.value.scopeId,
    })
  } catch (e) {
    sqlTestResult.value = {
      valid: false,
      message: e.message || 'SQL 验证失败',
      columns: [],
      rows: [],
    }
  } finally {
    sqlTesting.value = false
  }
}

async function handleSubmitPromote() {
  if (!promoteTargetId.value || promoteSaving.value) return
  const title = (promoteForm.value.title || '').trim()
  const sqlText = (promoteForm.value.sqlText || '').trim()
  if (!title) {
    ElMessage.warning('请填写知识标题')
    return
  }
  if (!sqlText) {
    ElMessage.warning('请填写要沉淀的 SQL 语句')
    return
  }
  if (promoteForm.value.scopeType !== 'GLOBAL' && !promoteForm.value.scopeId) {
    ElMessage.warning('请选择关联的数据集或数据源，或切换为全局通用')
    return
  }
  promoteSaving.value = true
  try {
    const res = await askdataLogApi.promote(promoteTargetId.value, {
      title,
      sqlText,
      scopeType: promoteForm.value.scopeType,
      scopeId: promoteForm.value.scopeType === 'GLOBAL' ? null : promoteForm.value.scopeId,
      scopeName: promoteForm.value.scopeType === 'GLOBAL' ? null : promoteForm.value.scopeName,
    })
    ElMessage.success(`已沉淀到知识库（ID: ${res?.knowledgeId ?? '-'}，索引状态：${res?.indexStatus ?? 'READY'}）`)
    promoteVisible.value = false
    await refreshAll()
  } catch (e) {
    ElMessage.error(e.message || '沉淀到知识库失败')
  } finally {
    promoteSaving.value = false
  }
}

async function handleIgnoreFeedback(row) {
  try {
    await ElMessageBox.confirm(
      `确定忽略该条点踩反馈？忽略后状态将标记为“已忽略”，不再计入待处理反馈。`,
      '忽略反馈',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  try {
    await askdataLogApi.updateFeedbackStatus(row.id, { status: 'IGNORED' })
    ElMessage.success('反馈已标记为已忽略')
    await refreshAll()
  } catch (e) {
    ElMessage.error(e.message || '更新反馈状态失败')
  }
}

async function handleDelete(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除该条问答日志？删除后无法恢复。`,
      '删除问答日志',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  try {
    await askdataLogApi.remove(row.id)
    ElMessage.success('问答日志已删除')
    await refreshAll()
  } catch (e) {
    ElMessage.error(e.message || '删除问答日志失败')
  }
}

async function handleBatchDelete() {
  if (!selectedRows.value.length || batchDeleting.value) return
  try {
    await ElMessageBox.confirm(
      `确定删除选中的 ${selectedRows.value.length} 条问答日志？删除后无法恢复。`,
      '批量删除问答日志',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  batchDeleting.value = true
  try {
    const ids = selectedRows.value.map(item => item.id)
    const res = await askdataLogApi.batchDelete(ids)
    ElMessage.success(`已删除 ${res?.deleted ?? ids.length} 条问答日志`)
    selectedRows.value = []
    await refreshAll()
  } catch (e) {
    ElMessage.error(e.message || '批量删除问答日志失败')
  } finally {
    batchDeleting.value = false
  }
}

onMounted(refreshAll)
</script>

<template>
  <section class="askdata-logs-page">
    <el-alert
      v-if="error"
      :title="error"
      type="error"
      show-icon
      closable
      class="page-alert"
      @close="error = ''"
    />

    <div class="kpi-grid">
      <div class="kpi-card">
        <div class="kpi-label">今日问答数</div>
        <div class="kpi-value">{{ stats.todayCount }}</div>
        <div class="kpi-sub">当日累计问数轮次</div>
      </div>

      <div class="kpi-card">
        <div class="kpi-label">SQL 执行成功率</div>
        <div class="kpi-value kpi-success">{{ stats.successRate }}%</div>
        <div class="kpi-sub">全部历史问数执行成功占比</div>
      </div>

      <div class="kpi-card">
        <div class="kpi-label">平均端到端耗时</div>
        <div class="kpi-value">{{ stats.avgTotalMs }} <small>ms</small></div>
        <div class="kpi-sub">
          RAG {{ stats.avgRagMs }}ms · LLM {{ stats.avgLlmMs }}ms · SQL {{ stats.avgSqlMs }}ms
        </div>
      </div>

      <div
        class="kpi-card kpi-clickable"
        :class="{ 'kpi-active': isPendingDownvoteFilterActive, 'kpi-warn-highlight': stats.pendingDownvotes > 0 }"
        role="button"
        tabindex="0"
        title="点击筛选待处理点踩反馈"
        @click="filterPendingDownvotes"
        @keyup.enter="filterPendingDownvotes"
        @keyup.space.prevent="filterPendingDownvotes"
      >
        <div class="kpi-label">待处理点踩反馈</div>
        <div class="kpi-value" :class="{ 'kpi-warning': stats.pendingDownvotes > 0 }">
          {{ stats.pendingDownvotes }}
        </div>
        <div class="kpi-sub">点击快速筛选待处理反馈</div>
      </div>
    </div>

    <div class="logs-panel">
      <div class="toolbar list-query-toolbar has-query-divider">
        <div class="list-query-controls">
          <el-input
            v-model="filterKeyword"
            placeholder="搜索问题、SQL 或提问人"
            clearable
            @keyup.enter="handleQuery"
          />
          <el-select v-model="filterStatus" placeholder="全部状态" clearable class="filter-select">
            <el-option
              v-for="opt in STATUS_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-select v-model="filterFeedback" placeholder="全部反馈" clearable class="filter-select">
            <el-option
              v-for="opt in FEEDBACK_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-select v-model="filterFeedbackStatus" placeholder="反馈状态" clearable class="filter-select">
            <el-option
              v-for="opt in FEEDBACK_STATUS_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-button type="primary" @click="handleQuery">查询</el-button>
        </div>
        <div class="list-query-actions">
          <el-button
            v-if="canPermission('askdata.log.delete') && !isNarrow"
            type="danger"
            plain
            :disabled="selectedRows.length === 0 || batchDeleting"
            :loading="batchDeleting"
            @click="handleBatchDelete"
          >
            批量删除{{ selectedRows.length ? ` (${selectedRows.length})` : '' }}
          </el-button>
          <MoreActionsDropdown
            v-if="canPermission('askdata.log.delete') && isNarrow"
            :items="logMoreActions"
            @select="runLogMoreAction"
          />
          <el-button
            class="refresh-button"
            title="刷新"
            aria-label="刷新"
            @click="refreshAll"
          >
            <RefreshIcon />
          </el-button>
        </div>
      </div>

      <div class="table-fill">
        <el-table
          v-loading="loading"
          :data="items"
          height="100%"
          empty-text="暂无问答日志"
          @selection-change="rows => (selectedRows = rows)"
        >
          <el-table-column type="selection" width="48" />

          <el-table-column prop="createdAt" label="提问时间" width="165" />

          <el-table-column prop="username" label="提问人" width="110" show-overflow-tooltip />

          <el-table-column label="数据范围" min-width="175">
            <template #default="{ row }">
              <div class="scope-cell">
                <el-tag size="small" effect="plain">
                  {{ targetTypeLabel(row.targetType) }}
                </el-tag>
                <span class="scope-name" :title="row.targetName">{{ row.targetName || `#${row.targetId}` }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="原始问题" min-width="220">
            <template #default="{ row }">
              <el-tooltip :content="row.question" placement="top" :disabled="!row.question">
                <div class="question-ellipsis">{{ row.question }}</div>
              </el-tooltip>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="105">
            <template #default="{ row }">
              <el-tag :type="statusMeta(row.status).tagType" size="small">
                {{ statusMeta(row.status).shortLabel }}
              </el-tag>
            </template>
          </el-table-column>

          <el-table-column label="耗时 / Token" width="155">
            <template #default="{ row }">
              <div class="metric-cell">
                <span>{{ row.totalMs ?? 0 }} ms</span>
                <span class="metric-sub">{{ (row.promptTokens || 0) + (row.completionTokens || 0) }} tok</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="用户反馈" min-width="190">
            <template #default="{ row }">
              <div v-if="row.feedback || (row.feedbackStatus && row.feedbackStatus !== 'NONE')" class="feedback-cell">
                <div class="feedback-tags">
                  <el-tag v-if="row.feedback === 'UP'" type="success" size="small">赞</el-tag>
                  <el-tag v-else-if="row.feedback === 'DOWN'" type="danger" size="small">踩</el-tag>
                  <el-tag
                    v-if="feedbackStatusMeta(row.feedbackStatus)"
                    :type="feedbackStatusMeta(row.feedbackStatus).tagType"
                    effect="plain"
                    size="small"
                  >
                    {{ feedbackStatusMeta(row.feedbackStatus).label }}
                  </el-tag>
                </div>
                <el-tooltip v-if="row.feedbackNote" :content="row.feedbackNote" placement="top">
                  <div class="feedback-note">{{ row.feedbackNote }}</div>
                </el-tooltip>
              </div>
              <span v-else class="muted-dash">—</span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="260" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="openDetail(row)">详情</el-button>
              <el-button
                v-if="canPermission('askdata.log.promote') && row.feedbackStatus !== 'PROMOTED'"
                link
                type="primary"
                @click="openPromoteDialog(row)"
              >
                沉淀到知识库
              </el-button>
              <el-button
                v-if="canPermission('askdata.log.feedback') && row.feedbackStatus === 'PENDING'"
                link
                type="primary"
                @click="handleIgnoreFeedback(row)"
              >
                忽略反馈
              </el-button>
              <el-button
                v-if="canPermission('askdata.log.delete')"
                link
                type="danger"
                @click="handleDelete(row)"
              >
                删除
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div class="panel-footer-pagination">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="loadLogs"
          @size-change="handlePageSizeChange"
        />
      </div>
    </div>

    <el-drawer
      v-model="detailVisible"
      title="问答日志详情"
      size="min(760px, 95vw)"
      destroy-on-close
    >
      <div v-if="detailRow" v-loading="detailLoading" class="drawer-body">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="提问时间">{{ detailRow.createdAt || '—' }}</el-descriptions-item>
          <el-descriptions-item label="提问人">{{ detailRow.username || '—' }}</el-descriptions-item>
          <el-descriptions-item label="数据范围">
            {{ targetTypeLabel(detailRow.targetType) }} · {{ detailRow.targetName || `#${detailRow.targetId}` }}
          </el-descriptions-item>
          <el-descriptions-item label="使用模型">{{ detailRow.modelName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="执行状态">
            <el-tag :type="statusMeta(detailRow.status).tagType" size="small">
              {{ statusMeta(detailRow.status).shortLabel }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="返回行数">{{ detailRow.rowCount ?? 0 }} 行</el-descriptions-item>
          <el-descriptions-item label="耗时明细" :span="2">
            总计 {{ detailRow.totalMs ?? 0 }} ms（RAG {{ detailRow.ragMs ?? 0 }} ms · LLM {{ detailRow.llmMs ?? 0 }} ms · SQL {{ detailRow.sqlMs ?? 0 }} ms）
          </el-descriptions-item>
          <el-descriptions-item label="Token 消耗" :span="2">
            Prompt {{ detailRow.promptTokens ?? 0 }} · Completion {{ detailRow.completionTokens ?? 0 }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detailRow.feedback" label="用户反馈" :span="2">
            <div class="drawer-feedback-row">
              <el-tag :type="detailRow.feedback === 'UP' ? 'success' : 'danger'" size="small">
                {{ detailRow.feedback === 'UP' ? '赞 (UP)' : '踩 (DOWN)' }}
              </el-tag>
              <el-tag
                v-if="feedbackStatusMeta(detailRow.feedbackStatus)"
                :type="feedbackStatusMeta(detailRow.feedbackStatus).tagType"
                effect="plain"
                size="small"
              >
                {{ feedbackStatusMeta(detailRow.feedbackStatus).label }}
              </el-tag>
              <span v-if="detailRow.feedbackNote">{{ detailRow.feedbackNote }}</span>
            </div>
          </el-descriptions-item>
        </el-descriptions>

        <div class="detail-section">
          <h4>原始问题</h4>
          <div class="text-box">{{ detailRow.question || '—' }}</div>
        </div>

        <div v-if="detailRow.rewrittenQuestion" class="detail-section">
          <h4>上下文改写问题</h4>
          <div class="text-box">{{ detailRow.rewrittenQuestion }}</div>
        </div>

        <div v-if="detailRow.errorMessage" class="detail-section">
          <h4>异常 / 拦截信息</h4>
          <el-alert :title="detailRow.errorMessage" type="error" :closable="false" show-icon />
        </div>

        <div class="detail-section">
          <h4>初始生成 SQL</h4>
          <pre class="sql-code-block">{{ detailRow.generatedSql || '（无生成 SQL）' }}</pre>
        </div>

        <div v-if="detailRow.retriedSql" class="detail-section retried-sql-section">
          <div class="section-header-inline">
            <h4>重试修正 SQL</h4>
            <el-tag type="warning" size="small" effect="dark">已触发 SQL 自愈重试</el-tag>
          </div>
          <pre class="sql-code-block sql-retried">{{ detailRow.retriedSql }}</pre>
        </div>

        <div v-if="detailRow.answerSummary" class="detail-section">
          <h4>回答摘要</h4>
          <div class="text-box markdown-box">
            <AskDataMarkdown :content="detailRow.answerSummary" />
          </div>
        </div>

        <div class="detail-section">
          <h4>RAG 召回片段（{{ (detailRow.retrievedChunks || []).length }}）</h4>
          <div v-if="!(detailRow.retrievedChunks || []).length" class="empty-chunks">
            未命中知识库片段
          </div>
          <div v-else class="chunk-list">
            <div
              v-for="(chunk, idx) in detailRow.retrievedChunks"
              :key="chunk.chunkId || idx"
              class="chunk-card"
              :class="{ 'chunk-kept': chunk.kept }"
            >
              <div class="chunk-head">
                <div class="chunk-title-row">
                  <el-tag size="small" effect="plain">{{ chunk.itemType || 'CHUNK' }}</el-tag>
                  <strong>{{ chunk.title || `片段 #${chunk.chunkId}` }}</strong>
                  <span v-if="chunk.scopeName" class="chunk-scope">· {{ chunk.scopeName }}</span>
                </div>
                <el-tag :type="chunk.kept ? 'success' : 'info'" size="small">
                  {{ chunk.kept ? '已采纳' : '已过滤' }}
                </el-tag>
              </div>
              <div class="chunk-scores">
                <span>BM25: {{ formatScore(chunk.bm25Score) }}</span>
                <span>Vector: {{ formatScore(chunk.vectorScore) }}</span>
                <span>RRF: {{ formatScore(chunk.rrfScore, 4) }}</span>
                <span>Rerank: {{ formatScore(chunk.rerankScore, 4) }}</span>
              </div>
              <div class="chunk-content">{{ chunk.chunkText }}</div>
            </div>
          </div>
        </div>
      </div>
    </el-drawer>

    <el-dialog
      v-model="promoteVisible"
      title="沉淀为知识库 SQL 示例"
      width="min(760px, 95vw)"
      destroy-on-close
    >
      <el-form label-position="top" :model="promoteForm">
        <el-form-item label="知识标题（通常为典型业务问法）" required>
          <el-input v-model="promoteForm.title" maxlength="255" placeholder="请输入知识标题" />
        </el-form-item>

        <div class="form-grid">
          <el-form-item label="适用作用域类型" required>
            <el-select
              v-model="promoteForm.scopeType"
              class="full-width"
              @change="handlePromoteScopeTypeChange"
            >
              <el-option label="全局通用 (GLOBAL)" value="GLOBAL" />
              <el-option label="BI 数据集 (BI_DATASET)" value="BI_DATASET" />
              <el-option label="数据源 (DATA_SOURCE)" value="DATA_SOURCE" />
            </el-select>
          </el-form-item>

          <el-form-item
            v-if="promoteForm.scopeType !== 'GLOBAL'"
            :label="promoteForm.scopeType === 'BI_DATASET' ? '关联数据集' : '关联数据源'"
            required
          >
            <el-select
              v-model="promoteForm.scopeId"
              filterable
              class="full-width"
              placeholder="请选择作用域对象"
              @change="handlePromoteScopeIdChange"
            >
              <el-option
                v-for="opt in promoteTargetOptions"
                :key="opt.id"
                :label="opt.label"
                :value="opt.id"
              />
            </el-select>
          </el-form-item>
        </div>

        <el-form-item label="标准只读 SQL（支持调整后再验证并沉淀）" required>
          <el-input
            v-model="promoteForm.sqlText"
            type="textarea"
            :rows="6"
            placeholder="请输入 SELECT / WITH 只读查询语句"
          />
        </el-form-item>
      </el-form>

      <div v-if="sqlTestResult" class="sql-test-box">
        <el-alert
          :type="sqlTestResult.valid ? 'success' : 'error'"
          :title="sqlTestResult.message"
          :closable="false"
          show-icon
        />
        <el-table
          v-if="sqlTestResult.valid && (sqlTestResult.rows || []).length"
          :data="sqlTestResult.rows"
          max-height="200"
          size="small"
          border
          class="sql-preview-table"
        >
          <el-table-column
            v-for="col in sqlTestResult.columns"
            :key="col"
            :prop="col"
            :label="col"
            min-width="110"
            show-overflow-tooltip
          />
        </el-table>
      </div>

      <template #footer>
        <div class="dialog-footer-bar">
          <el-button :loading="sqlTesting" @click="handleTestPromoteSql">
            SQL 试跑验证
          </el-button>
          <div class="dialog-footer-right">
            <el-button @click="promoteVisible = false">取消</el-button>
            <el-button type="primary" :loading="promoteSaving" @click="handleSubmitPromote">
              沉淀到知识库
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.askdata-logs-page {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
  gap: 10px;
}

.page-alert {
  flex: 0 0 auto;
}

.kpi-grid {
  flex: 0 0 auto;
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.kpi-card {
  padding: 12px 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  box-shadow: var(--el-box-shadow-lighter);
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.kpi-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.kpi-value {
  font-size: 22px;
  font-weight: 700;
  color: var(--el-text-color-primary);
  line-height: 1.25;
}

.kpi-value small {
  font-size: 12px;
  font-weight: 500;
  color: var(--el-text-color-secondary);
}

.kpi-value.kpi-success {
  color: var(--el-color-success);
}

.kpi-value.kpi-warning {
  color: var(--el-color-warning-dark-2, #b88230);
}

.kpi-sub {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.kpi-clickable {
  cursor: pointer;
  transition: border-color 0.16s ease, box-shadow 0.16s ease, background-color 0.16s ease;
}

.kpi-clickable:hover,
.kpi-clickable:focus-visible {
  border-color: var(--el-color-primary-light-5);
  box-shadow: 0 2px 10px rgba(37, 99, 235, 0.1);
  outline: none;
}

.kpi-clickable.kpi-warn-highlight {
  border-color: var(--el-color-warning-light-5);
  background: #fffcf5;
}

.kpi-clickable.kpi-active {
  border-color: var(--el-color-primary);
  background: #f3f8ff;
}

.logs-panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  box-shadow: var(--el-box-shadow-lighter);
}

.filter-select {
  width: 135px;
}

.table-fill {
  flex: 1;
  min-height: 0;
}

.scope-cell {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  max-width: 100%;
}

.scope-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.question-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.metric-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  line-height: 1.3;
}

.metric-sub {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.feedback-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  min-width: 0;
}

.feedback-tags {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.feedback-note {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted-dash {
  color: var(--el-text-color-placeholder);
}

.panel-footer-pagination {
  flex: 0 0 auto;
  display: flex;
  justify-content: flex-end;
  padding-top: 10px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.panel-footer-pagination :deep(.el-pagination) {
  margin: 0;
}

.drawer-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.drawer-feedback-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.detail-section h4 {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.section-header-inline {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.section-header-inline h4 {
  margin: 0;
}

.text-box {
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  background: var(--el-fill-color-blank);
  color: var(--el-text-color-regular);
  font-size: 13px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
}

.text-box.markdown-box {
  white-space: normal;
  padding: 12px 14px;
}

.sql-code-block {
  margin: 0;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  background: #f8fafc;
  color: #1e293b;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 12px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
  overflow-x: auto;
}

.retried-sql-section .sql-retried {
  border-color: var(--el-color-warning-light-3);
  background: #fffbeb;
}

.empty-chunks {
  padding: 16px;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  border: 1px dashed var(--el-border-color);
  border-radius: 4px;
}

.chunk-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.chunk-card {
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  background: #fafafa;
}

.chunk-card.chunk-kept {
  border-color: var(--el-color-success-light-5);
  background: #f6fffa;
}

.chunk-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.chunk-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex-wrap: wrap;
}

.chunk-scope {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.chunk-scores {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
}

.chunk-content {
  font-size: 12px;
  line-height: 1.5;
  color: var(--el-text-color-regular);
  white-space: pre-wrap;
  word-break: break-word;
}

.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 16px;
}

.full-width {
  width: 100%;
}

.sql-test-box {
  margin-top: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sql-preview-table {
  width: 100%;
}

.dialog-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.dialog-footer-right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
}

@media (max-width: 1024px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 700px) {
  .askdata-logs-page {
    height: auto;
  }

  .kpi-grid {
    grid-template-columns: 1fr;
  }

  .filter-select {
    width: 100%;
  }

  .table-fill {
    min-height: 280px;
  }

  .panel-footer-pagination {
    justify-content: flex-start;
    overflow-x: auto;
  }

  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
