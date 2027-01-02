<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { getLineageGraph, getLineageImpact } from '../../lineage-api.js'
import { LINEAGE_KIND_ORDER, kindClass, kindLabel } from './lineage-kinds.js'
import { csvFileName, toCsv } from './impact-csv.js'

/**
 * 影响分析：服务端算全量可达集合，页面只负责条件、清单与导出。
 *
 * 与画布的分工写在 spec §4：画布看形状（受节点上限约束），这里要全量、要能导出。
 * 所以本组件**不**复用 graph 的结果，也不在客户端做可达计算。
 *
 * 条件改动不自动执行——与列表页「查询」一致，必须点「开始分析」。
 */
const props = defineProps({
  /** 当前中心对象（左栏选中的那个），作为默认分析对象。 */
  centerObject: { type: Object, default: null },
  /** 从画布字段视图带过来的字段；有值时默认切字段级。 */
  presetField: { type: String, default: '' },
  /** 从画布节点概览带过来的方向（默认下游）。 */
  presetDirection: { type: String, default: 'down' },
  /** 从画布带过来的维度：字段入口为 field，对象概览入口为 table。 */
  presetLevel: { type: String, default: 'table' },
  canExport: { type: Boolean, default: true }
})
const emit = defineEmits(['open-in-canvas', 'change-object'])

const DIRECTION_LABELS = { down: '下游', up: '上游', both: '双向' }
const DEPTH_OPTIONS = [
  { value: '1', label: '1 跳' },
  { value: '2', label: '2 跳' },
  { value: '3', label: '3 跳' },
  { value: 'all', label: '全部' }
]
const PAGE_SIZE = 50
const EXPORT_LIMIT = 10000

const form = ref({
  level: props.presetField ? 'field' : 'table',
  field: props.presetField || '',
  direction: props.presetDirection || 'down',
  maxDepth: 'all',
  kinds: [...LINEAGE_KIND_ORDER],
  keyword: ''
})

const view = ref(null)
const loading = ref(false)
const error = ref('')
const page = ref(1)
/** 结果条数上限：超过后清单可分页浏览，但拒绝导出（不静默截断）。 */
const overflow = ref(false)

let requestSeq = 0

const objectName = computed(() => props.centerObject?.name || '')
const objectTable = computed(() => props.centerObject?.table || '')

/**
 * 左栏对象清单只带字段数、不带字段明细，所以字段级下拉要自己取一次。
 * 用 1 层字段级图取中心节点的 fields（已含声明字段 + 是否接入血缘），
 * 只选字段名够用，取不到就退化成手输，不把用户挡在门外。
 */
const fields = ref([])
const fieldsLoading = ref(false)
let fieldSeq = 0
async function loadFields() {
  const objectId = props.centerObject?.objectId
  fields.value = []
  if (objectId == null) return
  const seq = ++fieldSeq
  fieldsLoading.value = true
  try {
    const view = await getLineageGraph({ objectId, level: 'field', depth: '1' })
    if (seq !== fieldSeq) return
    const center = view?.nodes?.find(node => node.id === view.center)
    fields.value = (center?.fields || []).map(field => ({ value: field.name, hasLineage: Boolean(field.hasLineage) }))
    // 字段级但还没选字段时，默认落到第一个有血缘的字段（没有就第一个），否则用户点「开始分析」只会看到报错。
    if (form.value.level === 'field' && !form.value.field) {
      const preferred = fields.value.find(field => field.hasLineage) || fields.value[0]
      if (preferred) form.value.field = preferred.value
    }
  } catch {
    if (seq === fieldSeq) fields.value = []
  } finally {
    if (seq === fieldSeq) fieldsLoading.value = false
  }
}

const fieldOptions = computed(() => fields.value.map(field => ({
  value: field.value,
  label: field.hasLineage ? `${field.value} · 有血缘` : field.value
})))

const rows = computed(() => view.value?.rows || [])
const total = computed(() => view.value?.total ?? 0)
const truncated = computed(() => Boolean(view.value?.truncated) || overflow.value)
/** 摘要用服务端回显的维度，不用表单值：点了「开始分析」但请求失败时，表单已是最新而结果还是上一轮的。 */
const resultLevel = computed(() => view.value?.level || form.value.level)
const kindsLabel = computed(() => {
  const selected = form.value.kinds
  if (!selected.length || selected.length === LINEAGE_KIND_ORDER.length) return '全部'
  return selected.map(kindLabel).join('/')
})
const directionLabel = computed(() => DIRECTION_LABELS[form.value.direction] || '下游')

