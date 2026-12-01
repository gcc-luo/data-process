<script setup>
import { computed, inject, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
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
const credentialStatus = ref(null)

const debugValues = ref({})
const debugPage = ref(1)
const debugSize = ref(20)
const debugResult = ref(null)
const showRawJson = ref(false)

const visible = computed({
  get: () => props.modelValue,
  set: value => emit('update:modelValue', value),
})

const canEdit = computed(() =>
  currentId.value ? can('service.definition.update') : can('service.definition.create')
)
const canDebug = computed(() => can('service.definition.debug'))
const canPublish = computed(() => can('service.definition.publish'))
const canCredential = computed(() => can('service.credential.manage') && can('datasource.source.read'))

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

const selectedSqlObjects = computed(() =>
  draft.value.objectIds.map(id => ({
    id,
    summary: allObjects.value.find(o => o.id === id),
    detail: objectDetails.value[id],
  }))
)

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

const debugColumns = computed(() => {
  if (!debugResult.value?.data?.length) return draft.value.outputFields || []
  return Object.keys(debugResult.value.data[0])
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

async function loadCredentialStatus(sourceId) {
  credentialStatus.value = null
  if (!sourceId || !canCredential.value) return
  try {
    credentialStatus.value = await serviceRequest(`/api/data-service-admin/sources/${sourceId}/credential`)
  } catch {
    credentialStatus.value = null
  }
}

async function initWizard() {
  stepError.value = ''
  debugResult.value = null
  debugValues.value = {}
  showRawJson.value = false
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
      await loadCredentialStatus(draft.value.sourceId)
      debugSize.value = Math.min(20, draft.value.maxPageSize || 20)
      step.value = Math.min(3, Math.max(0, props.initialStep || 0))
    } else {
      currentId.value = null
      draftRevision.value = 0
      serviceState.value = 'DRAFT'
      publishedVersion.value = null
      draft.value = newDraft()
      lastSavedSnapshot.value = JSON.stringify(toDraftPayload(draft.value))
      credentialStatus.value = null
      debugSize.value = 20
      step.value = 0
    }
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
    for (const id of ids || []) void ensureObjectDetail(id)
  },
  { deep: true }
)

function onSourceChange(sourceId) {
  draft.value = {
    ...draft.value,
    sourceId,
    objectIds: [],
    outputFields: [],
    conditions: [],
    sort: [],
  }
  void loadCredentialStatus(sourceId)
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
    :title="currentId ? `配置数据服务 · ${draft.name || '#' + currentId}` : '新增数据服务'"
    width="min(1080px, 96vw)"
    top="4vh"
    :before-close="handleClose"
    destroy-on-close
  >
    <div v-loading="loading" class="wizard-shell">
      <el-steps :active="step" align-center finish-status="success" class="wizard-steps">
        <el-step title="基本信息" />
        <el-step title="查询配置" />
        <el-step title="在线调试" />
        <el-step title="发布确认" />
      </el-steps>

      <el-alert v-if="stepError" :title="stepError" type="error" show-icon closable class="wizard-alert" @close="stepError = ''" />

      <div class="wizard-body">
        <!-- Step 0: Basic Info -->
        <el-form v-if="step === 0" label-position="top" class="step-panel">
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
          <div class="config-top">
            <div class="config-block">
              <span class="config-label">查询模式</span>
              <el-radio-group :model-value="draft.mode" :disabled="!canEdit" @update:model-value="onModeChange">
                <el-radio-button value="OBJECT">单对象查询</el-radio-button>
                <el-radio-button value="SQL">只读 SQL 查询</el-radio-button>
              </el-radio-group>
            </div>
            <div class="config-block source-picker">
              <span class="config-label">数据源</span>
              <el-select :model-value="draft.sourceId" :disabled="!canEdit" placeholder="选择数据源" filterable @change="onSourceChange">
                <el-option v-for="s in sources" :key="s.id" :label="`${s.name}（${s.type}）`" :value="s.id" />
              </el-select>
              <template v-if="credentialStatus">
                <el-tag :type="credentialStatus.attested ? 'success' : (credentialStatus.configured ? 'warning' : 'danger')" size="small">
                  {{ credentialStatus.attested ? `只读凭据已核验 v${credentialStatus.revision}` : (credentialStatus.configured ? '只读凭据待核验' : '未配置只读凭据') }}
                </el-tag>
              </template>
            </div>
          </div>

          <template v-if="draft.mode === 'OBJECT'">
            <div class="section-box">
              <div class="section-head">
                <strong>1. 选择已登记数据对象与输出字段</strong>
                <div v-if="primaryObjectFields.length && canEdit" class="section-actions">
                  <el-button link type="primary" @click="selectAllFields">全选字段</el-button>
                  <el-button link @click="clearFields">清空</el-button>
                </div>
              </div>
              <el-select v-model="primaryObjectId" :disabled="!canEdit || !draft.sourceId" placeholder="请先选择数据源，再选择已登记对象" filterable style="width: 100%; margin-bottom: 12px">
                <el-option v-for="obj in sourceObjects" :key="obj.id" :label="objectDisplayName(obj)" :value="obj.id" />
              </el-select>
              <div v-if="primaryObjectFields.length" class="field-picker">
                <el-checkbox-group v-model="draft.outputFields" :disabled="!canEdit">
                  <el-checkbox v-for="field in primaryObjectFields" :key="field.name" :value="field.name">
                    <span class="mono">{{ field.name }}</span>
                    <small v-if="field.remarks" class="field-remarks">（{{ field.remarks }}）</small>
                  </el-checkbox>
                </el-checkbox-group>
              </div>
              <p v-else class="muted-tip">选择已登记的数据对象后将显示其物理字段清单。</p>
            </div>
          </template>

          <template v-else>
            <el-alert
              v-if="selectedSource && !sqlDialectVerified"
              :title="`当前数据源方言（${selectedSource.type}）尚未完成 SQL 安全验证，服务端处于 fail-closed 状态，调试与发布会被拒绝；请先联系管理员完成方言验证或改用单对象模式。`"
              type="warning"
              :closable="false"
              show-icon
              style="margin-bottom: 12px"
            />
            <div class="section-box">
              <div class="section-head">
                <strong>1. 选择同源关联对象（最多 32 个）</strong>
              </div>
              <el-select v-model="draft.objectIds" :disabled="!canEdit || !draft.sourceId" multiple filterable placeholder="仅显示当前所选数据源的已登记对象" style="width: 100%; margin-bottom: 10px">
                <el-option v-for="obj in sourceObjects" :key="obj.id" :label="objectDisplayName(obj)" :value="obj.id" />
              </el-select>
              <div v-if="selectedSqlObjects.length" class="sql-ref-grid">
                <div v-for="entry in selectedSqlObjects" :key="entry.id" class="sql-ref-card">
                  <div class="sql-ref-title">{{ entry.summary?.identity?.table || `#${entry.id}` }}</div>
                  <div class="sql-ref-cols">{{ (entry.detail?.fields || []).map(f => f.name).join(', ') || '加载字段中...' }}</div>
                </div>
              </div>
            </div>
          </template>

          <!-- Shared Parameters Section -->
          <div class="section-box">
            <div class="section-head">
              <strong>2. 入参定义（不可使用保留名 page / size）</strong>
              <el-button v-if="canEdit" size="small" @click="onAddParam">＋ 添加入参</el-button>
            </div>
            <div v-if="!draft.parameters.length" class="muted-tip">无自定义入参；调用时仍支持分页参数 page 与 size。</div>
            <div v-for="(param, idx) in draft.parameters" :key="idx" class="inline-row">
              <el-input :model-value="param.name" :disabled="!canEdit" placeholder="参数名（如 customerId）" @update:model-value="onChangeParam(idx, { name: $event })" />
              <el-select :model-value="param.type" :disabled="!canEdit" @update:model-value="onChangeParam(idx, { type: $event })">
                <el-option v-for="t in PARAMETER_TYPES" :key="t" :label="t" :value="t" />
              </el-select>
              <el-checkbox :model-value="param.required" :disabled="!canEdit" @update:model-value="onChangeParam(idx, { required: $event })">必填</el-checkbox>
              <el-button v-if="canEdit" link type="danger" @click="onRemoveParam(idx)">移除</el-button>
            </div>
          </div>

          <template v-if="draft.mode === 'OBJECT'">
            <div class="section-box">
              <div class="section-head">
                <strong>3. 查询条件与参数绑定</strong>
                <el-button v-if="canEdit" size="small" @click="onAddCond">＋ 添加条件</el-button>
              </div>
              <div v-if="!draft.conditions.length" class="muted-tip">未配置过滤条件时，将分页返回所选字段全部记录（建议配合条件和排序使用）。</div>
              <div v-for="(cond, idx) in draft.conditions" :key="idx" class="inline-row">
                <el-select :model-value="cond.field" :disabled="!canEdit" filterable placeholder="选择字段" @update:model-value="onChangeCond(idx, { field: $event })">
                  <el-option v-for="f in primaryObjectFields" :key="f.name" :label="f.name" :value="f.name" />
                </el-select>
                <el-select :model-value="cond.operator" :disabled="!canEdit" @update:model-value="onChangeCond(idx, { operator: $event })">
                  <el-option v-for="op in CONDITION_OPERATORS" :key="op" :label="OPERATOR_LABELS[op] || op" :value="op" />
                </el-select>
                <el-select :model-value="cond.parameter" :disabled="!canEdit" placeholder="绑定入参" @update:model-value="onChangeCond(idx, { parameter: $event })">
                  <el-option v-for="p in draft.parameters" :key="p.name" :label="p.name" :value="p.name" />
                </el-select>
                <el-button v-if="canEdit" link type="danger" @click="onRemoveCond(idx)">移除</el-button>
              </div>
            </div>

            <div class="section-box">
              <div class="section-head">
                <strong>4. 排序规则</strong>
                <el-button v-if="canEdit" size="small" @click="onAddSortRow">＋ 添加排序</el-button>
              </div>
              <el-alert
                title="分页稳定性提示：未配置包含唯一键的排序字段时，多页查询顺序可能随源表数据变化而波动。"
                type="info"
                :closable="false"
                show-icon
                style="margin-bottom: 10px"
              />
              <div v-for="(s, idx) in draft.sort" :key="idx" class="inline-row">
                <el-select :model-value="s.field" :disabled="!canEdit" filterable placeholder="排序字段" @update:model-value="onChangeSortRow(idx, { field: $event })">
                  <el-option v-for="f in primaryObjectFields" :key="f.name" :label="f.name" :value="f.name" />
                </el-select>
                <el-select :model-value="s.direction" :disabled="!canEdit" @update:model-value="onChangeSortRow(idx, { direction: $event })">
                  <el-option v-for="dir in SORT_DIRECTIONS" :key="dir" :label="dir === 'ASC' ? '升序 (ASC)' : '降序 (DESC)'" :value="dir" />
                </el-select>
                <el-button v-if="canEdit" link type="danger" @click="onRemoveSortRow(idx)">移除</el-button>
              </div>
            </div>
          </template>

          <template v-else>
            <div class="section-box">
              <div class="section-head">
                <strong>3. 只读 SQL 语句（命名参数 :paramName）</strong>
              </div>
              <el-alert
                title="SQL 校验规则：仅允许单条 SELECT 语句，仅可引用以上已选同源对象与已登记列，支持 INNER/LEFT JOIN 和 :paramName 命名参数；首版禁止 SELECT *、CTE、子查询、系统表与副作用函数。请以 WHERE ... ORDER BY ... 编写，分页包装由服务端自动处理。"
                type="info"
                :closable="false"
                show-icon
                style="margin-bottom: 10px"
              />
              <el-input
                v-model="draft.sql"
                type="textarea"
                :rows="8"
                :disabled="!canEdit"
                class="sql-textarea"
                placeholder="SELECT o.order_id, c.customer_name FROM orders o INNER JOIN customers c ON o.customer_id = c.customer_id WHERE o.customer_id = :customerId ORDER BY o.order_id DESC"
              />
            </div>
          </template>
        </div>

        <!-- Step 2: Online Draft Debug -->
        <div v-else-if="step === 2" class="step-panel">
          <el-alert
            :title="`正在调试服务草稿（草稿修订 v${draftRevision || 1}），调试通过专用只读凭据执行，不会影响已发布的线上版本。`"
            type="info"
            :closable="false"
            show-icon
            style="margin-bottom: 14px"
          />
          <div class="debug-grid">
            <div class="section-box">
              <div class="section-head">
                <strong>调试入参</strong>
                <el-button v-if="canDebug" type="primary" :loading="debugging" @click="runDebug">执行草稿调试</el-button>
              </div>
              <el-form label-position="top">
                <el-form-item v-for="p in draft.parameters" :key="p.name" :label="`${p.name} (${p.type})${p.required ? ' *' : ''}`">
                  <el-select v-if="p.type === 'BOOLEAN'" v-model="debugValues[p.name]" clearable placeholder="true / false">
                    <el-option label="true" value="true" />
                    <el-option label="false" value="false" />
                  </el-select>
                  <el-input v-else v-model="debugValues[p.name]" clearable :placeholder="p.type === 'DATE' ? '2026-12-01' : (p.type === 'DATETIME' ? '2026-12-01T12:00:00' : `输入 ${p.name}`)" />
                </el-form-item>
                <div class="inline-row">
                  <el-form-item label="页码 (page)">
                    <el-input-number v-model="debugPage" :min="1" :max="10000" />
                  </el-form-item>
                  <el-form-item label="每页条数 (size)">
                    <el-input-number v-model="debugSize" :min="1" :max="draft.maxPageSize || 100" />
                  </el-form-item>
                </div>
              </el-form>
            </div>
            <div class="section-box">
              <div class="section-head">
                <strong>调用预览</strong>
              </div>
              <pre class="code-preview">{{ debugRequestPreview }}</pre>
            </div>
          </div>

          <div v-if="debugResult" class="section-box" style="margin-top: 12px">
            <div class="section-head">
              <strong>调试结果 · 第 {{ debugResult.page?.number }} 页 / 共 {{ debugResult.page?.total }} 条 · 耗时 {{ debugResult.durationMs }} ms</strong>
              <el-button link type="primary" @click="showRawJson = !showRawJson">{{ showRawJson ? '切换表格' : '查看 JSON' }}</el-button>
            </div>
            <pre v-if="showRawJson" class="code-preview">{{ JSON.stringify(debugResult, null, 2) }}</pre>
            <el-table v-else :data="debugResult.data || []" max-height="260" empty-text="查询无匹配行">
              <el-table-column v-for="col in debugColumns" :key="col" :prop="col" :label="col" min-width="120" show-overflow-tooltip>
                <template #default="scope">{{ scope.row[col] === null || scope.row[col] === undefined ? 'NULL' : String(scope.row[col]) }}</template>
              </el-table-column>
            </el-table>
          </div>
        </div>

        <!-- Step 3: Publish Confirmation -->
        <div v-else class="step-panel">
          <el-alert
            title="发布将锁定当前草稿定义、所选对象结构摘要及当前数据源只读凭据修订为不可变版本，并切流对外路由 /api/data-service/{path}。"
            type="warning"
            :closable="false"
            show-icon
            style="margin-bottom: 14px"
          />
          <el-descriptions :column="2" border>
            <el-descriptions-item label="服务名称">{{ draft.name }}</el-descriptions-item>
            <el-descriptions-item label="当前状态">{{ serviceState }}{{ publishedVersion ? `（线上 v${publishedVersion}）` : '' }}</el-descriptions-item>
            <el-descriptions-item label="外部路径"><code>{{ draft.method }} /api/data-service/{{ draft.path }}</code></el-descriptions-item>
            <el-descriptions-item label="查询模式">{{ draft.mode === 'OBJECT' ? '单对象查询' : '只读 SQL 查询' }}</el-descriptions-item>
            <el-descriptions-item label="数据源">{{ selectedSource ? `${selectedSource.name}（${selectedSource.type}）` : draft.sourceId }}</el-descriptions-item>
            <el-descriptions-item label="每页最大行数">{{ draft.maxPageSize }}</el-descriptions-item>
            <el-descriptions-item label="入参数量">{{ draft.parameters.length }} 个</el-descriptions-item>
            <el-descriptions-item label="草稿修订">v{{ draftRevision || 1 }}</el-descriptions-item>
            <el-descriptions-item label="输出字段" :span="2">
              <span v-if="draft.mode === 'OBJECT'">{{ draft.outputFields.join(', ') }}</span>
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
.wizard-shell { display: flex; flex-direction: column; gap: 14px; }
.wizard-steps { padding: 6px 0 4px; }
.wizard-alert { margin: 0; }
.wizard-body { min-height: 360px; max-height: 62vh; overflow: auto; padding-right: 4px; }
.step-panel { display: flex; flex-direction: column; gap: 12px; }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 18px; }
.config-top { display: flex; flex-wrap: wrap; gap: 16px; align-items: center; justify-content: space-between; padding: 12px 14px; background: #f8fafd; border: 1px solid var(--el-border-color-lighter); border-radius: 6px; }
.config-block { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.config-label { font-weight: 600; color: var(--ui-text-primary); font-size: 13px; }
.source-picker :deep(.el-select) { width: 240px; }
.section-box { border: 1px solid var(--el-border-color-lighter); border-radius: 6px; padding: 12px 14px; background: #fff; }
.section-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px; flex-wrap: wrap; }
.section-actions { display: flex; gap: 8px; }
.field-picker :deep(.el-checkbox-group) { display: grid; grid-template-columns: repeat(auto-fill, minmax(190px, 1fr)); gap: 8px 12px; }
.mono { font-family: Consolas, "SFMono-Regular", monospace; }
.field-remarks { color: var(--ui-text-secondary); }
.muted-tip { margin: 0; color: var(--ui-text-secondary); font-size: 12px; }
.inline-row { display: flex; align-items: center; gap: 10px; margin-top: 8px; flex-wrap: wrap; }
.inline-row > :deep(.el-input), .inline-row > :deep(.el-select) { flex: 1 1 160px; min-width: 140px; }
.sql-ref-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(240px, 1fr)); gap: 8px; }
.sql-ref-card { padding: 8px 10px; border: 1px solid #e4ebf3; border-radius: 4px; background: #fafcff; }
.sql-ref-title { font-weight: 600; font-family: Consolas, monospace; font-size: 12px; margin-bottom: 4px; }
.sql-ref-cols { font-size: 12px; color: var(--ui-text-secondary); word-break: break-word; }
.sql-textarea :deep(textarea) { font-family: Consolas, "SFMono-Regular", monospace; line-height: 1.5; }
.debug-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.code-preview { margin: 0; padding: 10px 12px; background: #f6f8fb; border: 1px solid #e4ebf3; border-radius: 4px; font-family: Consolas, "SFMono-Regular", monospace; font-size: 12px; white-space: pre-wrap; word-break: break-all; max-height: 220px; overflow: auto; }
.wizard-footer { display: flex; justify-content: space-between; align-items: center; width: 100%; }
.wizard-footer-right { display: flex; gap: 8px; }
@media (max-width: 720px) {
  .form-grid, .debug-grid { grid-template-columns: 1fr; }
}
</style>
