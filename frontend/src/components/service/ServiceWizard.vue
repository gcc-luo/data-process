<script setup>
import { computed, inject, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import SqlMonaco from '../../SqlMonaco.vue'
import { serviceRequest, serviceWrite } from '../../service-api.js'
import {
  CONDITION_OPERATORS,
  PARAMETER_TYPES,
  SORT_DIRECTIONS,
  addCondition,
  addParameter,
  addSort,
  buildDebugParams,
  changeCondition,
  changeParameter,
  changeSort,
  fromServerDefinition,
  newDraft,
  removeCondition,
  removeParameter,
  removeSort,
  switchMode,
  toDraftPayload,
  validateStep,
} from '../../service-form.js'

const OPERATOR_LABELS = {
  EQ: '等于 (=)',
  NE: '不等于 (!=)',
  GT: '大于 (>)',
  GTE: '大于等于 (>=)',
  LT: '小于 (<)',
  LTE: '小于等于 (<=)',
  CONTAINS: '包含 (LIKE)',
  STARTS_WITH: '开头匹配',
}

const WIZARD_STEPS = [
  { index: 0, label: '基本信息' },
  { index: 1, label: '查询配置' },
  { index: 2, label: '在线调试' },
  { index: 3, label: '发布确认' },
]

const SQL_PLACEHOLDER = `SELECT
  o.order_id,
  c.customer_name
FROM orders o
INNER JOIN customers c ON o.customer_id = c.customer_id
WHERE o.customer_id = :customerId
ORDER BY o.order_id DESC`

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  serviceId: { type: Number, default: null },
  initialStep: { type: Number, default: 0 },
  sources: { type: Array, default: () => [] },
  sqlDialects: { type: Object, default: () => ({}) },
})

const emit = defineEmits(['update:modelValue', 'saved', 'published'])
const can = inject('canPermission', () => false)

const step = ref(0)
const draft = ref(newDraft())
const currentId = ref(null)
const draftRevision = ref(0)
const serviceState = ref('DRAFT')
const publishedVersion = ref(null)
const lastSavedSnapshot = ref('')

const loading = ref(false)
const saving = ref(false)
const debugging = ref(false)
const publishing = ref(false)
const stepError = ref('')

const allObjects = ref([])
const objectDetails = ref({})

const debugValues = ref({})
const debugPage = ref(1)
const debugSize = ref(20)
const debugResult = ref(null)
const showRawJson = ref(false)

const fieldSearch = ref('')
const showSelectedFieldsOnly = ref(false)
const sqlSchemaSearch = ref('')
const sqlRulesOpen = ref(false)
const sqlExpandedTables = ref({})
const sqlEditorRef = ref(null)
const sqlInsertNotice = ref('')
const debugReqOpen = ref(false)
const copiedKey = ref('')

let insertNoticeTimer = null
let copiedTimer = null

const visible = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value),
})

const canEdit = computed(() =>
  currentId.value ? can('service.definition.update') : can('service.definition.create')
)
const canDebug = computed(() => can('service.definition.debug'))
const canPublish = computed(() => can('service.definition.publish'))

const isDirty = computed(() => JSON.stringify(toDraftPayload(draft.value)) !== lastSavedSnapshot.value)

const selectedSource = computed(() =>
  props.sources.find(s => s.id === draft.value.sourceId) || null
)

const sourceObjects = computed(() =>
  draft.value.sourceId
    ? allObjects.value.filter(o => o.identity?.sourceId === draft.value.sourceId)
    : []
)

const primaryObjectId = computed({
  get: () => (draft.value.objectIds.length ? draft.value.objectIds[0] : null),
  set: value => {
    fieldSearch.value = ''
    showSelectedFieldsOnly.value = false
    draft.value = {
      ...draft.value,
      objectIds: value ? [value] : [],
      outputFields: [],
      conditions: [],
      sort: [],
    }
    if (value) void ensureObjectDetail(value)
  },
})

const primaryObjectFields = computed(() => {
  const id = primaryObjectId.value
  return id && objectDetails.value[id]?.fields ? objectDetails.value[id].fields : []
})

const outputFieldSet = computed(() => new Set(draft.value.outputFields || []))

const filteredPrimaryFields = computed(() => {
  const q = fieldSearch.value.trim().toLowerCase()
  return primaryObjectFields.value.filter(field => {
    if (showSelectedFieldsOnly.value && !outputFieldSet.value.has(field.name)) return false
    if (!q) return true
    return (
      String(field.name || '').toLowerCase().includes(q) ||
      String(field.remarks || '').toLowerCase().includes(q)
    )
  })
})

const primaryHasPrimaryKeyMeta = computed(() =>
  primaryObjectFields.value.some(f => Boolean(f.primaryKey))
)

const sortHasPrimaryKey = computed(() =>
  (draft.value.sort || []).some(s =>
    primaryObjectFields.value.some(f => f.name === s.field && f.primaryKey)
  )
)

const selectedSqlObjects = computed(() =>
  draft.value.objectIds.map(id => ({
    id,
    summary: allObjects.value.find(o => o.id === id),
    detail: objectDetails.value[id],
  }))
)

const undeclaredSqlParams = computed(() => {
  if (draft.value.mode !== 'SQL') return []
  const stripped = String(draft.value.sql || '')
    .replace(/'(?:''|[^'])*'/g, ' ')
    .replace(/--[^\n]*/g, ' ')
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
  const declared = new Set(
    (draft.value.parameters || [])
      .map(p => String(p.name || '').trim())
      .filter(Boolean)
  )
  const found = []
  const seen = new Set()
  const re = /(^|[^:]):([A-Za-z][A-Za-z0-9_]*)/g
  let match
  while ((match = re.exec(stripped)) !== null) {
    const name = match[2]
    if (name === 'page' || name === 'size' || declared.has(name) || seen.has(name)) continue
    seen.add(name)
    found.push(name)
  }
  return found
})

const sqlDialectVerified = computed(() => {
  const type = selectedSource.value?.type
  return type ? props.sqlDialects?.[type] === 'VERIFIED' : false
})

const debugRequestPreview = computed(() => {
  const clean = {}
  for (const p of draft.value.parameters || []) {
    const val = debugValues.value[p.name]
    if (val !== undefined && val !== null && String(val).trim() !== '') {
      clean[p.name] = val
    }
  }
  clean.page = debugPage.value
  clean.size = debugSize.value
  const path = draft.value.path || '<path>'
  if (draft.value.method === 'GET') {
    const q = new URLSearchParams()
    for (const [k, v] of Object.entries(clean)) q.set(k, String(v))
    return `GET /api/data-service/${path}?${q.toString()}`
  }
  return `POST /api/data-service/${path}\n${JSON.stringify(clean, null, 2)}`
})

const debugEndpointLine = computed(() => {
  const path = draft.value.path || '<path>'
  if (draft.value.method !== 'GET') return `/api/data-service/${path}`
  const q = new URLSearchParams()
  for (const p of draft.value.parameters || []) {
    const val = debugValues.value[p.name]
    if (val !== undefined && val !== null && String(val).trim() !== '') {
      q.set(p.name, String(val))
    }
  }
  q.set('page', String(debugPage.value || 1))
  q.set('size', String(debugSize.value || 20))
  return `/api/data-service/${path}?${q.toString()}`
})

const debugColumns = computed(() => {
  if (!debugResult.value?.data?.length) return draft.value.outputFields || []
  return Object.keys(debugResult.value.data[0])
})

const debugTotalPages = computed(() => {
  const total = Number(debugResult.value?.page?.total || 0)
  const size = Number(debugResult.value?.page?.size || debugSize.value || 1)
  return Math.max(1, Math.ceil(total / Math.max(1, size)))
})

async function loadAllObjects() {
  if (!can('datasource.object.read')) {
    allObjects.value = []
    return
  }
  const items = []
  let page = 1
  const size = 100
  while (page <= 10) {
    const res = await serviceRequest(`/api/data-objects?page=${page}&size=${size}`)
    const batch = Array.isArray(res?.rows) ? res.rows : []
    items.push(...batch)
    if (!res?.total || items.length >= res.total || batch.length < size) break
    page++
  }
  allObjects.value = items
}

async function ensureObjectDetail(id) {
  if (!id || objectDetails.value[id] || !can('datasource.object.read')) return
  const detail = await serviceRequest(`/api/data-objects/${id}`)
  if (detail) {
    objectDetails.value = { ...objectDetails.value, [id]: detail }
  }
}