/** 前端分页：服务端可能一次给出上千行，表格只渲染当页。 */
const pagedRows = computed(() => {
  const start = (page.value - 1) * PAGE_SIZE
  return rows.value.slice(start, start + PAGE_SIZE)
})

function analyze() {
  if (props.centerObject?.objectId == null) return
  if (form.value.level === 'field' && !form.value.field) {
    error.value = '字段级影响分析需要先选择字段'
    return
  }
  const seq = ++requestSeq
  loading.value = true
  error.value = ''
  overflow.value = false
  page.value = 1
  getLineageImpact({
    objectId: props.centerObject.objectId,
    field: form.value.level === 'field' ? form.value.field : null,
    direction: form.value.direction,
    maxDepth: form.value.maxDepth,
    kinds: form.value.kinds.length === LINEAGE_KIND_ORDER.length ? [] : form.value.kinds,
    level: form.value.level,
    keyword: form.value.keyword.trim(),
    limit: EXPORT_LIMIT
  })
    .then(result => {
      if (seq !== requestSeq) return
      view.value = result
      // 服务端在 total 超过 limit 时置 truncated，此时清单只含前 limit 条。
      overflow.value = Boolean(result?.truncated)
    })
    .catch(err => {
      if (seq !== requestSeq) return
      error.value = err.message
      view.value = null
    })
    .finally(() => {
      if (seq === requestSeq) loading.value = false
    })
}

function reset() {
  const preferField = props.presetField || (fields.value.find(field => field.hasLineage) || fields.value[0])?.value || ''
  form.value = {
    level: props.presetField ? 'field' : 'table',
    field: props.presetField ? preferField : '',
    direction: props.presetDirection || 'down',
    maxDepth: 'all',
    kinds: [...LINEAGE_KIND_ORDER],
    keyword: ''
  }
  analyze()
}

/** 空结果时「放宽条件」：保留对象与方向，只清掉会缩小结果的条件。 */
function relax() {
  form.value.level = 'table'
  form.value.field = ''
  form.value.maxDepth = 'all'
  form.value.kinds = [...LINEAGE_KIND_ORDER]
  form.value.keyword = ''
  analyze()
}

function toggleKind(kind) {
  const index = form.value.kinds.indexOf(kind)
  if (index >= 0) form.value.kinds.splice(index, 1)
  else form.value.kinds.push(kind)
}

function setLevel(next) {
  form.value.level = next
  if (next === 'field' && !form.value.field) {
    const preferred = fields.value.find(field => field.hasLineage) || fields.value[0]
    form.value.field = preferred?.value || ''
  }
}