async function initWizard() {
  stepError.value = ''
  debugResult.value = null
  debugValues.value = {}
  showRawJson.value = false
  fieldSearch.value = ''
  showSelectedFieldsOnly.value = false
  sqlSchemaSearch.value = ''
  sqlRulesOpen.value = false
  sqlExpandedTables.value = {}
  sqlInsertNotice.value = ''
  copiedKey.value = ''
  loading.value = true
  try {
    await loadAllObjects()
    if (props.serviceId) {
      const res = await serviceRequest(`/api/data-service-admin/services/${props.serviceId}`)
      currentId.value = res.id
      draftRevision.value = res.revision
      serviceState.value = res.state
      publishedVersion.value = res.publishedVersion
      draft.value = fromServerDefinition(res.definition)
      lastSavedSnapshot.value = JSON.stringify(toDraftPayload(draft.value))
      await Promise.all((draft.value.objectIds || []).map(id => ensureObjectDetail(id)))
      const expanded = {}
      for (const id of draft.value.objectIds || []) expanded[id] = true
      sqlExpandedTables.value = expanded
      debugSize.value = Math.min(20, draft.value.maxPageSize || 20)
      step.value = Math.min(3, Math.max(0, props.initialStep || 0))
    } else {
      currentId.value = null
      draftRevision.value = 0
      serviceState.value = 'DRAFT'
      publishedVersion.value = null
      draft.value = newDraft()
      lastSavedSnapshot.value = JSON.stringify(toDraftPayload(draft.value))
      debugSize.value = 20
      step.value = 0
    }
    debugReqOpen.value = draft.value.method === 'POST'
  } catch (e) {
    stepError.value = e.message || '加载服务配置失败'
  } finally {
    loading.value = false
  }
}

watch(
  () => props.modelValue,
  open => {
    if (open) void initWizard()
  }
)

watch(
  () => draft.value.objectIds,
  ids => {
    const nextExpanded = { ...sqlExpandedTables.value }
    let changed = false
    for (const id of ids || []) {
      void ensureObjectDetail(id)
      if (!(id in nextExpanded)) {
        nextExpanded[id] = true
        changed = true
      }
    }
    if (changed) sqlExpandedTables.value = nextExpanded
  },
  { deep: true }
)

onBeforeUnmount(() => {
  clearTimeout(insertNoticeTimer)
  clearTimeout(copiedTimer)
})

function onSourceChange(sourceId) {
  fieldSearch.value = ''
  showSelectedFieldsOnly.value = false
  sqlSchemaSearch.value = ''
  sqlExpandedTables.value = {}
  draft.value = {
    ...draft.value,
    sourceId,
    objectIds: [],
    outputFields: [],
    conditions: [],
    sort: [],
  }
}

function onModeChange(nextMode) {
  stepError.value = ''
  draft.value = switchMode(draft.value, nextMode)
}

function selectAllFields() {
  draft.value = {
    ...draft.value,
    outputFields: primaryObjectFields.value.map(f => f.name),
  }
}

function clearFields() {
  draft.value = { ...draft.value, outputFields: [] }
}

function toggleOutputField(fieldName) {
  if (!canEdit.value) return
  const current = draft.value.outputFields || []
  const next = current.includes(fieldName)
    ? current.filter(name => name !== fieldName)
    : [...current, fieldName]
  draft.value = { ...draft.value, outputFields: next }
}

function formatFieldType(field) {
  const base = String(field?.type || '').trim()
  if (!base) return ''
  if (base.includes('(')) return base
  if (field.length > 0 && field.scale > 0) return `${base}(${field.length},${field.scale})`
  if (field.length > 0) return `${base}(${field.length})`
  return base
}

function toggleSqlTable(id) {
  sqlExpandedTables.value = {
    ...sqlExpandedTables.value,
    [id]: !(sqlExpandedTables.value[id] ?? true),
  }
}

function filteredTableFields(entry) {
  const fields = entry.detail?.fields || []
  const q = sqlSchemaSearch.value.trim().toLowerCase()
  if (!q) return fields
  const tableName = String(entry.summary?.identity?.table || '').toLowerCase()
  if (tableName.includes(q)) return fields
  return fields.filter(f =>
    String(f.name || '').toLowerCase().includes(q) ||
    String(f.remarks || '').toLowerCase().includes(q)
  )
}

function insertSqlToken(token) {
  if (!canEdit.value || !token) return
  if (sqlEditorRef.value?.insertText) {
    sqlEditorRef.value.insertText(token)
  } else {
    const current = draft.value.sql || ''
    const sep = current && !/\s$/.test(current) ? ' ' : ''
    draft.value = { ...draft.value, sql: `${current}${sep}${token}` }
  }
  sqlInsertNotice.value = `已插入 ${token}`
  clearTimeout(insertNoticeTimer)
  insertNoticeTimer = setTimeout(() => {
    sqlInsertNotice.value = ''
  }, 1300)
}

function quickAddSqlParam(name) {
  if (!canEdit.value || !name) return
  const next = addParameter(draft.value)
  const idx = next.parameters.length - 1
  draft.value = changeParameter(next, idx, { name, type: 'STRING', required: false })
}

async function copyText(text, key) {
  if (!text) return
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      document.body.removeChild(ta)
    }
    copiedKey.value = key
    clearTimeout(copiedTimer)
    copiedTimer = setTimeout(() => {
      copiedKey.value = ''
    }, 1300)
  } catch {
    ElMessage.warning('复制失败，请手动复制')
  }
}

function stepDebugPage(delta) {
  const current = Number(debugPage.value || 1)
  const next = Math.max(1, Math.min(debugTotalPages.value, current + delta))
  if (next === current || debugging.value || !canDebug.value) return
  debugPage.value = next
  void runDebug()
}

function onAddParam() { draft.value = addParameter(draft.value) }
function onChangeParam(index, patch) { draft.value = changeParameter(draft.value, index, patch) }
function onRemoveParam(index) { draft.value = removeParameter(draft.value, index) }

function onAddCond() { draft.value = addCondition(draft.value) }
function onChangeCond(index, patch) { draft.value = changeCondition(draft.value, index, patch) }
function onRemoveCond(index) { draft.value = removeCondition(draft.value, index) }

function onAddSortRow() { draft.value = addSort(draft.value) }
function onChangeSortRow(index, patch) { draft.value = changeSort(draft.value, index, patch) }
function onRemoveSortRow(index) { draft.value = removeSort(draft.value, index) }

async function persistDraft() {
  const err0 = validateStep(draft.value, 0)
  if (err0) { stepError.value = err0; step.value = 0; return false }
  const err1 = validateStep(draft.value, 1)
  if (err1) { stepError.value = err1; step.value = 1; return false }

  saving.value = true
  stepError.value = ''
  try {
    const payload = toDraftPayload(draft.value)
    if (!currentId.value) {
      const created = await serviceWrite('/api/data-service-admin/services', 'POST', payload)
      currentId.value = created.id
      draftRevision.value = created.revision
      serviceState.value = 'DRAFT'
    } else {
      const updated = await serviceWrite(`/api/data-service-admin/services/${currentId.value}/draft`, 'PUT', {
        revision: draftRevision.value,
        definition: payload,
      })
      draftRevision.value = updated.revision
    }
    lastSavedSnapshot.value = JSON.stringify(payload)
    ElMessage.success('草稿已保存')
    emit('saved')
    return true
  } catch (e) {
    stepError.value = e.message || '保存草稿失败'
    return false
  } finally {
    saving.value = false
  }
}

async function goNext() {
  stepError.value = ''
  const err = validateStep(draft.value, step.value)
  if (err) {
    stepError.value = err
    return
  }
  if (step.value === 1) {
    if ((!currentId.value || isDirty.value) && canEdit.value) {
      const ok = await persistDraft()
      if (!ok) return
    }
    if (!currentId.value) {
      stepError.value = '请先保存服务草稿后再进入调试'
      return
    }
    debugSize.value = Math.min(debugSize.value || 20, draft.value.maxPageSize || 20)
    debugReqOpen.value = draft.value.method === 'POST'
  }
  if (step.value < 3) step.value++
}

function goPrev() {
  stepError.value = ''
  if (step.value > 0) step.value--
}

async function runDebug() {
  stepError.value = ''
  if (isDirty.value && canEdit.value) {
    const ok = await persistDraft()
    if (!ok) return
  }
  if (!currentId.value) {
    stepError.value = '请先保存草稿'
    return
  }
  let params
  try {
    params = buildDebugParams(draft.value.parameters, debugValues.value)
  } catch (e) {
    stepError.value = e.message
    return
  }
  debugging.value = true
  try {
    debugResult.value = await serviceWrite(`/api/data-service-admin/services/${currentId.value}/debug`, 'POST', {
      revision: draftRevision.value,
      params,
      page: debugPage.value,
      size: debugSize.value,
    })
  } catch (e) {
    debugResult.value = null
    stepError.value = e.message || '草稿调试执行失败'
  } finally {
    debugging.value = false
  }
}

async function publishService() {
  stepError.value = ''
  if (isDirty.value && canEdit.value) {
    const ok = await persistDraft()
    if (!ok) return
  }
  if (!currentId.value) {
    stepError.value = '请先保存草稿后再发布'
    return
  }
  publishing.value = true
  try {
    const res = await serviceWrite(`/api/data-service-admin/services/${currentId.value}/publish`, 'POST', {
      revision: draftRevision.value,
    })
    serviceState.value = 'PUBLISHED'
    publishedVersion.value = res.version
    ElMessage.success(`发布成功，线上版本 v${res.version}`)
    emit('published')
    visible.value = false
  } catch (e) {
    stepError.value = e.message || '发布失败'
  } finally {
    publishing.value = false
  }
}

async function handleClose() {
  if (isDirty.value) {
    try {
      await ElMessageBox.confirm('当前向导有未保存的更改，关闭后将丢失修改。确定关闭吗？', '未保存提醒', {
        type: 'warning',
        confirmButtonText: '放弃更改并关闭',
        cancelButtonText: '继续编辑',
      })
    } catch {
      return
    }
  }
  visible.value = false
}

function objectDisplayName(item) {
  if (!item) return '—'
  return item.name ? `${item.name}（${item.identity?.table}）` : item.identity?.table || `对象 ${item.id}`
}
</script>

<template>
  <el-dialog
    :model-value="visible"
    class="service-wizard-dialog"
    width="min(1220px, 96vw)"
    top="3.5vh"
    :before-close="handleClose"
    destroy-on-close
  >
    <template #header>
      <div class="wizard-dialog-header">
        <span class="wizard-title">{{ currentId ? '配置数据服务' : '新增数据服务' }}</span>
        <template v-if="draft.name || currentId">
          <span class="header-sep">/</span>
          <span class="wizard-service-name">{{ draft.name || `#${currentId}` }}</span>
        </template>
        <span v-if="draft.path" class="header-endpoint-pill mono">
          {{ draft.method }} /api/data-service/{{ draft.path }}
        </span>
      </div>
    </template>

    <div v-loading="loading" class="wizard-shell">
      <!-- Compact Stepper -->
      <div class="wizard-stepper" aria-label="配置步骤">
        <template v-for="(item, idx) in WIZARD_STEPS" :key="item.index">
          <div
            class="stepper-item"
            :class="{ done: step > item.index, active: step === item.index }"
          >
            <span class="stepper-dot">{{ step > item.index ? '✓' : item.index + 1 }}</span>
            <span class="stepper-label">{{ item.label }}</span>
          </div>
          <div
            v-if="idx < WIZARD_STEPS.length - 1"
            class="stepper-line"
            :class="{ done: step > item.index }"
          />
        </template>
      </div>

      <el-alert v-if="stepError" :title="stepError" type="error" show-icon closable class="wizard-alert" @close="stepError = ''" />

      <div class="wizard-body">
        <!-- Step 0: Basic Info -->
        <el-form v-if="step === 0" label-position="top" class="step-panel surface-panel">
          <div class="form-grid">
            <el-form-item label="服务名称" required>
              <el-input v-model="draft.name" maxlength="160" :disabled="!canEdit" placeholder="例如：客户订单分页查询" />
            </el-form-item>
            <el-form-item label="请求方式" required>
              <el-radio-group v-model="draft.method" :disabled="!canEdit">
                <el-radio-button value="GET">GET</el-radio-button>
                <el-radio-button value="POST">POST</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item label="服务路径" required>
              <el-input v-model="draft.path" maxlength="180" :disabled="!canEdit" placeholder="customer/orders">
                <template #prepend>/api/data-service/</template>
              </el-input>
            </el-form-item>
            <el-form-item label="每页最大行数" required>
              <el-input-number v-model="draft.maxPageSize" :min="1" :max="1000" :disabled="!canEdit" />
            </el-form-item>
          </div>
          <el-form-item label="服务描述">
            <el-input v-model="draft.description" type="textarea" :rows="3" maxlength="1000" show-word-limit :disabled="!canEdit" placeholder="说明接口用途、调用方和使用注意事项" />
          </el-form-item>
          <el-alert
            v-if="draft.method === 'GET'"
            title="安全提示：GET 请求的参数会出现在 URL 查询串及访问记录中，请勿将敏感信息设为 GET 参数；复杂或含敏感筛选条件建议使用 POST。"
            type="info"
            :closable="false"
            show-icon
          />
        </el-form>

        <!-- Step 1: Query Config -->
        <div v-else-if="step === 1" class="step-panel">
          <!-- Context Ribbon -->
          <div class="context-ribbon">
            <div class="ribbon-left">
              <div class="ribbon-group">
                <span class="ribbon-label">查询模式</span>
                <div class="seg-group" :class="{ disabled: !canEdit }">
                  <button
                    type="button"
                    class="seg-btn"
                    :class="{ active: draft.mode === 'OBJECT' }"
                    :disabled="!canEdit"
                    @click="onModeChange('OBJECT')"
                  >单对象查询</button>
                  <button
                    type="button"
                    class="seg-btn"
                    :class="{ active: draft.mode === 'SQL' }"
                    :disabled="!canEdit"
                    @click="onModeChange('SQL')"
                  >只读 SQL 查询</button>
                </div>
              </div>

              <span class="ribbon-divider" />

              <div class="ribbon-group">
                <span class="ribbon-label">数据源</span>
                <el-select
                  :model-value="draft.sourceId"
                  :disabled="!canEdit"
                  placeholder="选择数据源"
                  filterable
                  class="ribbon-select-source"
                  @change="onSourceChange"
                >
                  <el-option v-for="s in sources" :key="s.id" :label="`${s.name}（${s.type}）`" :value="s.id" />
                </el-select>
              </div>

              <template v-if="draft.mode === 'OBJECT'">
                <div class="ribbon-group">
                  <span class="ribbon-label">数据对象</span>
                  <el-select
                    v-model="primaryObjectId"
                    :disabled="!canEdit || !draft.sourceId"
                    placeholder="请先选择数据源，再选择对象"
                    filterable
                    class="ribbon-select-object"
                  >
                    <el-option v-for="obj in sourceObjects" :key="obj.id" :label="objectDisplayName(obj)" :value="obj.id" />
                  </el-select>
                </div>
              </template>

              <template v-else-if="selectedSource">
                <span
                  class="dialect-pill"
                  :class="sqlDialectVerified ? 'verified' : 'unverified'"
                >
                  <span class="status-dot" />
                  {{ sqlDialectVerified ? '方言安全已验证' : '方言未验证 · fail-closed' }}
                </span>
              </template>
            </div>

            <div class="ribbon-right">
              <span v-if="draft.mode === 'OBJECT' && primaryObjectId" class="ribbon-stat">
                共 <strong class="mono">{{ primaryObjectFields.length }}</strong> 个物理字段
              </span>
              <button
                v-if="draft.mode === 'SQL'"
                type="button"
                class="rules-toggle-btn"
                @click="sqlRulesOpen = !sqlRulesOpen"
              >
                SQL 安全约束说明 {{ sqlRulesOpen ? '▴' : '▾' }}
              </button>
            </div>
          </div>

          <!-- OBJECT MODE: Split Workbench -->
          <div v-if="draft.mode === 'OBJECT'" class="workbench-frame object-workbench">
            <!-- Left Pane: Searchable Field Matrix -->
            <div class="pane-fields">
              <div class="pane-head">
                <div class="pane-head-left">
                  <strong>输出字段</strong>
                  <span class="count-pill mono">已选 {{ draft.outputFields.length }} / {{ primaryObjectFields.length }}</span>
                </div>
                <div v-if="primaryObjectFields.length" class="pane-head-actions">
                  <button
                    type="button"
                    class="filter-toggle-btn"
                    :class="{ active: showSelectedFieldsOnly }"
                    @click="showSelectedFieldsOnly = !showSelectedFieldsOnly"
                  >仅看已选</button>
                  <template v-if="canEdit">
                    <el-button link type="primary" size="small" @click="selectAllFields">全选</el-button>
                    <span class="action-sep">|</span>
                    <el-button link size="small" @click="clearFields">清空</el-button>
                  </template>
                </div>
              </div>

              <div class="field-search-bar">
                <el-input
                  v-model="fieldSearch"
                  clearable
                  size="small"
                  :disabled="!primaryObjectFields.length"
                  placeholder="按字段名或中文注释快速筛选…"
                />
              </div>

              <div v-if="primaryObjectFields.length" class="field-col-header">
                <span />
                <span>字段名与业务说明</span>
                <span>类型 / 键</span>
              </div>

              <div class="field-list ds-scroll">
                <template v-if="!primaryObjectId">
                  <div class="pane-empty">请在上方选择一个已登记的数据对象，查看其物理字段清单。</div>
                </template>
                <template v-else-if="!primaryObjectFields.length">
                  <div class="pane-empty">正在加载字段或当前对象暂无已登记字段。</div>
                </template>
                <template v-else-if="!filteredPrimaryFields.length">
                  <div class="pane-empty">未找到匹配的字段</div>
                </template>
                <template v-else>
                  <div
                    v-for="field in filteredPrimaryFields"
                    :key="field.name"
                    class="field-row"
                    :class="{ selected: outputFieldSet.has(field.name), readonly: !canEdit }"
                    @click="toggleOutputField(field.name)"
                  >
                    <el-checkbox
                      :model-value="outputFieldSet.has(field.name)"
                      :disabled="!canEdit"
                      @click.stop
                      @change="toggleOutputField(field.name)"
                    />
                    <div class="field-meta">
                      <div class="field-name-line">
                        <span class="field-name mono">{{ field.name }}</span>
                        <span v-if="field.primaryKey" class="pk-badge mono">PK</span>
                      </div>
                      <div class="field-remarks-line" :title="field.remarks || ''">
                        {{ field.remarks || '—' }}
                      </div>
                    </div>
                    <span v-if="formatFieldType(field)" class="field-type-tag mono">
                      {{ formatFieldType(field) }}
                    </span>
                  </div>
                </template>
              </div>

              <div v-if="primaryObjectFields.length" class="selected-strip">
                <div class="selected-strip-title">已选输出列预览{{ canEdit ? '（点击 × 移除）' : '' }}</div>
                <div class="selected-chips ds-scroll">
                  <span v-if="!draft.outputFields.length" class="muted-tip">暂未选择任何输出字段</span>
                  <span
                    v-for="name in draft.outputFields"
                    :key="name"
                    class="selected-chip mono"
                  >
                    <span>{{ name }}</span>
                    <button
                      v-if="canEdit"
                      type="button"
                      class="chip-remove"
                      :aria-label="`移除 ${name}`"
                      @click.stop="toggleOutputField(name)"
                    >×</button>
                  </span>
                </div>
              </div>
            </div>

            <!-- Right Pane: Parameters, Conditions, Sort -->
            <div class="pane-rules ds-scroll">
              <!-- Parameters -->
              <div class="rule-block">
                <div class="rule-head">
                  <div class="rule-head-title">
                    <strong>入参定义</strong>
                    <span class="rule-hint">分页参数 page / size 自动保留</span>
                  </div>
                  <el-button v-if="canEdit" size="small" class="soft-add-btn" @click="onAddParam">＋ 添加入参</el-button>
                </div>
                <div v-if="!draft.parameters.length" class="muted-tip">无自定义入参；调用时仍支持分页参数 page 与 size。</div>
                <template v-else>
                  <div class="rule-col-head param-grid">
                    <span>参数名</span>
                    <span>数据类型</span>
                    <span class="center">必填</span>
                    <span />
                  </div>
                  <div class="rule-rows">
                    <div v-for="(param, idx) in draft.parameters" :key="idx" class="param-grid rule-row">
                      <el-input
                        :model-value="param.name"
                        size="small"
                        :disabled="!canEdit"
                        placeholder="参数名（如 customerId）"
                        @update:model-value="onChangeParam(idx, { name: $event })"
                      />
                      <el-select
                        :model-value="param.type"
                        size="small"
                        :disabled="!canEdit"
                        @update:model-value="onChangeParam(idx, { type: $event })"
                      >
                        <el-option v-for="t in PARAMETER_TYPES" :key="t" :label="t" :value="t" />
                      </el-select>
                      <div class="center">
                        <el-checkbox
                          :model-value="param.required"
                          :disabled="!canEdit"
                          @update:model-value="onChangeParam(idx, { required: $event })"
                        />
                      </div>
                      <button
                        v-if="canEdit"
                        type="button"
                        class="row-remove-btn"
                        title="移除入参"
                        @click="onRemoveParam(idx)"
                      >✕</button>
                    </div>
                  </div>
                </template>
              </div>

              <!-- Filter Conditions -->
              <div class="rule-block">
                <div class="rule-head">
                  <div class="rule-head-title">
                    <strong>过滤条件</strong>
                    <span class="rule-hint">多条件默认 AND 组合</span>
                  </div>
                  <el-button v-if="canEdit" size="small" class="soft-add-btn" @click="onAddCond">＋ 添加条件</el-button>
                </div>
                <div v-if="!draft.conditions.length" class="muted-tip">未配置过滤条件时，将分页返回所选字段全部记录（建议配合条件和排序使用）。</div>
                <template v-else>
                  <div class="rule-col-head cond-grid">
                    <span>数据字段</span>
                    <span>运算符</span>
                    <span>绑定入参</span>
                    <span />
                  </div>
                  <div class="rule-rows">
                    <div v-for="(cond, idx) in draft.conditions" :key="idx" class="cond-grid rule-row">
                      <el-select
                        :model-value="cond.field"
                        size="small"
                        :disabled="!canEdit"
                        filterable
                        placeholder="选择字段"
                        @update:model-value="onChangeCond(idx, { field: $event })"
                      >
                        <el-option v-for="f in primaryObjectFields" :key="f.name" :label="f.name" :value="f.name" />
                      </el-select>
                      <el-select
                        :model-value="cond.operator"
                        size="small"
                        :disabled="!canEdit"
                        @update:model-value="onChangeCond(idx, { operator: $event })"
                      >
                        <el-option v-for="op in CONDITION_OPERATORS" :key="op" :label="OPERATOR_LABELS[op] || op" :value="op" />
                      </el-select>
                      <el-select
                        :model-value="cond.parameter"
                        size="small"
                        class="param-bind-select"
                        :disabled="!canEdit"
                        placeholder="绑定入参"
                        @update:model-value="onChangeCond(idx, { parameter: $event })"
                      >
                        <el-option v-for="p in draft.parameters" :key="p.name" :label="`:${p.name}`" :value="p.name" />
                      </el-select>
                      <button
                        v-if="canEdit"
                        type="button"
                        class="row-remove-btn"
                        title="移除条件"
                        @click="onRemoveCond(idx)"
                      >✕</button>
                    </div>
                  </div>
                </template>
              </div>

              <!-- Sort Rules -->
              <div class="rule-block">
                <div class="rule-head">
                  <div class="rule-head-title">
                    <strong>排序规则</strong>
                    <span
                      v-if="primaryObjectFields.length && primaryHasPrimaryKeyMeta"
                      class="stability-badge"
                      :class="sortHasPrimaryKey ? 'ok' : 'warn'"
                    >
                      {{ sortHasPrimaryKey ? '✓ 已含主键，分页稳定' : '建议补充唯一键排序' }}
                    </span>
                  </div>
                  <el-button v-if="canEdit" size="small" class="soft-add-btn" @click="onAddSortRow">＋ 添加排序</el-button>
                </div>
                <div v-if="!draft.sort.length" class="muted-tip">暂未配置排序规则；建议至少按唯一键排序以保障翻页稳定。</div>
                <div v-else class="rule-rows">
                  <div v-for="(s, idx) in draft.sort" :key="idx" class="sort-grid rule-row">
                    <el-select
                      :model-value="s.field"
                      size="small"
                      :disabled="!canEdit"
                      filterable
                      placeholder="排序字段"
                      @update:model-value="onChangeSortRow(idx, { field: $event })"
                    >
                      <el-option v-for="f in primaryObjectFields" :key="f.name" :label="f.name" :value="f.name" />
                    </el-select>
                    <div class="seg-group seg-compact" :class="{ disabled: !canEdit }">
                      <button
                        type="button"
                        class="seg-btn"
                        :class="{ active: s.direction === 'ASC' }"
                        :disabled="!canEdit"
                        @click="onChangeSortRow(idx, { direction: 'ASC' })"
                      >↑ 升序</button>
                      <button
                        type="button"
                        class="seg-btn"
                        :class="{ active: s.direction === 'DESC' }"
                        :disabled="!canEdit"
                        @click="onChangeSortRow(idx, { direction: 'DESC' })"
                      >↓ 降序</button>
                    </div>
                    <button
                      v-if="canEdit"
                      type="button"
                      class="row-remove-btn"
                      title="移除排序"
                      @click="onRemoveSortRow(idx)"
                    >✕</button>
                  </div>
                </div>
                <p class="rule-footnote">
                  分页稳定性提示：建议在排序末尾包含唯一键，避免多页查询顺序随源表写入而波动。
                </p>
              </div>
            </div>
          </div>

          <!-- SQL MODE: Schema Explorer + Monaco SQL Workbench -->
          <template v-else>
            <el-alert
              v-if="selectedSource && !sqlDialectVerified"
              :title="`当前数据源方言（${selectedSource.type}）尚未完成 SQL 安全验证，服务端处于 fail-closed 状态，调试与发布会被拒绝；请先联系管理员完成方言验证或改用单对象模式。`"
              type="warning"
              :closable="false"
              show-icon
            />

            <div v-if="sqlRulesOpen" class="sql-rules-drawer">
              SQL 校验规则：仅允许单条 <code class="mono">SELECT</code> 语句，仅可引用左侧已选同源对象与已登记列；支持 <code class="mono">INNER / LEFT JOIN</code> 和 <code class="mono">:paramName</code> 命名参数；首版禁止 <code class="mono">SELECT *</code>、CTE、子查询、系统表与副作用函数。请以 <code class="mono">WHERE ... ORDER BY ...</code> 编写，分页包装由服务端自动处理。
            </div>

            <div class="workbench-frame sql-workbench">
              <!-- Left Pane: Schema Explorer -->
              <div class="pane-schema">
                <div class="pane-head">
                  <strong>同源关联对象</strong>
                  <span class="count-pill mono">已选 {{ draft.objectIds.length }} / 32</span>
                </div>

                <div class="schema-controls">
                  <el-select
                    v-model="draft.objectIds"
                    :disabled="!canEdit || !draft.sourceId"
                    multiple
                    collapse-tags
                    collapse-tags-tooltip
                    filterable
                    size="small"
                    placeholder="选择当前数据源的已登记对象"
                  >
                    <el-option v-for="obj in sourceObjects" :key="obj.id" :label="objectDisplayName(obj)" :value="obj.id" />
                  </el-select>
                  <el-input
                    v-model="sqlSchemaSearch"
                    size="small"
                    clearable
                    :disabled="!selectedSqlObjects.length"
                    placeholder="筛选表或字段名（点击插入 SQL）…"
                  />
                </div>

                <div class="schema-tree ds-scroll">
                  <div v-if="!selectedSqlObjects.length" class="pane-empty">
                    请先在上方选择关联对象，即可在此浏览表字段并点击插入 SQL。
                  </div>
                  <div v-for="entry in selectedSqlObjects" :key="entry.id" class="schema-card">
                    <div class="schema-card-head" @click="toggleSqlTable(entry.id)">
                      <div class="schema-card-title">
                        <span class="chevron">{{ (sqlExpandedTables[entry.id] ?? true) ? '▾' : '▸' }}</span>
                        <span class="mono table-name">{{ entry.summary?.identity?.table || `#${entry.id}` }}</span>
                        <span v-if="entry.summary?.name" class="table-cn">{{ entry.summary.name }}</span>
                      </div>
                      <button
                        v-if="canEdit && entry.summary?.identity?.table"
                        type="button"
                        class="insert-table-btn"
                        @click.stop="insertSqlToken(entry.summary.identity.table)"
                      >＋ 插入表</button>
                    </div>
                    <div v-if="sqlExpandedTables[entry.id] ?? true" class="schema-col-list">
                      <div v-if="!entry.detail" class="schema-col-empty">加载字段中…</div>
                      <div v-else-if="!filteredTableFields(entry).length" class="schema-col-empty">无匹配字段</div>
                      <div
                        v-for="field in filteredTableFields(entry)"
                        :key="field.name"
                        class="schema-col-row"
                        :class="{ readonly: !canEdit }"
                        :title="canEdit ? `点击插入 ${field.name}${field.remarks ? '（' + field.remarks + '）' : ''}` : field.remarks || field.name"
                        @click="insertSqlToken(field.name)"
                      >
                        <div class="schema-col-left">
                          <span class="mono col-name">{{ field.name }}</span>
                          <span v-if="field.primaryKey" class="pk-badge mono">PK</span>
                        </div>
                        <div class="schema-col-right">
                          <span class="col-type mono">{{ formatFieldType(field) }}</span>
                          <span v-if="canEdit" class="col-plus">＋</span>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>
              </div>

              <!-- Right Pane: Monaco SQL Editor + Parameter Docking -->
              <div class="pane-sql-editor">
                <div class="sql-editor-wrap">
                  <SqlMonaco
                    ref="sqlEditorRef"
                    v-model="draft.sql"
                    :readonly="!canEdit"
                    :show-run="false"
                    badge="只读 SQL"
                    height="230px"
                    :placeholder="SQL_PLACEHOLDER"
                  />
                </div>

                <!-- Parameter Quick-Insert & Undeclared Scanner Bar -->
                <div class="sql-param-bar">
                  <div class="sql-param-pills">
                    <span class="bar-label">点击插入入参：</span>
                    <span v-if="!draft.parameters.length" class="muted-tip">暂无入参</span>
                    <button
                      v-for="p in draft.parameters"
                      :key="p.name || 'unnamed'"
                      type="button"
                      class="param-token-btn mono"
                      :disabled="!canEdit || !p.name"
                      @click="insertSqlToken(`:${p.name}`)"
                    >:{{ p.name || '未命名' }}</button>
                    <span v-if="sqlInsertNotice" class="insert-toast">{{ sqlInsertNotice }}</span>
                  </div>

                  <div v-if="undeclaredSqlParams.length && canEdit" class="undeclared-alert">
                    <span>检测到未声明参数 <code class="mono">:{{ undeclaredSqlParams[0] }}</code></span>
                    <button
                      type="button"
                      class="quick-add-param-btn"
                      @click="quickAddSqlParam(undeclaredSqlParams[0])"
                    >＋ 一键添加</button>
                  </div>
                </div>

                <!-- Docked Parameter List -->
                <div class="sql-params-dock ds-scroll">
                  <div class="rule-head">
                    <div class="rule-head-title">
                      <strong>入参定义</strong>
                      <span class="rule-hint">不可使用保留名 page / size</span>
                    </div>
                    <el-button v-if="canEdit" size="small" class="soft-add-btn" @click="onAddParam">＋ 添加入参</el-button>
                  </div>
                  <div v-if="!draft.parameters.length" class="muted-tip">无自定义入参；调用时仍支持分页参数 page 与 size。</div>
                  <div v-else class="rule-rows">
                    <div v-for="(param, idx) in draft.parameters" :key="idx" class="param-grid rule-row">
                      <el-input
                        :model-value="param.name"
                        size="small"
                        :disabled="!canEdit"
                        placeholder="参数名（如 customerId）"
                        @update:model-value="onChangeParam(idx, { name: $event })"
                      />
                      <el-select
                        :model-value="param.type"
                        size="small"
                        :disabled="!canEdit"
                        @update:model-value="onChangeParam(idx, { type: $event })"
                      >
                        <el-option v-for="t in PARAMETER_TYPES" :key="t" :label="t" :value="t" />
                      </el-select>
                      <div class="center">
                        <el-checkbox
                          :model-value="param.required"
                          :disabled="!canEdit"
                          @update:model-value="onChangeParam(idx, { required: $event })"
                        />
                      </div>
                      <button
                        v-if="canEdit"
                        type="button"
                        class="row-remove-btn"
                        title="移除入参"
                        @click="onRemoveParam(idx)"
                      >✕</button>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </template>
        </div>

        <!-- Step 2: Online Draft Debug Console -->
        <div v-else-if="step === 2" class="step-panel">
          <!-- Unified Endpoint Command Bar -->
          <div class="debug-command-bar">
            <div class="command-url-box">
              <span class="method-badge mono" :class="draft.method === 'POST' ? 'post' : 'get'">{{ draft.method }}</span>
              <span class="command-url mono" :title="debugEndpointLine">{{ debugEndpointLine }}</span>
              <button
                type="button"
                class="copy-inline-btn"
                @click="copyText(debugRequestPreview, 'req')"
              >{{ copiedKey === 'req' ? '已复制 ✓' : '复制请求' }}</button>
            </div>
            <span class="draft-status-pill mono">草稿 v{{ draftRevision || 1 }} · 只读事务</span>
            <el-button v-if="canDebug" type="primary" :loading="debugging" @click="runDebug">
              ▶ 执行调试
            </el-button>
          </div>

          <!-- Split Debug Console -->
          <div class="workbench-frame debug-workbench">
            <!-- Left Pane: Inputs & Pagination -->
            <div class="pane-debug-inputs">
              <div class="pane-head">
                <strong>调试入参</strong>
                <span class="rule-hint">{{ draft.parameters.length }} 个业务参数</span>
              </div>

              <div class="debug-inputs-body ds-scroll">
                <div v-if="!draft.parameters.length" class="muted-tip" style="margin-bottom: 12px">
                  当前服务未定义业务入参，可直接调整分页参数后执行调试。
                </div>

                <div v-for="p in draft.parameters" :key="p.name" class="debug-param-item">
                  <div class="debug-param-label">
                    <span class="mono">{{ p.name }}<span v-if="p.required" class="req-star"> *</span></span>
                    <span class="type-pill mono">{{ p.type }}</span>
                  </div>
                  <el-select
                    v-if="p.type === 'BOOLEAN'"
                    v-model="debugValues[p.name]"
                    size="small"
                    clearable
                    placeholder="true / false"
                    style="width: 100%"
                  >
                    <el-option label="true" value="true" />
                    <el-option label="false" value="false" />
                  </el-select>
                  <el-input
                    v-else
                    v-model="debugValues[p.name]"
                    size="small"
                    clearable
                    :placeholder="p.type === 'DATE' ? '2026-12-01' : (p.type === 'DATETIME' ? '2026-12-01T12:00:00' : `输入 ${p.name}`)"
                    @keyup.enter="canDebug && runDebug()"
                  />
                </div>

                <div class="debug-pagination-box">
                  <div class="debug-sub-title">分页控制</div>
                  <div class="debug-page-grid">
                    <div>
                      <span class="debug-mini-label">页码 (page)</span>
                      <el-input-number v-model="debugPage" size="small" :min="1" :max="10000" controls-position="right" style="width: 100%" />
                    </div>
                    <div>
                      <span class="debug-mini-label">每页条数 (size)</span>
                      <el-input-number v-model="debugSize" size="small" :min="1" :max="draft.maxPageSize || 100" controls-position="right" style="width: 100%" />
                    </div>
                  </div>
                </div>

                <div class="debug-raw-req-box">
                  <button type="button" class="raw-req-toggle" @click="debugReqOpen = !debugReqOpen">
                    <span>完整调用报文预览</span>
                    <span>{{ debugReqOpen ? '▾' : '▸' }}</span>
                  </button>
                  <pre v-if="debugReqOpen" class="code-preview">{{ debugRequestPreview }}</pre>
                </div>
              </div>
            </div>

            <!-- Right Pane: Telemetry + Table/JSON Inspector -->
            <div class="pane-debug-response">
              <div v-if="!debugResult" class="debug-empty-state">
                <div class="empty-title">准备就绪 · 点击上方「执行调试」</div>
                <p class="empty-desc">调试直接复用所选数据源连接在只读事务模式下执行，不会写入数据或影响已发布的线上版本。</p>
                <el-button v-if="canDebug" type="primary" plain :loading="debugging" @click="runDebug">
                  ▶ 立即执行草稿调试
                </el-button>
              </div>

              <template v-else>
                <div class="response-telemetry">
                  <div class="telemetry-stats">
                    <span class="exec-ok-pill mono">
                      <span class="status-dot" />
                      执行成功
                    </span>
                    <span class="stat-item">共 <strong class="mono">{{ debugResult.page?.total ?? 0 }}</strong> 条</span>
                    <span class="stat-sep">|</span>
                    <span class="stat-item">第 <strong class="mono">{{ debugResult.page?.number ?? debugPage }}</strong> / {{ debugTotalPages }} 页</span>
                    <span class="stat-sep">|</span>
                    <span class="stat-item">耗时 <strong class="mono duration-ok">{{ debugResult.durationMs ?? 0 }} ms</strong></span>
                  </div>
                  <div class="telemetry-actions">
                    <div class="seg-group seg-compact">
                      <button
                        type="button"
                        class="seg-btn"
                        :class="{ active: !showRawJson }"
                        @click="showRawJson = false"
                      >表格视图</button>
                      <button
                        type="button"
                        class="seg-btn"
                        :class="{ active: showRawJson }"
                        @click="showRawJson = true"
                      >JSON 响应</button>
                    </div>
                    <button
                      type="button"
                      class="copy-json-btn"
                      @click="copyText(JSON.stringify(debugResult, null, 2), 'json')"
                    >{{ copiedKey === 'json' ? '已复制 ✓' : '复制 JSON' }}</button>
                  </div>
                </div>

                <div class="response-content">
                  <pre v-if="showRawJson" class="json-inspector ds-scroll">{{ JSON.stringify(debugResult, null, 2) }}</pre>
                  <el-table
                    v-else
                    :data="debugResult.data || []"
                    height="100%"
                    class="debug-result-table"
                    empty-text="查询无匹配行"
                  >
                    <el-table-column v-for="col in debugColumns" :key="col" :prop="col" :label="col" min-width="130" show-overflow-tooltip>
                      <template #header>
                        <span class="mono">{{ col }}</span>
                      </template>
                      <template #default="scope">
                        <span v-if="scope.row[col] === null || scope.row[col] === undefined" class="null-pill">NULL</span>
                        <span v-else class="mono-cell">{{ String(scope.row[col]) }}</span>
                      </template>
                    </el-table-column>
                  </el-table>
                </div>

                <div class="response-footer">
                  <span>当前返回 {{ (debugResult.data || []).length }} 行样本（只读事务保护，不会影响线上版本）</span>
                  <div class="pager-actions">
                    <el-button
                      size="small"
                      :disabled="debugging || (debugResult.page?.number ?? debugPage) <= 1"
                      @click="stepDebugPage(-1)"
                    >上一页</el-button>
                    <el-button
                      size="small"
                      :disabled="debugging || (debugResult.page?.number ?? debugPage) >= debugTotalPages"
                      @click="stepDebugPage(1)"
                    >下一页</el-button>
                  </div>
                </div>
              </template>
            </div>
          </div>
        </div>

        <!-- Step 3: Publish Confirmation -->
        <div v-else class="step-panel surface-panel">
          <el-alert
            title="发布将锁定当前草稿定义及所选对象物理结构摘要为不可变版本，并切流对外路由 /api/data-service/{path}。"
            type="warning"
            :closable="false"
            show-icon
          />
          <el-descriptions :column="2" border>
            <el-descriptions-item label="服务名称">{{ draft.name }}</el-descriptions-item>
            <el-descriptions-item label="当前状态">{{ serviceState }}{{ publishedVersion ? `（线上 v${publishedVersion}）` : '' }}</el-descriptions-item>
            <el-descriptions-item label="外部路径"><code class="mono">{{ draft.method }} /api/data-service/{{ draft.path }}</code></el-descriptions-item>
            <el-descriptions-item label="查询模式">{{ draft.mode === 'OBJECT' ? '单对象查询' : '只读 SQL 查询' }}</el-descriptions-item>
            <el-descriptions-item label="数据源">{{ selectedSource ? `${selectedSource.name}（${selectedSource.type}）` : draft.sourceId }}</el-descriptions-item>
            <el-descriptions-item label="每页最大行数">{{ draft.maxPageSize }}</el-descriptions-item>
            <el-descriptions-item label="入参数量">{{ draft.parameters.length }} 个</el-descriptions-item>
            <el-descriptions-item label="草稿修订">v{{ draftRevision || 1 }}</el-descriptions-item>
            <el-descriptions-item label="输出字段" :span="2">
              <span v-if="draft.mode === 'OBJECT'" class="mono">{{ draft.outputFields.join(', ') }}</span>
              <pre v-else class="code-preview">{{ draft.sql }}</pre>
            </el-descriptions-item>
          </el-descriptions>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="wizard-footer">
        <el-button @click="handleClose">关闭</el-button>
        <div class="wizard-footer-right">
          <el-button v-if="step > 0" @click="goPrev">上一步</el-button>
          <el-button v-if="step >= 1 && canEdit" :loading="saving" @click="persistDraft">保存草稿</el-button>
          <el-button v-if="step < 3" type="primary" :loading="saving" @click="goNext">下一步</el-button>
          <el-button v-if="step === 3 && canPublish" type="primary" :loading="publishing" @click="publishService">发布版本</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.mono {
  font-family: "JetBrains Mono", Consolas, "SFMono-Regular", monospace;
  font-variant-numeric: tabular-nums;
}