function exportCsv() {
  if (!rows.value.length || truncated.value) return
  const text = toCsv(rows.value, {
    table: objectTable.value,
    objectName: objectName.value,
    level: resultLevel.value,
    field: resultLevel.value === 'field' ? (form.value.field || '') : '',
    directionLabel: directionLabel.value,
    maxDepth: form.value.maxDepth,
    kindsLabel: kindsLabel.value,
    keyword: form.value.keyword.trim(),
    total: total.value,
    taskCount: view.value?.taskCount ?? 0,
    unresolvedCount: view.value?.unresolvedCount ?? 0,
    generatedAt: new Date().toLocaleString('zh-CN', { hour12: false })
  })
  const blob = new Blob([text], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = csvFileName({ table: objectTable.value, directionLabel: directionLabel.value })
  document.body.appendChild(link)
  link.click()
  link.remove()
  // 立即回收会让部分浏览器（Safari）拿不到内容，放到下一轮事件循环。
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

function openInCanvas(row) {
  emit('open-in-canvas', { objectId: row.node?.objectId, level: resultLevel.value, field: row.field || '' })
}

function sourceLabel(row) {
  return row.node?.sourceName || (row.node?.sourceId != null ? `数据源 ${row.node.sourceId}` : '')
}
function tableLine(row) {
  const node = row.node || {}
  return [node.schema, node.table].filter(Boolean).join('.')
}
function kindEntries(row) {
  return Object.entries(row.kinds || {}).sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
}

/** 中心对象变化（左栏点别的对象）时重新取字段并重新分析，保持与画布同一个对象。 */
watch(() => props.centerObject?.objectId, () => {
  view.value = null
  form.value.field = props.presetField || ''
  form.value.level = props.presetField ? 'field' : 'table'
  void loadFields()
  if (props.centerObject?.objectId != null) analyze()
})
/**
 * 画布入口：字段入口带 field + level=field；对象概览入口只带 level=table（字段为空）。
 * 两者都要重新分析，否则从字段入口切回对象入口时维度会停在字段级。
 */
watch(() => [props.presetField, props.presetLevel], ([field, nextLevel]) => {
  if (props.centerObject?.objectId == null) return
  form.value.level = nextLevel === 'field' ? 'field' : 'table'
  if (field) form.value.field = field
  else if (form.value.level === 'table') form.value.field = ''
  analyze()
})

onMounted(() => {
  void loadFields()
  if (props.centerObject?.objectId != null) analyze()
})
</script>

<template>
  <div class="impact">
    <!-- 条件区 -->
    <aside class="impact-form" aria-label="影响分析条件">
      <section class="impact-block">
        <h4 class="impact-block-title">分析对象</h4>
        <div v-if="centerObject" class="impact-object">
          <div class="impact-object-main">
            <strong>{{ objectName || objectTable }}</strong>
            <span class="mono-text">{{ objectTable }}</span>
          </div>
          <button type="button" class="impact-link" @click="emit('change-object')">更换</button>
        </div>
        <p v-else class="impact-hint">先在左侧选择一个数据对象。</p>
      </section>

      <section class="impact-block">
        <h4 class="impact-block-title">分析维度</h4>
        <el-radio-group :model-value="form.level" size="small" @update:model-value="setLevel">
          <el-radio-button value="table">表级</el-radio-button>
          <el-radio-button value="field">字段级</el-radio-button>
        </el-radio-group>
        <div v-if="form.level === 'field'" class="impact-field">
          <el-select
            v-model="form.field"
            size="small"
            placeholder="选择字段"
            filterable
            :loading="fieldsLoading"
            class="impact-select"
          >
            <el-option v-for="option in fieldOptions" :key="option.value" :label="option.label" :value="option.value" />
          </el-select>
          <el-input
            v-if="!fieldOptions.length && !fieldsLoading"
            v-model="form.field"
            size="small"
            placeholder="输入字段名"
            class="impact-select"
          />
          <p v-if="!fieldOptions.length && !fieldsLoading" class="impact-hint">该对象没有登记字段，或字段清单读取失败，可直接输入字段名。</p>
        </div>
      </section>

      <section class="impact-block">
        <h4 class="impact-block-title">方向</h4>
        <el-radio-group v-model="form.direction" size="small">
          <el-radio-button value="down">下游</el-radio-button>
          <el-radio-button value="up">上游</el-radio-button>
          <el-radio-button value="both">双向</el-radio-button>
        </el-radio-group>
        <p class="impact-hint">下游回答「我改了会影响谁」，上游回答「这份数据从哪来」。</p>
      </section>

      <section class="impact-block">
        <h4 class="impact-block-title">最大层级</h4>
        <el-select v-model="form.maxDepth" size="small" class="impact-select">
          <el-option v-for="option in DEPTH_OPTIONS" :key="option.value" :label="option.label" :value="option.value" />
        </el-select>
      </section>

      <section class="impact-block">
        <h4 class="impact-block-title">
          转换类型
          <span class="impact-block-note">{{ form.kinds.length === LINEAGE_KIND_ORDER.length ? '全部' : `${form.kinds.length} 项` }}</span>
        </h4>
        <div class="impact-kinds">
          <button
            v-for="kind in LINEAGE_KIND_ORDER"
            :key="kind"
            type="button"
            class="impact-kind"
            :class="[kindClass(kind), { 'is-off': !form.kinds.includes(kind) }]"
            :aria-pressed="form.kinds.includes(kind)"
            @click="toggleKind(kind)"
          >{{ kindLabel(kind) }}</button>
        </div>
        <p class="impact-hint">筛掉某类型后，仅经该类型到达的对象也会一并排除。</p>
      </section>

      <section class="impact-block">
        <h4 class="impact-block-title">关键字</h4>
        <el-input
          v-model="form.keyword"
          size="small"
          placeholder="对象名、表名或字段名"
          clearable
          @keyup.enter="analyze"
        />
      </section>

      <div class="impact-actions">
        <el-button type="primary" :loading="loading" @click="analyze">开始分析</el-button>
        <el-button link type="primary" @click="reset">重置</el-button>
      </div>

      <p class="impact-scope">
        仅覆盖处理任务链路的下游消费方；BI 数据集、数据服务与外部系统暂未纳入。
      </p>
    </aside>

    <!-- 结果清单 -->
    <section class="impact-result">
      <header class="impact-summary">
        <div class="impact-summary-main">
          <strong v-if="view">{{ resultLevel === 'field' ? '字段级' : '表级' }} {{ total }} 条</strong>
          <strong v-else>影响分析</strong>
          <span v-if="view" class="impact-summary-sub">
            参与任务 {{ view.taskCount }} 个 · 未解析节点 {{ view.unresolvedCount }} 个
          </span>
        </div>
        <div class="impact-summary-actions">
          <span v-if="truncated" class="impact-summary-warn">结果超过 {{ EXPORT_LIMIT }} 条，请先缩小层级或筛选转换类型</span>
          <el-button size="small" :disabled="!canExport || !rows.length || truncated" @click="exportCsv">导出 CSV</el-button>
        </div>
      </header>

      <p v-if="view" class="impact-conditions">
        方向 {{ directionLabel }} · 层级 {{ form.maxDepth === 'all' ? '全部' : `${form.maxDepth} 跳` }} · 转换类型 {{ kindsLabel }}
      </p>

      <div class="impact-body">
        <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" class="impact-alert">
          <template #default>
            <el-button link type="primary" @click="analyze">重试</el-button>
          </template>
        </el-alert>

        <div v-else-if="loading && !view" class="impact-skeleton" aria-busy="true">
          <span class="sk-line w30"></span><span class="sk-line w70"></span>
          <span class="sk-line w60"></span><span class="sk-line w80"></span><span class="sk-line w50"></span>
        </div>

        <div v-else-if="view && !rows.length" class="impact-empty">
          <p class="impact-empty-title">当前条件下没有受影响的对象</p>
          <p class="impact-empty-hint">可能条件过严：层级限制、转换类型筛选或关键字都可能把结果清空。</p>
          <el-button size="small" @click="relax">放宽条件</el-button>
        </div>

        <template v-else-if="view">
          <el-table :data="pagedRows" size="small" class="impact-table" :row-class-name="({ row }) => (row.resolved ? '' : 'is-unresolved')">
            <el-table-column label="层级" width="58" align="center">
              <template #default="{ row }"><span class="impact-hop">{{ row.hops }}</span></template>
            </el-table-column>
            <el-table-column label="对象" min-width="172">
              <template #default="{ row }">
                <div class="impact-cell-main">{{ row.node?.name || row.node?.table }}</div>
                <div class="impact-cell-sub mono-text">{{ tableLine(row) }}</div>
              </template>
            </el-table-column>
            <el-table-column v-if="resultLevel === 'field'" label="字段" min-width="150">
              <template #default="{ row }">
                <div class="mono-text impact-field-path" :title="row.path">
                  <template v-if="row.viaField || row.field">{{ row.viaField || '?' }} → {{ row.field || '?' }}</template>
                  <template v-else>字段未解析</template>
                </div>
                <div v-if="row.pathCount > 1" class="impact-cell-sub">另有 {{ row.pathCount - 1 }} 条路径</div>
              </template>
            </el-table-column>
            <el-table-column label="数据源" :width="resultLevel === 'field' ? 88 : 96">
              <template #default="{ row }">{{ sourceLabel(row) }}</template>
            </el-table-column>
            <el-table-column label="关联任务" min-width="124">
              <template #default="{ row }">
                <span v-if="row.taskName">{{ row.taskName }} <span class="impact-cell-sub">v{{ row.taskVersion }}</span></span>
                <span v-else class="impact-cell-sub">—</span>
              </template>
            </el-table-column>
            <el-table-column label="转换类型" min-width="112">
              <template #default="{ row }">
                <div class="impact-kinds-cell">
                  <span v-for="[kind, count] in kindEntries(row)" :key="kind" class="impact-kind-tag" :class="kindClass(kind)">
                    {{ kindLabel(kind) }}<template v-if="count > 1">×{{ count }}</template>
                  </span>
                </div>
              </template>
            </el-table-column>
            <!-- 表级才铺路径列：字段级本身已写明「来源字段 → 目标字段」，再并列路径会挤掉字段列
                 （路径摘要仍进 CSV），字段级把它放到「字段」列的悬浮提示里。 -->
            <el-table-column v-if="resultLevel === 'table'" label="路径" min-width="118">
              <template #default="{ row }">
                <div class="impact-path mono-text" :title="row.path">{{ row.path }}</div>
                <div v-if="row.pathCount > 1" class="impact-cell-sub">另有 {{ row.pathCount - 1 }} 条路径</div>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="78">
              <template #default="{ row }">
                <span v-if="row.resolved" class="impact-state">已解析</span>
                <el-tooltip v-else content="该节点由未解析的写入产生，链路可信度到此为止" placement="top">
                  <span class="impact-state is-unresolved">未解析</span>
                </el-tooltip>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="110" fixed="right">
              <template #default="{ row }">
                <button
                  type="button"
                  class="impact-link"
                  :disabled="row.node?.objectId == null"
                  :title="row.node?.objectId == null ? '该表未在数据对象中登记，无法在画布中定位' : '在画布中查看该对象'"
                  @click="openInCanvas(row)"
                >在画布中查看</button>
              </template>
            </el-table-column>
          </el-table>

          <footer class="impact-foot">
            <span class="impact-foot-note">清单是服务端算出的全量可达集合，与画布当前展开的节点数无关。</span>
            <el-pagination
              v-if="total > PAGE_SIZE"
              v-model:current-page="page"
              :page-size="PAGE_SIZE"
              :total="rows.length"
              layout="total, prev, pager, next"
              small
              background
            />
          </footer>
        </template>
      </div>
    </section>
  </div>
</template>

<style scoped>
.impact {
  flex: 1;
  /* el-table 的列宽合计可能超过容器，缺 min-width: 0 时整行会被撑破并溢出页面右边缘 */
  min-width: 0;
  min-height: 0;
  display: flex;
  gap: 10px;
}
/* 左栏条件区固定宽度，右栏清单吃满剩余空间 */
.impact-form {
  flex: none;
  width: 280px;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 14px;
  overflow-y: auto;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  background: var(--color-surface);
}
.impact-block-title {
  margin: 0 0 7px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ui-text-primary);
  display: flex;
  align-items: center;
  gap: 6px;
}
.impact-block-note {
  font-weight: 400;
  color: var(--ui-text-muted);
}
.impact-object {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border-radius: var(--radius-md);
  background: var(--color-surface-subtle);
  border: 1px solid var(--color-border);
}
.impact-object-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.impact-object-main strong {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ui-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.impact-object-main span {
  font-size: 11.5px;
  color: var(--ui-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.impact-link {
  padding: 0;
  border: 0;
  background: none;
  color: var(--color-primary);
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;
  white-space: nowrap;
  word-break: keep-all;
}
.impact-link:hover { color: var(--color-primary-hover); }
.impact-link:disabled {
  color: var(--ui-text-muted);
  cursor: not-allowed;
}
.impact-link:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 2px;
}
.impact-hint {
  margin: 6px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--ui-text-muted);
}
.impact-field { margin-top: 8px; }
.impact-select { width: 100%; }
.impact-kinds {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.impact-kind {
  padding: 2px 8px;
  border-radius: 10px;
  border: 1px solid currentColor;
  background: #fff;
  font-size: 11.5px;
  line-height: 17px;
  cursor: pointer;
  opacity: 1;
  transition: opacity .15s ease, background .15s ease;
}
.impact-kind.is-off {
  opacity: .38;
  background: var(--color-surface-subtle);
}
.impact-kind:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 1px;
}
.impact-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.impact-scope {
  margin: 0;
  padding-top: 10px;
  border-top: 1px dashed var(--color-border);
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--ui-text-muted);
}
.impact-result {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  background: var(--color-surface);
  overflow: hidden;
}
.impact-summary {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-bottom: 1px solid var(--color-border);
}
.impact-summary-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}
.impact-summary-main strong {
  font-size: 13px;
  color: var(--ui-text-primary);
}
.impact-summary-sub {
  font-size: 11.5px;
  color: var(--ui-text-muted);
}
.impact-summary-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}
.impact-summary-warn {
  font-size: 11.5px;
  color: var(--lineage-unresolved);
}
.impact-conditions {
  flex: none;
  margin: 0;
  padding: 6px 14px;
  font-size: 11.5px;
  color: var(--ui-text-muted);
  background: var(--color-surface-subtle);
  border-bottom: 1px solid var(--color-border);
}
.impact-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.impact-alert { margin: 12px; }
.impact-skeleton {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.sk-line {
  display: block;
  height: 11px;
  border-radius: var(--radius-sm);
  background: linear-gradient(90deg, var(--color-surface-subtle), var(--color-border), var(--color-surface-subtle));
  background-size: 200% 100%;
  animation: impact-skeleton 1.4s ease-in-out infinite;
}
.w30 { width: 30%; } .w50 { width: 50%; } .w60 { width: 60%; } .w70 { width: 70%; } .w80 { width: 80%; }
@keyframes impact-skeleton {
  0% { background-position: 100% 0; }
  100% { background-position: -100% 0; }
}
.impact-empty {
  margin: auto;
  padding: 32px;
  text-align: center;
}
.impact-empty-title {
  margin: 0 0 6px;
  font-size: 13px;
  color: var(--ui-text-primary);
}
.impact-empty-hint {
  margin: 0 0 12px;
  font-size: 11.5px;
  color: var(--ui-text-muted);
}
.impact-table {
  flex: 1;
  min-height: 0;
}
.impact-table :deep(.el-table__row.is-unresolved) > td:first-child {
  box-shadow: inset 3px 0 0 var(--lineage-unresolved);
}
.impact-hop {
  display: inline-block;
  min-width: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: var(--color-surface-subtle);
  color: var(--ui-text-body);
  font-size: 11px;
  line-height: 17px;
}
.impact-cell-main {
  font-size: 12.5px;
  color: var(--ui-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.impact-cell-sub {
  font-size: 11px;
  color: var(--ui-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.impact-field-path { font-size: 11.5px; }
.impact-kinds-cell {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
.impact-kind-tag {
  padding: 0 6px;
  border-radius: 9px;
  font-size: 11px;
  line-height: 17px;
  background: #fff;
  border: 1px solid currentColor;
}
.impact-path {
  font-size: 11.5px;
  color: var(--ui-text-body);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.impact-state {
  font-size: 11.5px;
  color: var(--ui-text-muted);
}
.impact-state.is-unresolved {
  color: var(--lineage-unresolved);
  border-bottom: 1px dashed currentColor;
  cursor: help;
}
.impact-foot {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 8px 14px;
  border-top: 1px solid var(--color-border);
}
.impact-foot-note {
  font-size: 11.5px;
  color: var(--ui-text-muted);
}
/*
 * <1199：条件区与清单上下排列。条件区改成多列网格——单列纵向排下来有 570px 高，
 * 清单会被推出一屏之外，用户点完「开始分析」还得往下滚才看得到结果。
 */
@media (max-width: 1199px) {
  .impact { flex-direction: column; }
  .impact-form {
    width: 100%;
    flex: none;
    max-height: none;
    overflow: visible;
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px 18px;
    align-items: start;
  }
  /* 分析对象与说明各占整行，其余条件两两并排 */
  .impact-form > .impact-block:first-child,
  .impact-actions,
  .impact-scope { grid-column: 1 / -1; }
  .impact-actions { margin-top: 0; }
  .impact-scope { padding-top: 8px; }
}
@media (max-width: 760px) {
  .impact-form { grid-template-columns: minmax(0, 1fr); }
}
@media (prefers-reduced-motion: reduce) {
  .sk-line { animation: none; }
}
</style>