.wizard-dialog-header {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
}
.wizard-title {
  font-size: 15px;
  font-weight: 650;
  color: var(--ui-text-primary, #1e2d40);
}
.header-sep { color: #cbd6e2; }
.wizard-service-name {
  font-size: 14px;
  font-weight: 500;
  color: #3b5068;
}
.header-endpoint-pill {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 5px;
  background: #eff6ff;
  color: #1d6fe2;
  font-weight: 500;
}

.wizard-shell { display: flex; flex-direction: column; gap: 12px; }

/* Compact Horizontal Stepper */
.wizard-stepper {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 18px;
  background: #fafcff;
  border: 1px solid #e6edf5;
  border-radius: 8px;
}
.stepper-item {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
  color: #7c8ea4;
  white-space: nowrap;
}
.stepper-item.done { color: #15803d; }
.stepper-item.active { color: #1e2d40; font-weight: 600; }
.stepper-dot {
  width: 21px;
  height: 21px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-size: 11.5px;
  font-weight: 600;
  border: 1.5px solid #cbd6e2;
  background: #fff;
  color: #7c8ea4;
}
.stepper-item.done .stepper-dot {
  border-color: #16a34a;
  background: #ecfdf5;
  color: #15803d;
}
.stepper-item.active .stepper-dot {
  border-color: #1d6fe2;
  background: #1d6fe2;
  color: #fff;
}
.stepper-line {
  flex: 1;
  height: 1px;
  background: #dfe6ef;
  min-width: 20px;
}
.stepper-line.done { background: #86efac; }

.wizard-alert { margin: 0; }
.wizard-body { min-height: 440px; max-height: 68vh; overflow: auto; padding: 2px; }
.step-panel { display: flex; flex-direction: column; gap: 10px; }
.surface-panel {
  padding: 16px;
  background: #fff;
  border: 1px solid #dfe6ef;
  border-radius: 8px;
}
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 18px; }

/* Context Ribbon */
.context-ribbon {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 14px;
  padding: 9px 14px;
  background: #fff;
  border: 1px solid #dfe6ef;
  border-radius: 8px;
}
.ribbon-left { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 14px; min-width: 0; }
.ribbon-right { display: flex; align-items: center; gap: 10px; flex: none; }
.ribbon-group { display: flex; align-items: center; gap: 8px; }
.ribbon-label { font-size: 12.5px; font-weight: 600; color: #52667d; white-space: nowrap; }
.ribbon-divider { width: 1px; height: 18px; background: #e2e8f0; }
.ribbon-select-source { width: 190px; }
.ribbon-select-object { width: 280px; }
.ribbon-stat { font-size: 12px; color: #607288; }
.ribbon-stat strong { color: #1e2d40; }

/* Segmented Control */
.seg-group {
  display: inline-flex;
  padding: 2px;
  background: #e9eff6;
  border-radius: 7px;
  gap: 2px;
}
.seg-group.disabled { opacity: 0.65; }
.seg-btn {
  border: 0;
  background: transparent;
  color: #52667d;
  font-size: 12.5px;
  font-weight: 500;
  padding: 4px 11px;
  border-radius: 5px;
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease, box-shadow 0.15s ease;
}
.seg-btn:hover:not(:disabled) { color: #1e2d40; }
.seg-btn.active {
  background: #fff;
  color: #1d6fe2;
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(15, 34, 58, 0.08);
}
.seg-btn:disabled { cursor: not-allowed; }
.seg-compact .seg-btn { font-size: 11.5px; padding: 3px 9px; }

.dialect-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  padding: 3px 10px;
  border-radius: 999px;
  font-weight: 500;
}
.dialect-pill.verified { background: #ecfdf5; color: #15803d; border: 1px solid #bbf7d0; }
.dialect-pill.unverified { background: #fffbeb; color: #b45309; border: 1px solid #fde68a; }
.status-dot { width: 6px; height: 6px; border-radius: 50%; background: currentColor; }

.rules-toggle-btn {
  border: 1px solid #dfe6ef;
  background: #f6f8fb;
  color: #52667d;
  border-radius: 6px;
  padding: 4px 10px;
  font-size: 12px;
  cursor: pointer;
}
.rules-toggle-btn:hover { color: #1d6fe2; border-color: #b7d2f8; }

.sql-rules-drawer {
  padding: 10px 14px;
  background: #eff6ff;
  border: 1px solid #cde0fb;
  border-radius: 8px;
  color: #274c77;
  font-size: 12px;
  line-height: 1.6;
}

/* Split Workbench Frame */
.workbench-frame {
  display: grid;
  background: #fff;
  border: 1px solid #dfe6ef;
  border-radius: 8px;
  overflow: hidden;
  height: 490px;
  min-height: 420px;
}
.object-workbench { grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); }
.sql-workbench { grid-template-columns: minmax(280px, 4fr) minmax(0, 8fr); }
.debug-workbench { grid-template-columns: minmax(280px, 4fr) minmax(0, 8fr); height: 470px; }

.ds-scroll {
  scrollbar-width: thin;
  scrollbar-color: #cbd6e2 transparent;
}
.ds-scroll::-webkit-scrollbar { width: 6px; height: 6px; }
.ds-scroll::-webkit-scrollbar-thumb { background: #cbd6e2; border-radius: 3px; }

/* Left Pane: Field Picker */
.pane-fields {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  border-right: 1px solid #dfe6ef;
  background: #fff;
}
.pane-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 14px;
  background: #fafcff;
  border-bottom: 1px solid #e8eef6;
  flex: none;
}
.pane-head strong { font-size: 13px; color: #1e2d40; }
.pane-head-left { display: flex; align-items: center; gap: 8px; }
.pane-head-actions { display: flex; align-items: center; gap: 6px; }
.action-sep { color: #d5dfe9; font-size: 12px; }
.count-pill {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: #e8f1fd;
  color: #1d6fe2;
  font-weight: 600;
}
.filter-toggle-btn {
  border: 1px solid #d5dfe9;
  background: #fff;
  color: #52667d;
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 5px;
  cursor: pointer;
}
.filter-toggle-btn:hover { border-color: #1d6fe2; color: #1d6fe2; }
.filter-toggle-btn.active { border-color: #1d6fe2; background: #eff6ff; color: #1d6fe2; font-weight: 600; }

.field-search-bar {
  padding: 8px 12px;
  border-bottom: 1px solid #eef2f7;
  flex: none;
}
.field-col-header {
  display: grid;
  grid-template-columns: 20px minmax(0, 1fr) auto;
  gap: 10px;
  padding: 6px 14px;
  background: #f8fafd;
  border-bottom: 1px solid #e8eef6;
  font-size: 11.5px;
  font-weight: 500;
  color: #7c8ea4;
  flex: none;
}
.field-list {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
}
.field-row {
  display: grid;
  grid-template-columns: 20px minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  padding: 8px 14px;
  border-bottom: 1px solid #eef2f7;
  cursor: pointer;
  transition: background 0.12s ease;
}
.field-row:last-child { border-bottom: 0; }
.field-row:hover:not(.readonly) { background: #f5f9ff; }
.field-row.selected { background: #f0f6ff; }
.field-row.readonly { cursor: default; }
.field-row :deep(.el-checkbox) { height: auto; margin: 0; }
.field-meta { min-width: 0; }
.field-name-line { display: flex; align-items: center; gap: 6px; min-width: 0; }
.field-name {
  font-size: 12.5px;
  font-weight: 550;
  color: #1e2d40;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.pk-badge {
  font-size: 10px;
  line-height: 1.3;
  padding: 0 5px;
  border-radius: 3px;
  background: #fef3c7;
  color: #b45309;
  font-weight: 600;
  flex: none;
}
.field-remarks-line {
  font-size: 11.5px;
  color: #607288;
  margin-top: 2px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.field-type-tag {
  font-size: 11px;
  color: #7c8ea4;
  background: #f4f7fb;
  padding: 2px 6px;
  border-radius: 4px;
  flex: none;
}

.selected-strip {
  padding: 8px 12px;
  background: #fafcff;
  border-top: 1px solid #e8eef6;
  flex: none;
}
.selected-strip-title { font-size: 11.5px; font-weight: 500; color: #607288; margin-bottom: 6px; }
.selected-chips { display: flex; flex-wrap: wrap; gap: 6px; max-height: 58px; overflow-y: auto; }
.selected-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 7px;
  background: #fff;
  border: 1px solid #d5dfe9;
  border-radius: 4px;
  font-size: 11.5px;
  color: #1e2d40;
}
.chip-remove {
  border: 0;
  background: transparent;
  color: #90a2b8;
  cursor: pointer;
  padding: 0;
  line-height: 1;
  font-size: 13px;
}
.chip-remove:hover { color: #dc2626; }

.pane-empty { padding: 40px 18px; text-align: center; color: #8a9bb0; font-size: 12.5px; }

/* Right Pane: Rules */
.pane-rules {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow-y: auto;
  background: #fff;
}
.rule-block {
  padding: 14px 16px;
  border-bottom: 1px solid #e8eef6;
}
.rule-block:last-child { border-bottom: 0; flex: 1; }
.rule-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}
.rule-head-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rule-head-title strong { font-size: 13px; color: #1e2d40; }
.rule-hint { font-size: 11.5px; color: #7c8ea4; }
.soft-add-btn {
  background: #eff6ff;
  border-color: #cde0fb;
  color: #1d6fe2;
  font-weight: 500;
}
.soft-add-btn:hover { background: #e0eeff; border-color: #9dc2f7; color: #175ec2; }

.rule-col-head {
  display: grid;
  gap: 8px;
  padding: 0 2px 6px;
  font-size: 11.5px;
  color: #7c8ea4;
  font-weight: 500;
}
.rule-rows { display: flex; flex-direction: column; gap: 8px; }
.rule-row { display: grid; gap: 8px; align-items: center; }
.param-grid { grid-template-columns: minmax(0, 1.2fr) 110px 44px 26px; }
.cond-grid { grid-template-columns: minmax(0, 1.15fr) 115px minmax(0, 1fr) 26px; }
.sort-grid { grid-template-columns: minmax(0, 1fr) 136px 26px; }
.center { display: flex; justify-content: center; align-items: center; }

.param-bind-select :deep(.el-select__wrapper) {
  background: #fffdf7;
}
.row-remove-btn {
  border: 0;
  background: transparent;
  color: #90a2b8;
  cursor: pointer;
  font-size: 13px;
  padding: 4px;
  border-radius: 4px;
}
.row-remove-btn:hover { color: #dc2626; background: #fef2f2; }

.stability-badge {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 4px;
  font-weight: 500;
}
.stability-badge.ok { background: #ecfdf5; color: #15803d; }
.stability-badge.warn { background: #fffbeb; color: #b45309; }
.rule-footnote { margin: 10px 0 0; font-size: 11.5px; color: #7c8ea4; line-height: 1.5; }
.muted-tip { margin: 0; color: #8a9bb0; font-size: 12px; }

/* SQL Mode Workbench */
.pane-schema {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  border-right: 1px solid #dfe6ef;
  background: #fafcff;
}
.schema-controls {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  background: #fff;
  border-bottom: 1px solid #e8eef6;
  flex: none;
}
.schema-tree {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.schema-card {
  background: #fff;
  border: 1px solid #e3eaf3;
  border-radius: 6px;
  overflow: hidden;
  flex: none;
}
.schema-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 7px 10px;
  background: #f6f8fb;
  cursor: pointer;
  user-select: none;
}
.schema-card-title { display: flex; align-items: center; gap: 6px; min-width: 0; }
.chevron { font-size: 11px; color: #7c8ea4; }
.table-name { font-size: 12px; font-weight: 600; color: #1e2d40; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.table-cn { font-size: 11px; color: #7c8ea4; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.insert-table-btn {
  border: 0;
  background: transparent;
  color: #1d6fe2;
  font-size: 11px;
  cursor: pointer;
  padding: 0 2px;
  flex: none;
}
.insert-table-btn:hover { text-decoration: underline; }
.schema-col-list { display: flex; flex-direction: column; }
.schema-col-empty { padding: 8px 12px; font-size: 11.5px; color: #8a9bb0; }
.schema-col-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 12px;
  border-top: 1px solid #f1f5f9;
  cursor: pointer;
}
.schema-col-row:hover:not(.readonly) { background: #f0f6ff; }
.schema-col-row.readonly { cursor: default; }
.schema-col-left { display: flex; align-items: center; gap: 6px; min-width: 0; }
.col-name { font-size: 12px; color: #26384d; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.schema-col-row:hover:not(.readonly) .col-name { color: #1d6fe2; }
.schema-col-right { display: flex; align-items: center; gap: 6px; flex: none; }
.col-type { font-size: 10.5px; color: #8a9bb0; }
.col-plus { font-size: 12px; color: #1d6fe2; opacity: 0; font-weight: 600; }
.schema-col-row:hover .col-plus { opacity: 1; }

.pane-sql-editor {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  background: #fff;
}
.sql-editor-wrap { padding: 10px 12px 0; flex: none; }
.sql-param-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 14px;
  margin-top: 10px;
  background: #fafcff;
  border-top: 1px solid #e8eef6;
  border-bottom: 1px solid #e8eef6;
  font-size: 12px;
  flex: none;
}
.sql-param-pills { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.bar-label { color: #607288; font-weight: 500; }
.param-token-btn {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 4px;
  background: #fef3c7;
  color: #92400e;
  border: 1px solid #fde68a;
  cursor: pointer;
}
.param-token-btn:hover:not(:disabled) { background: #fde68a; }
.param-token-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.insert-toast { font-size: 11.5px; color: #15803d; font-weight: 500; }
.undeclared-alert { display: flex; align-items: center; gap: 8px; color: #b45309; }
.quick-add-param-btn {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 4px;
  background: #fffbeb;
  border: 1px solid #fcd34d;
  color: #92400e;
  font-weight: 500;
  cursor: pointer;
}
.quick-add-param-btn:hover { background: #fef3c7; }
.sql-params-dock {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
  padding: 12px 14px;
}

/* Online Debug Console */
.debug-command-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  background: #fff;
  border: 1px solid #dfe6ef;
  border-radius: 8px;
}
.command-url-box {
  flex: 1 1 320px;
  min-width: 0;
  display: flex;
  align-items: center;
  height: 34px;
  background: #f8fafd;
  border: 1px solid #dfe6ef;
  border-radius: 6px;
  overflow: hidden;
}
.method-badge {
  height: 100%;
  padding: 0 11px;
  display: flex;
  align-items: center;
  font-size: 12px;
  font-weight: 700;
  border-right: 1px solid #dfe6ef;
  flex: none;
}
.method-badge.get { background: #eff6ff; color: #1d6fe2; }
.method-badge.post { background: #fffbeb; color: #b45309; }
.command-url {
  flex: 1;
  min-width: 0;
  padding: 0 12px;
  font-size: 12.5px;
  color: #1e2d40;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.copy-inline-btn {
  height: 100%;
  padding: 0 11px;
  border: 0;
  border-left: 1px solid #e8eef6;
  background: transparent;
  color: #607288;
  font-size: 11.5px;
  cursor: pointer;
  flex: none;
}
.copy-inline-btn:hover { color: #1d6fe2; background: #eef4fc; }
.draft-status-pill {
  font-size: 11.5px;
  padding: 5px 10px;
  border-radius: 6px;
  background: #f1f5f9;
  color: #52667d;
  flex: none;
}

.pane-debug-inputs {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  border-right: 1px solid #dfe6ef;
  background: #fafcff;
}
.debug-inputs-body {
  flex: 1 1 0;
  min-height: 0;
  overflow-y: auto;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.debug-param-item { display: flex; flex-direction: column; gap: 5px; }
.debug-param-label { display: flex; align-items: center; justify-content: space-between; font-size: 12px; font-weight: 500; color: #1e2d40; }
.req-star { color: #dc2626; }
.type-pill { font-size: 10.5px; padding: 1px 6px; border-radius: 4px; background: #eef2f7; color: #607288; }
.debug-pagination-box { padding-top: 10px; border-top: 1px solid #e8eef6; }
.debug-sub-title { font-size: 12px; font-weight: 600; color: #52667d; margin-bottom: 8px; }
.debug-page-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.debug-mini-label { display: block; font-size: 11.5px; color: #7c8ea4; margin-bottom: 4px; }
.debug-raw-req-box { padding-top: 10px; border-top: 1px solid #e8eef6; }
.raw-req-toggle {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  border: 0;
  background: transparent;
  padding: 0;
  font-size: 12px;
  font-weight: 600;
  color: #52667d;
  cursor: pointer;
  margin-bottom: 6px;
}

.pane-debug-response {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  background: #fff;
}
.debug-empty-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 32px 24px;
  text-align: center;
}
.empty-title { font-size: 14px; font-weight: 600; color: #1e2d40; margin-bottom: 6px; }
.empty-desc { max-width: 420px; font-size: 12.5px; color: #7c8ea4; line-height: 1.6; margin: 0 0 16px; }

.response-telemetry {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 14px;
  background: #fafcff;
  border-bottom: 1px solid #e8eef6;
  flex: none;
}
.telemetry-stats { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; font-size: 12.5px; color: #607288; }
.exec-ok-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 9px;
  border-radius: 999px;
  background: #ecfdf5;
  color: #15803d;
  font-size: 11.5px;
  font-weight: 600;
}
.stat-item strong { color: #1e2d40; }
.stat-item strong.duration-ok { color: #15803d; }
.stat-sep { color: #d5dfe9; }
.telemetry-actions { display: flex; align-items: center; gap: 8px; }
.copy-json-btn {
  padding: 4px 10px;
  border: 1px solid #d5dfe9;
  border-radius: 5px;
  background: #fff;
  color: #52667d;
  font-size: 12px;
  cursor: pointer;
}
.copy-json-btn:hover { border-color: #1d6fe2; color: #1d6fe2; }

.response-content {
  flex: 1 1 0;
  min-height: 0;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}
.debug-result-table { flex: 1 1 0; min-height: 0; }
.debug-result-table :deep(th .cell),
.debug-result-table :deep(td .cell) {
  text-align: left;
}
.mono-cell {
  font-family: "JetBrains Mono", Consolas, "SFMono-Regular", monospace;
  font-variant-numeric: tabular-nums;
}
.null-pill {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #8b9bb0;
  font-style: italic;
  font-size: 11px;
}
.json-inspector {
  flex: 1 1 0;
  min-height: 0;
  margin: 0;
  padding: 14px 16px;
  background: #f8fafc;
  font-family: "JetBrains Mono", Consolas, "SFMono-Regular", monospace;
  font-size: 12px;
  line-height: 1.6;
  color: #1e2d40;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
}
.response-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 14px;
  background: #fafcff;
  border-top: 1px solid #e8eef6;
  font-size: 12px;
  color: #607288;
  flex: none;
}
.pager-actions { display: flex; gap: 6px; }

.code-preview {
  margin: 0;
  padding: 10px 12px;
  background: #f6f8fb;
  border: 1px solid #e4ebf3;
  border-radius: 4px;
  font-family: "JetBrains Mono", Consolas, "SFMono-Regular", monospace;
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 200px;
  overflow: auto;
}

.wizard-footer { display: flex; justify-content: space-between; align-items: center; width: 100%; }
.wizard-footer-right { display: flex; gap: 8px; }

@media (max-width: 960px) {
  .workbench-frame {
    grid-template-columns: 1fr;
    height: auto;
  }
  .pane-fields,
  .pane-schema,
  .pane-debug-inputs {
    border-right: 0;
    border-bottom: 1px solid #dfe6ef;
    max-height: 360px;
  }
  .pane-rules,
  .pane-sql-editor,
  .pane-debug-response {
    max-height: 420px;
  }
  .ribbon-select-object,
  .ribbon-select-source {
    width: 220px;
  }
}

@media (max-width: 720px) {
  .form-grid { grid-template-columns: 1fr; }
  .wizard-stepper { padding: 8px 10px; gap: 6px; overflow-x: auto; }
  .ribbon-divider { display: none; }
}
</style>
